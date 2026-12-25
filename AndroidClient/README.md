# RemoteView Android Client

Ứng dụng Kotlin tìm Windows Host bằng UDP multicast/broadcast và probe subnet Wi‑Fi. Khi Host chạy Tailscale CLI, Host còn gửi discovery unicast tới các peer đang online trong tailnet, nên Android tự thấy Host qua Tailscale mà không cần nhập IP. Có thể nhập IP Tailscale hoặc MagicDNS thủ công nếu discovery bị chặn.

## Build

Mở thư mục bằng Android Studio hoặc chạy Gradle 8.13:

```powershell
gradle -p . assembleDebug
```

## Chạy

1. Cài APK.
2. App tự hiển thị độ phân giải vật lý, tần số quét và density.
3. Chạm host trong danh sách. Nếu không thấy host, nhập IP Windows host, IPv4 Tailscale hoặc tên MagicDNS trong mục thêm host thủ công.
4. WindowsHost tạo hoặc cập nhật virtual display theo đúng thông số màn hình Android.
5. App chuyển sang chiều ngang, tự kết nối TCP 5003 để nhận hình ảnh; mặc định kết nối TCP 5004 để nhận âm thanh hệ thống và phát qua loa Android.
6. Bấm icon menu nhỏ để mở/đóng bảng chọn bên cạnh; thanh `Độ mờ menu` điều chỉnh độ trong suốt để menu ít che hình.
7. Nút `Âm thanh: bật/tắt` trong menu ngắt hoặc nối lại audio mà không ngắt hình; lựa chọn được lưu cho các phiên sau.
8. Menu luân phiên giữa `Touchpad` (rê tương đối, chạm click trái, nhấn giữ click phải), joystick ảo và `Tắt điều khiển`. Khi tắt, thao tác chạm, bàn phím và tay cầm không gửi input tới Host. `Bàn phím` mở bàn phím Android để gửi văn bản khi điều khiển được bật.
9. Thanh `Chất lượng hình ảnh` điều chỉnh độ phân giải (tối đa 2560px) và mức nén. Thanh `Giới hạn băng thông` đặt mục tiêu 1–50 Mbps; 0 là không giới hạn. Giới hạn bitrate thấp có thể làm giảm độ nét; bitrate được điều khiển độc lập với kích thước khung hình.
10. Bảng thông số hiển thị FPS, tốc độ mạng, RTT, mất gói và các chỉ số queue/độ trễ audio chính.

Client version: `1.3.0` (yêu cầu Host 1.2.13+ cho audio; protocol gửi watermark frame để đo độ trễ capture-to-track. Các tính năng màn hình/điều khiển vẫn tương thích Host 1.2.8+). Client yêu cầu chế độ AudioTrack low-latency, đặt buffer mục tiêu 80 ms và prebuffer 40 ms; thiết bị vẫn có thể áp dụng buffer tối thiểu lớn hơn. Lựa chọn nhận audio bật mặc định và lưu giữa các phiên; có thể tắt/bật riêng trong menu mà không ngắt hình. Bảng thông số gọn giữ FPS, tốc độ mạng, RTT, mất gói, queue audio và capture-to-track. Client hỗ trợ discovery LAN/Tailscale, điều khiển touchpad/joystick/bàn phím/tay cầm, H.264 và JPEG fallback. Khi Client nhận audio, Host tắt tiếng endpoint phát mặc định và khôi phục trạng thái trước đó khi ngắt; cần cho phép TCP 5004 qua firewall. Input UDP được gửi tuần tự trên worker thread thay vì UI thread; khi stream lỗi Client không còn gửi gói disconnect cũ có thể đua với lần kết nối lại. Lỗi phát sinh trong handler touch được ghi bằng tag `RemoteView.Input` trong logcat. Cài Tailscale riêng trên Android và Windows, đăng nhập cùng tailnet; không cần mở/chuyển tiếp cổng ra Internet. Yêu cầu tạo màn hình ảo được gửi kèm mã yêu cầu, Host phải xác nhận trước khi Client mở luồng video. Decoder H.264 xả output khi hết input buffer và bỏ frame trễ thay vì làm ngắt kết nối. Giao diện dùng màu nhấn teal `#18E0D9`, overlay `#8718E0D9` và nền sáng đồng bộ với Host.
