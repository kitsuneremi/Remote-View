using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Text.Json;

namespace RemoteView.Host;

internal sealed class TailscalePeerDiscovery
{
    private static readonly TimeSpan RefreshInterval = TimeSpan.FromSeconds(5);
    private static readonly TimeSpan RetryInterval = TimeSpan.FromSeconds(15);
    private readonly Action<string> _onStatus;
    private IPAddress[] _peerAddresses = [];
    private DateTimeOffset _refreshAfter;
    private string? _lastReportedError;
    private bool _sendErrorReported;

    public TailscalePeerDiscovery(Action<string> onStatus)
    {
        _onStatus = onStatus;
    }

    public async Task SendDiscoveryAsync(
        UdpClient socket,
        byte[] payload,
        CancellationToken cancellationToken)
    {
        if (DateTimeOffset.UtcNow >= _refreshAfter)
        {
            RefreshPeers();
        }

        var sendFailed = false;
        foreach (var address in _peerAddresses)
        {
            try
            {
                await socket.SendAsync(
                    payload,
                    new IPEndPoint(address, 5001),
                    cancellationToken);
            }
            catch (SocketException ex) when (!cancellationToken.IsCancellationRequested)
            {
                sendFailed = true;
                if (!_sendErrorReported)
                {
                    _sendErrorReported = true;
                    _onStatus($"Không gửi được discovery Tailscale: {ex.Message}");
                }
            }
        }
        if (!sendFailed)
        {
            _sendErrorReported = false;
        }
    }

    private void RefreshPeers()
    {
        _refreshAfter = DateTimeOffset.UtcNow + RefreshInterval;
        var executable = FindExecutable();
        if (executable is null)
        {
            _peerAddresses = [];
            ReportError("Không tìm thấy tailscale.exe; discovery qua Tailscale đã tắt.");
            return;
        }

        try
        {
            _peerAddresses = ParseOnlinePeers(ReadStatus(executable));
            _lastReportedError = null;
        }
        catch (Exception ex) when (
            ex is IOException or
            InvalidOperationException or
            System.ComponentModel.Win32Exception or
            UnauthorizedAccessException or
            System.Security.SecurityException or
            JsonException or
            AggregateException or
            TimeoutException)
        {
            _peerAddresses = [];
            _refreshAfter = DateTimeOffset.UtcNow + RetryInterval;
            ReportError($"Không thể tìm peer Tailscale: {ex.Message}");
        }
    }

    private void ReportError(string message)
    {
        if (!string.Equals(_lastReportedError, message, StringComparison.Ordinal))
        {
            _lastReportedError = message;
            _onStatus(message);
        }
    }

    private static string? FindExecutable()
    {
        var candidates = new List<string>();
        var path = Environment.GetEnvironmentVariable("PATH");
        if (!string.IsNullOrWhiteSpace(path))
        {
            candidates.AddRange(path.Split(Path.PathSeparator)
                .Where(directory => !string.IsNullOrWhiteSpace(directory))
                .Select(directory =>
                    Path.Combine(directory.Trim().Trim('"'), "tailscale.exe")));
        }

        foreach (var programFiles in new[]
                 {
                     Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles),
                     Environment.GetFolderPath(Environment.SpecialFolder.ProgramFilesX86)
                 })
        {
            if (!string.IsNullOrWhiteSpace(programFiles))
            {
                candidates.Add(Path.Combine(programFiles, "Tailscale", "tailscale.exe"));
            }
        }

        return candidates.FirstOrDefault(File.Exists);
    }

    private static string ReadStatus(string executable)
    {
        using var process = Process.Start(new ProcessStartInfo
        {
            FileName = executable,
            UseShellExecute = false,
            CreateNoWindow = true,
            RedirectStandardOutput = true,
            RedirectStandardError = true,
            ArgumentList = { "status", "--json" }
        }) ?? throw new InvalidOperationException("Không khởi chạy được tailscale.exe.");

        var outputTask = process.StandardOutput.ReadToEndAsync();
        var errorTask = process.StandardError.ReadToEndAsync();
        if (!process.WaitForExit(5_000))
        {
            process.Kill(entireProcessTree: true);
            process.WaitForExit(1_000);
            throw new TimeoutException("tailscale status --json quá thời gian chờ.");
        }

        Task.WaitAll(outputTask, errorTask);
        if (process.ExitCode != 0)
        {
            throw new InvalidOperationException(
                $"tailscale status --json thất bại ({process.ExitCode}): {errorTask.Result.Trim()}");
        }

        return outputTask.Result;
    }

    private static IPAddress[] ParseOnlinePeers(string status)
    {
        using var document = JsonDocument.Parse(status);
        if (!document.RootElement.TryGetProperty("Peer", out var peers) ||
            peers.ValueKind != JsonValueKind.Object)
        {
            return [];
        }

        var addresses = new HashSet<IPAddress>();
        foreach (var peer in peers.EnumerateObject())
        {
            if (!peer.Value.TryGetProperty("Online", out var online) ||
                online.ValueKind != JsonValueKind.True ||
                !peer.Value.TryGetProperty("TailscaleIPs", out var peerAddresses) ||
                peerAddresses.ValueKind != JsonValueKind.Array)
            {
                continue;
            }

            foreach (var addressValue in peerAddresses.EnumerateArray())
            {
                if (addressValue.ValueKind == JsonValueKind.String &&
                    IPAddress.TryParse(addressValue.GetString(), out var address) &&
                    address.AddressFamily == AddressFamily.InterNetwork)
                {
                    addresses.Add(address);
                }
            }
        }

        return addresses.ToArray();
    }
}
