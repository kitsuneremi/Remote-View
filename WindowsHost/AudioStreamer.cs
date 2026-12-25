using System.Buffers.Binary;
using System.Collections.Generic;
using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Threading.Channels;
using NAudio.CoreAudioApi;
using NAudio.Wave;

namespace RemoteView.Host;

public sealed class AudioStreamer
{
    private const int AudioPort = 5004;
    private const int QueueCapacity = 8;
    private const int CaptureBufferMilliseconds = 20;
    private const float LimiterThreshold = 0.95f;
    private static readonly byte[] StreamMagic = "RVAE"u8.ToArray();
    private readonly TcpListener _listener = new(IPAddress.Any, AudioPort);
    private readonly Action<string> _onStatus;
    private readonly object _clientLock = new();
    private readonly HashSet<IPAddress> _connectedClientAddresses = new();
    private CancellationTokenSource? _cancellation;
    private TcpClient? _activeClient;
    private IPAddress? _activeClientAddress;
    private Task? _task;

    public AudioStreamer(Action<string> onStatus)
    {
        _onStatus = onStatus;
    }

    public void Start()
    {
        if (_task is { IsCompleted: false })
        {
            return;
        }

        _listener.Start();
        _cancellation = new CancellationTokenSource();
        _task = Task.Run(() => AcceptLoopAsync(_cancellation.Token));
    }

    public void Stop()
    {
        _cancellation?.Cancel();
        lock (_clientLock)
        {
            _activeClient?.Dispose();
            _connectedClientAddresses.Clear();
        }
        _listener.Stop();
        _task?.Wait(1_000);
        _task = null;
        _cancellation = null;
    }

    public void SetClientConnected(IPAddress address, bool connected)
    {
        lock (_clientLock)
        {
            if (connected)
            {
                _connectedClientAddresses.Add(address);
            }
            else
            {
                _connectedClientAddresses.Remove(address);
                if (_activeClientAddress?.Equals(address) == true)
                {
                    _activeClient?.Dispose();
                }
            }
        }
    }

    private async Task AcceptLoopAsync(CancellationToken cancellationToken)
    {
        while (!cancellationToken.IsCancellationRequested)
        {
            TcpClient client;
            try
            {
                client = await _listener.AcceptTcpClientAsync(cancellationToken);
            }
            catch (OperationCanceledException)
            {
                if (cancellationToken.IsCancellationRequested)
                {
                    break;
                }
                continue;
            }
            catch (SocketException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (ObjectDisposedException)
            {
                break;
            }

            using (client)
            {
                var address = (client.Client.RemoteEndPoint as IPEndPoint)?.Address;
                var authorized = false;
                lock (_clientLock)
                {
                    if (address is not null && _connectedClientAddresses.Contains(address))
                    {
                        _activeClient = client;
                        _activeClientAddress = address;
                        authorized = true;
                    }
                }

                if (!authorized)
                {
                    _onStatus("Đã từ chối kết nối audio không thuộc phiên Android đang hoạt động.");
                    continue;
                }

                try
                {
                    await StreamAudioAsync(client, cancellationToken);
                }
                catch (Exception ex) when (
                    ex is IOException or
                    SocketException or
                    InvalidOperationException or
                    NotSupportedException or
                    UnauthorizedAccessException or
                    COMException)
                {
                    bool clientStillConnected;
                    lock (_clientLock)
                    {
                        clientStillConnected = address is not null &&
                            _connectedClientAddresses.Contains(address);
                    }
                    if (!cancellationToken.IsCancellationRequested && clientStillConnected)
                    {
                        _onStatus($"Không thể chuyển âm thanh tới Android: {ex.Message}");
                    }
                }
                finally
                {
                    lock (_clientLock)
                    {
                        if (ReferenceEquals(_activeClient, client))
                        {
                            _activeClient = null;
                            _activeClientAddress = null;
                        }
                    }
                }
            }
        }
    }

    private async Task StreamAudioAsync(
        TcpClient client,
        CancellationToken cancellationToken)
    {
        using var sessionCancellation =
            CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        using var stream = client.GetStream();
        using var enumerator = new MMDeviceEnumerator();
        using var device = enumerator.GetDefaultAudioEndpoint(
            DataFlow.Render,
            Role.Multimedia);
        using var endpointVolume = device.AudioEndpointVolume;
        using var capture = new LowLatencyLoopbackCapture(device);
        var capturedFormat = capture.WaveFormat;
        var format = capturedFormat is WaveFormatExtensible extensible
            ? extensible.ToStandardWaveFormat()
            : capturedFormat;
        if (format.SampleRate is < 8_000 or > 192_000 ||
            format.Channels is < 1 or > 2 ||
            !((format.Encoding == WaveFormatEncoding.IeeeFloat && format.BitsPerSample == 32) ||
              (format.Encoding == WaveFormatEncoding.Pcm && format.BitsPerSample == 16)))
        {
            throw new NotSupportedException(
                $"Định dạng loopback không hỗ trợ: {format}.");
        }

        var chunks = Channel.CreateBounded<byte[]>(new BoundedChannelOptions(QueueCapacity)
        {
            FullMode = BoundedChannelFullMode.Wait,
            SingleReader = true,
            SingleWriter = true
        });
        var wasMuted = endpointVolume.Mute;
        var mutedBySession = false;
        var recordingStarted = false;
        var queueOverflowReported = 0;
        var sampleStatsLock = new object();
        long totalSamples = 0;
        long fullScaleSamples = 0;
        long capturedFrames = 0;

        void OnDataAvailable(object? sender, WaveInEventArgs args)
        {
            try
            {
                var pcm = ConvertToPcm16(
                    format,
                    args.Buffer,
                    args.BytesRecorded,
                    out var fullScaleCount);
                lock (sampleStatsLock)
                {
                    totalSamples += pcm.Length / sizeof(short);
                    fullScaleSamples += fullScaleCount;
                }
                var bytesPerFrame = format.Channels * sizeof(short);
                if (pcm.Length % bytesPerFrame != 0)
                {
                    throw new InvalidOperationException(
                        "Mẫu loopback không kết thúc trên biên frame.");
                }
                Interlocked.Add(ref capturedFrames, pcm.Length / bytesPerFrame);
                if (pcm.Length > 0 && !chunks.Writer.TryWrite(pcm) &&
                    Interlocked.Exchange(ref queueOverflowReported, 1) == 0)
                {
                    _onStatus(
                        "Hàng đợi audio bị quá tải; đã dừng truyền để tránh phát âm thanh méo.");
                    sessionCancellation.Cancel();
                }
            }
            catch (InvalidOperationException ex)
            {
                _onStatus($"Không đọc được mẫu âm thanh Windows: {ex.Message}");
                sessionCancellation.Cancel();
            }
        }

        void OnRecordingStopped(object? sender, StoppedEventArgs args)
        {
            chunks.Writer.TryComplete(args.Exception);
            if (args.Exception is not null && !sessionCancellation.IsCancellationRequested)
            {
                _onStatus($"Thu âm thanh Windows bị dừng: {args.Exception.Message}");
                sessionCancellation.Cancel();
            }
            else if (!sessionCancellation.IsCancellationRequested)
            {
                _onStatus("Đầu thu âm thanh Windows đã dừng.");
                sessionCancellation.Cancel();
            }
        }

        capture.DataAvailable += OnDataAvailable;
        capture.RecordingStopped += OnRecordingStopped;
        try
        {
            var header = new byte[12];
            StreamMagic.CopyTo(header, 0);
            BinaryPrimitives.WriteInt32BigEndian(header.AsSpan(4), format.SampleRate);
            BinaryPrimitives.WriteInt32BigEndian(header.AsSpan(8), format.Channels);
            await stream.WriteAsync(header, sessionCancellation.Token);

            client.NoDelay = true;
            capture.StartRecording();
            recordingStarted = true;
            if (!wasMuted)
            {
                endpointVolume.Mute = true;
                mutedBySession = true;
                if (!endpointVolume.Mute)
                {
                    throw new InvalidOperationException(
                        "Windows không xác nhận đã tắt tiếng đầu ra cục bộ.");
                }
            }

            _onStatus(
                $"Đang phát âm thanh Windows trên Android; đầu ra cục bộ đã " +
                $"{(mutedBySession ? "tắt tiếng" : "được giữ ở trạng thái tắt tiếng")}; " +
                $"WASAPI buffer {CaptureBufferMilliseconds}ms.");
            var lastAudioReportAt = Stopwatch.GetTimestamp();
            await foreach (var pcm in chunks.Reader.ReadAllAsync(sessionCancellation.Token))
            {
                var packetHeader = new byte[sizeof(int) + sizeof(long)];
                BinaryPrimitives.WriteInt32BigEndian(packetHeader, pcm.Length);
                BinaryPrimitives.WriteInt64BigEndian(
                    packetHeader.AsSpan(sizeof(int)),
                    Interlocked.Read(ref capturedFrames));
                await stream.WriteAsync(packetHeader, sessionCancellation.Token);
                await stream.WriteAsync(pcm, sessionCancellation.Token);
                if (Stopwatch.GetElapsedTime(lastAudioReportAt) >= TimeSpan.FromSeconds(5))
                {
                    long reportedSamples;
                    long reportedFullScaleSamples;
                    lock (sampleStatsLock)
                    {
                        reportedSamples = totalSamples;
                        reportedFullScaleSamples = fullScaleSamples;
                        totalSamples = 0;
                        fullScaleSamples = 0;
                    }
                    if (reportedSamples > 0)
                    {
                        var overRangePercent =
                            reportedFullScaleSamples * 100d / reportedSamples;
                        _onStatus(
                            $"Audio WASAPI {format.SampleRate}Hz/{format.Channels}ch: " +
                            $"{overRangePercent:F2}% mẫu chạm/vượt full-scale trước limiter.");
                    }
                    lastAudioReportAt = Stopwatch.GetTimestamp();
                }
            }
        }
        finally
        {
            sessionCancellation.Cancel();
            capture.DataAvailable -= OnDataAvailable;
            capture.RecordingStopped -= OnRecordingStopped;
            try
            {
                if (recordingStarted)
                {
                    capture.StopRecording();
                }
            }
            finally
            {
                if (mutedBySession)
                {
                    try
                    {
                        if (endpointVolume.Mute)
                        {
                            endpointVolume.Mute = wasMuted;
                        }
                    }
                    catch (Exception ex) when (
                        ex is InvalidOperationException or COMException or UnauthorizedAccessException)
                    {
                        _onStatus($"Không khôi phục được tiếng Windows sau khi ngắt: {ex.Message}");
                    }
                }
            }
        }
    }

    private static byte[] ConvertToPcm16(
        WaveFormat format,
        byte[] source,
        int bytesRecorded,
        out int fullScaleSamples)
    {
        fullScaleSamples = 0;
        if (bytesRecorded < 0 || bytesRecorded > source.Length)
        {
            throw new InvalidOperationException("Kích thước mẫu loopback không hợp lệ.");
        }

        if (format.Encoding == WaveFormatEncoding.Pcm && format.BitsPerSample == 16)
        {
            if (bytesRecorded % sizeof(short) != 0)
            {
                throw new InvalidOperationException("Mẫu PCM16 loopback bị lệch biên.");
            }
            var limitedPcm = source.AsSpan(0, bytesRecorded).ToArray();
            for (var sampleOffset = 0; sampleOffset < bytesRecorded; sampleOffset += sizeof(short))
            {
                var sample = BinaryPrimitives.ReadInt16LittleEndian(
                    limitedPcm.AsSpan(sampleOffset));
                if (sample is short.MinValue or short.MaxValue)
                {
                    fullScaleSamples++;
                }
                var normalizedSample = sample < 0
                    ? sample / 32768f
                    : sample / (float)short.MaxValue;
                normalizedSample = ApplySoftLimiter(normalizedSample);
                var limitedSample = ToPcm16(normalizedSample);
                BinaryPrimitives.WriteInt16LittleEndian(
                    limitedPcm.AsSpan(sampleOffset),
                    limitedSample);
            }
            return limitedPcm;
        }

        if (format.Encoding != WaveFormatEncoding.IeeeFloat ||
            format.BitsPerSample != 32 ||
            bytesRecorded % sizeof(float) != 0)
        {
            throw new InvalidOperationException("Định dạng mẫu loopback thay đổi khi đang phát.");
        }

        var pcm = new byte[bytesRecorded / sizeof(float) * sizeof(short)];
        for (var sampleIndex = 0; sampleIndex < bytesRecorded / sizeof(float); sampleIndex++)
        {
            var sample = BitConverter.ToSingle(source, sampleIndex * sizeof(float));
            if (!float.IsFinite(sample))
            {
                sample = 0;
            }
            if (Math.Abs(sample) >= 1f)
            {
                fullScaleSamples++;
            }
            sample = ApplySoftLimiter(sample);
            var value = ToPcm16(sample);
            BinaryPrimitives.WriteInt16LittleEndian(
                pcm.AsSpan(sampleIndex * sizeof(short)),
                value);
        }
        return pcm;
    }

    private static float ApplySoftLimiter(float sample)
    {
        var magnitude = Math.Abs(sample);
        if (magnitude <= LimiterThreshold)
        {
            return sample;
        }

        var limitedMagnitude = LimiterThreshold +
            (1f - LimiterThreshold) *
            MathF.Tanh((magnitude - LimiterThreshold) / (1f - LimiterThreshold));
        return sample < 0 ? -limitedMagnitude : limitedMagnitude;
    }

    private static short ToPcm16(float sample)
    {
        var value = Math.Clamp(
            sample * 32768f,
            (float)short.MinValue,
            (float)short.MaxValue);
        return (short)value;
    }

    private sealed class LowLatencyLoopbackCapture : WasapiCapture
    {
        public LowLatencyLoopbackCapture(MMDevice captureDevice)
            : base(captureDevice, true, CaptureBufferMilliseconds)
        {
        }

        protected override AudioClientStreamFlags GetAudioClientStreamFlags() =>
            AudioClientStreamFlags.Loopback;
    }
}
