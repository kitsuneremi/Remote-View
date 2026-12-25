# RemoteView Windows Host

Ứng dụng WinForms .NET 8 cấu hình Virtual Display Driver đã được Microsoft ký, nhận cấu hình từ Android và stream virtual display/âm thanh qua TCP.

## Build

```powershell
dotnet build RemoteView.Host.csproj -c Release
```

## Chạy

1. Cài và mở Host; bộ cài không khởi động Virtual Display Driver.
2. Host quảng bá bằng multicast và chờ Android.
3. Khi Android kết nối, Host cài driver nếu cần, bật virtual display theo resolution/fps đã nhận, nhận điều khiển qua UDP 5002, stream video qua TCP 5003 và gửi âm thanh hệ thống qua TCP 5004.
4. Khi Android ngắt kết nối, Host đặt số virtual display về 0.

Host version: `1.3.0`. Host xác nhận yêu cầu `RVCONFIG` theo request ID để Client chỉ mở video sau khi cấu hình được nhận; các lần retry cùng request ID không áp dụng cấu hình lặp lại. Khi tất cả Client ngắt kết nối, Host cho phép thử phục hồi Virtual Display Driver lại ở phiên tiếp theo. Do log thực tế ghi nhận UMDF Code 43 khi thử 120 FPS, bản phát hành giới hạn yêu cầu ở 90 FPS. Host probe DXGI ở đúng FPS yêu cầu rồi thử các mức 75/60 nếu mức cao hơn không khởi tạo được. Khi FFmpeg có `ddagrab`, Host thử DXGI Desktop Duplication trực tiếp sang NVENC, có vẽ con trỏ chuột; nếu đường DXGI dừng thì fallback GDI/NVENC, sau đó JPEG khi NVENC không khả dụng. FFmpeg không được đóng gói cùng ứng dụng. NVENC dùng tune `ull`, delay/lookahead bằng 0, một surface và VBV buffer nhỏ để giảm hàng đợi. Bộ lọc DXGI chỉ tải frame xuống CPU khi cần scale, tránh lỗi khởi tạo filter khi stream ở độ phân giải gốc. Khi heartbeat hết hạn hoặc client đóng TCP, Host hủy session stream đang giữ socket để vòng accept sẵn sàng nhận kết nối lại. Âm thanh hệ thống được thu qua WASAPI loopback với buffer capture 20 ms và hàng đợi tối đa 8 khối để giới hạn audio cũ khi truyền chậm; nếu hàng đợi đầy Host dừng stream thay vì phát audio trễ/méo. Mỗi gói audio có watermark số frame đã capture để Client đo độ trễ capture-to-track xuyên suốt Host/TCP/AudioTrack. Host sửa lỗi đảo dấu khi đổi float sang PCM16, nguyên nhân làm biến dạng dạng sóng; đồng thời dùng soft limiter và ghi tỷ lệ mẫu chạm/vượt full-scale vào `%ProgramData%\RemoteView\host.log` để chẩn đoán clipping đầu vào. Endpoint phát mặc định trên Windows bị tắt tiếng trong lúc Client nhận audio, rồi khôi phục trạng thái cũ khi kết nối audio đóng. Thanh chất lượng điều chỉnh độ phân giải đầu ra (tối đa 2560px) và mức nén; giới hạn băng thông 1–50 Mbps chỉ áp dụng bitrate, 0 là không giới hạn. Host gửi frame keepalive khi chưa có ảnh để tránh Client hết thời gian chờ lúc driver khởi tạo. Host truy vấn `tailscale status --json` và gửi discovery unicast tới peer online; nếu Tailscale CLI không sẵn có, discovery LAN vẫn hoạt động và Host ghi cảnh báo vào log. Host ghi log tại `%ProgramData%\RemoteView\host.log`; driver ghi lỗi tại `%ProgramData%\RemoteView\driver-install-details.log`.

Để kết nối qua Tailscale, cài Tailscale riêng trên Windows và Android, đăng nhập cùng tailnet; Host sẽ tự tìm peer online để Android nhận discovery unicast. Nếu discovery bị chặn, có thể nhập IPv4 Tailscale hoặc MagicDNS. Bộ cài giới hạn cổng UDP 5002 và TCP 5003–5004 tới subnet cục bộ hoặc Tailscale; không cần chuyển tiếp cổng trên router. Android dùng touchpad/joystick, bàn phím và tay cầm được hệ điều hành nhận diện để gửi điều khiển tới Host. RTT được đo qua UDP và hiển thị trong bảng thông số Client.
