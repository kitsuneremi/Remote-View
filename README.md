# RemoteView

RemoteView tạo một virtual display Windows có thể stream qua LAN hoặc Tailscale. Host Windows cấu hình Virtual Display Driver của VirtualDrivers (MikeTheTech); Android tự đọc độ phân giải vật lý/tần số quét của màn hình, tìm host và chạm host để cấu hình monitor theo đúng thông số Android.

## Thành phần

- `VirtualDriver`: script cài/gỡ/restart Virtual Display Driver đã được Microsoft ký.
- `WindowsHost`: C# WinForms ghi cấu hình Virtual Display Driver, nhận đầu vào chuột/bàn phím, chụp virtual display, mã hóa H.264 bằng NVIDIA NVENC khi client hỗ trợ và FFmpeg sẵn có; tự fallback JPEG nếu không có, đồng thời chuyển âm thanh hệ thống tới Android.
- `AndroidClient`: Kotlin app tìm host qua LAN hoặc nhận discovery unicast từ Host trên Tailscale, gửi cấu hình và giải mã H.264 bằng MediaCodec.
- `Installer`: Inno Setup package cài WindowsHost; virtual display chỉ được kích hoạt theo yêu cầu kết nối.

## File đã build

- Windows installer: `dist\Installer\RemoteView-Setup-1.3.0.exe`
- Android APK: `dist\AndroidClient\RemoteView.apk` (Client 1.3.0)
- Windows standalone: `dist\WindowsHost\RemoteView.Host-1.3.0.exe` (cùng thư mục với `Install-Driver.ps1`)

## RemoteView 1.3.0 — Đã triển khai

- Windows Host tạo virtual display theo yêu cầu khi Client kết nối, chỉ tắt khi không còn Client; Host có thể thử phục hồi driver lại sau khi phiên cuối ngắt.
- Stream video độ trễ thấp qua DXGI/NVENC, tự fallback GDI/NVENC hoặc JPEG; discovery hoạt động trên LAN và Tailscale.
- Điều khiển Host từ Android bằng touchpad, joystick, bàn phím và tay cầm; Client hỗ trợ giới hạn chất lượng/băng thông, RTT và packet-loss.
- Truyền âm thanh WASAPI sang Android; sửa lỗi chuyển PCM gây méo, giảm queue/độ trễ, thêm thông số chẩn đoán và nút bật/tắt nhận audio độc lập với hình ảnh.
- Xác nhận cấu hình có request ID, heartbeat và xử lý đóng stream để các lần kết nối lại không dùng phiên cũ.
- Đóng gói Host/Client/installer cùng phiên bản 1.3.0; Host installer cấu hình firewall cho LAN/Tailscale và cài driver theo nhu cầu.

Cài `RemoteView-Setup-1.3.0.exe` bằng quyền Administrator và `RemoteView.apk` trên Android. FFmpeg cần có encoder `h264_nvenc` và nằm trong `PATH` để dùng NVENC; Host tự fallback sang JPEG nếu không khả dụng. Virtual Display Driver được xác minh chữ ký/checksum và cài bằng nefcon khi Client đầu tiên kết nối; không cần bật test signing hoặc tắt Secure Boot.

Cài `RemoteView.apk` trên Android bằng Android Studio hoặc `adb install -r RemoteView.apk`. Mở app, chạm Host trong danh sách để kết nối. Cài Tailscale riêng trên hai thiết bị và đăng nhập cùng tailnet; Host dùng `tailscale status --json` để gửi discovery unicast tới các peer online. Nếu discovery bị chặn hoặc CLI không sẵn có, có thể nhập IPv4 Tailscale hoặc MagicDNS thủ công. Không cần mở cổng ra Internet công cộng.

## Phiên bản
Yêu cầu nâng phiên bản nhỏ mỗi lần chỉnh sửa (ví dụ 1.1.1 lên 1.1.2)

v1.2.0 tối ưu capture DXGI và cấu hình NVENC độ trễ thấp để xử lý vấn đề FPS/độ trễ. v1.2.1 thử nghiệm stream tới 120 FPS nhưng gặp UMDF Code 43. v1.2.2 tạm quay về 60 FPS; v1.2.3 thử nghiệm nấc 90 FPS. v1.2.4 probe DXGI theo đúng FPS yêu cầu và tự thử lần lượt 90, 75, 60 FPS để chọn mức capture trực tiếp hoạt động được. v1.2.5 bổ sung điều khiển từ xa và Tailscale thủ công. v1.2.6 thêm tự tìm Host qua tailnet, touchpad, giới hạn chất lượng/băng thông, keepalive lúc khởi tạo stream và hiển thị RTT. v1.2.7 sửa filter DXGI/NVENC gây khởi tạo lỗi, giảm VBV buffer để hạn chế hàng đợi trễ, giữ độ phân giải theo thanh chất lượng độc lập với giới hạn bitrate, bắt lỗi gửi input để không làm crash Client và thêm chế độ tắt điều khiển. v1.2.8 bổ sung hủy TCP stream khi heartbeat hết hạn/client đóng kết nối để Host nhận lại kết nối mới. v1.2.9 chuyển thao tác input UDP sang worker tuần tự trên Client để tránh `NetworkOnMainThreadException`. v1.2.10 bỏ gói disconnect cũ khi lỗi stream để tránh xóa nhầm phiên kết nối lại. v1.2.11 thêm truyền âm thanh hệ thống Windows sang Android và tự tắt tiếng/khôi phục đầu ra cục bộ trong phiên. v1.2.12 tăng đệm phát audio và ngăn rơi gói để giảm rè. v1.2.13 hiển thị loss của probe UDP và underrun AudioTrack, tăng đệm khởi động audio để hạn chế rớt mẫu. v1.2.14 sửa lỗi đảo dấu mẫu âm gây méo nặng, thêm limiter mềm và log tỷ lệ mẫu chạm/vượt full-scale. v1.2.15 giảm buffer AudioTrack mục tiêu còn 120 ms và prebuffer xuống 60 ms để hạ độ trễ. v1.2.16 yêu cầu Android AudioTrack low-latency, bỏ nhân đôi buffer tối thiểu và giảm mục tiêu xuống 80 ms/prebuffer 40 ms. v1.2.17 bổ sung hiển thị queue AudioTrack và queue TCP audio trực tiếp trên Client để xác định nguồn độ trễ. v1.2.18 giảm WASAPI capture xuống 20 ms và giới hạn hàng đợi Host để giảm trễ tích lũy. v1.2.19 thêm watermark frame nguồn vào gói audio và hiển thị độ trễ capture-to-track trên Client. v1.2.20 hiển thị mode AudioTrack thực tế và thiết bị đầu ra đang route trên Client.
v1.2.0 tối ưu capture DXGI và cấu hình NVENC độ trễ thấp để xử lý vấn đề FPS/độ trễ. v1.2.1 thử nghiệm stream tới 120 FPS nhưng gặp UMDF Code 43. v1.2.2 tạm quay về 60 FPS; v1.2.3 thử nghiệm nấc 90 FPS. v1.2.4 probe DXGI theo đúng FPS yêu cầu và tự thử lần lượt 90, 75, 60 FPS để chọn mức capture trực tiếp hoạt động được. v1.2.5 bổ sung điều khiển từ xa và Tailscale thủ công. v1.2.6 thêm tự tìm Host qua tailnet, touchpad, giới hạn chất lượng/băng thông, keepalive lúc khởi tạo stream và hiển thị RTT. v1.2.7 sửa filter DXGI/NVENC gây khởi tạo lỗi, giảm VBV buffer để hạn chế hàng đợi trễ, giữ độ phân giải theo thanh chất lượng độc lập với giới hạn bitrate, bắt lỗi gửi input để không làm crash Client và thêm chế độ tắt điều khiển. v1.2.8 bổ sung hủy TCP stream khi heartbeat hết hạn/client đóng kết nối để Host nhận lại kết nối mới. v1.2.9 chuyển thao tác input UDP sang worker tuần tự trên Client để tránh `NetworkOnMainThreadException`. v1.2.10 bỏ gói disconnect cũ khi lỗi stream để tránh xóa nhầm phiên kết nối lại. v1.2.11 thêm truyền âm thanh hệ thống Windows sang Android và tự tắt tiếng/khôi phục đầu ra cục bộ trong phiên. v1.2.12 tăng đệm phát audio và ngăn rơi gói để giảm rè. v1.2.13 hiển thị loss của probe UDP và underrun AudioTrack, tăng đệm khởi động audio để hạn chế rớt mẫu. v1.2.14 sửa lỗi đảo dấu mẫu âm gây méo nặng, thêm limiter mềm và log tỷ lệ mẫu chạm/vượt full-scale. v1.2.15 giảm buffer AudioTrack mục tiêu còn 120 ms và prebuffer xuống 60 ms để hạ độ trễ. v1.2.16 yêu cầu Android AudioTrack low-latency, bỏ nhân đôi buffer tối thiểu và giảm mục tiêu xuống 80 ms/prebuffer 40 ms. v1.2.17 bổ sung hiển thị queue AudioTrack và queue TCP audio trực tiếp trên Client để xác định nguồn độ trễ. v1.2.18 giảm WASAPI capture xuống 20 ms và giới hạn hàng đợi Host để giảm trễ tích lũy. v1.2.19 thêm watermark frame nguồn vào gói audio và hiển thị độ trễ capture-to-track trên Client. v1.2.20 hiển thị mode AudioTrack thực tế và thiết bị đầu ra đang route trên Client. v1.2.21 thêm menu bật/tắt nhận audio riêng và rút gọn bảng thông số.
v1.2.22 cho phép Host thử phục hồi Virtual Display Driver lại sau khi toàn bộ Client ngắt kết nối.
v1.3.0 đóng gói Host, Android Client và installer đồng bộ; tổng hợp các tính năng stream, audio, điều khiển từ xa, discovery LAN/Tailscale và phục hồi kết nối.

## Luồng

1. `RemoteView-Setup-1.3.0.exe` cài WindowsHost mà không khởi động Virtual Display Driver.
2. WindowsHost quảng bá Host bằng multicast/broadcast UDP 5001; khi Tailscale hoạt động, Host gửi thêm unicast discovery tới peer online.
3. Android tự tìm host và hiển thị tên/IP.
4. Android tự đọc độ phân giải vật lý/tần số quét rồi chạm host.
5. Android gửi `RVCONFIG` với mã yêu cầu tới UDP 5002 và chờ Host xác nhận trước khi mở luồng video; các lần thử lại không áp dụng cấu hình lặp lại.
6. WindowsHost cài driver nếu cần, bật monitor theo cấu hình Android, stream video qua TCP 5003 và gửi âm thanh qua TCP 5004; đầu vào điều khiển được gửi qua UDP 5002.
7. Android gửi heartbeat mỗi 2 giây và ping đo RTT mỗi giây; nếu Host không nhận heartbeat trong 8 giây, Host xem client đã offline và đóng virtual display nếu không còn client nào. Ngắt kết nối bình thường cũng đóng màn ảo. Android bỏ frame cũ khi giải mã chậm. Thanh chất lượng điều chỉnh độ phân giải (tối đa 2560px) và nén; thanh băng thông chỉ đặt giới hạn bitrate 1–50 Mbps hoặc không giới hạn. Giới hạn bitrate thấp có thể làm giảm độ nét.

RemoteView Host và Client 1.3.0 hỗ trợ stream tối đa 90 FPS theo khả năng capture; Host probe DXGI ở FPS yêu cầu rồi thử các mức 75/60 FPS nếu cần. Host hiển thị địa chỉ IPv4 LAN/Tailscale, cho phép cấu hình khởi động cùng Windows và ghi lịch sử kết nối tại `%ProgramData%\RemoteView\host.log`; chỉ cho phép một Host chạy mỗi máy. Đóng cửa sổ Host cho phép thu xuống khay hoặc thoát hoàn toàn. Lỗi cài driver được ghi tại `%ProgramData%\RemoteView\driver-install-details.log`; Code 43 được phục hồi bằng cách tạo lại device node và đưa cấu hình về 1920x1080@60, sau đó virtual display chỉ bật khi Client kết nối.

Khi stream, touchpad dùng rê tương đối, chạm để click trái và nhấn giữ để click phải; menu luân phiên giữa touchpad, joystick ảo và tắt điều khiển. Bàn phím Android gửi văn bản, còn bàn phím/tay cầm vật lý được hỗ trợ khi bật điều khiển. Hai thanh kéo chỉnh chất lượng/độ phân giải và giới hạn băng thông. Giới hạn bitrate là mục tiêu mã hóa, không phải bảo đảm mức tiêu thụ dữ liệu cố định.

Trong khi stream, Host ghi thống kê DXGI/NVENC trực tiếp hoặc capture+scale, pipeline H.264/NVENC hay JPEG và gửi TCP mỗi 5 giây vào `%ProgramData%\RemoteView\host.log`. Android ghi thời gian nhận/giải mã và frame bị thay thế mỗi 5 giây vào thư mục `Downloads` với tên `RemoteView-stream-*.log`; đồng thời giữ bản trong thư mục riêng của ứng dụng. Host ưu tiên DXGI Desktop Duplication trực tiếp sang NVENC; encoder đặt tune ultra-low-latency, delay/lookahead bằng 0 và một surface để hạn chế frame chờ. Fallback GDI/NVENC vẫn được giữ lại.

Android giải mã H.264 trực tiếp ra TextureView bằng MediaCodec; luồng JPEG fallback được giải mã về RGB_565.

Virtual Display Driver luôn ở trạng thái tắt khi Windows khởi động hoặc khi không có Android kết nối. Host chỉ bật driver sau khi nhận `RVCONFIG`, rồi tắt lại khi Android ngắt kết nối hoặc đóng ứng dụng.

Trong giao diện Windows Host có tùy chọn `Khởi động cùng Windows`. Khi bật, RemoteView chạy ẩn ở tray sau khi Windows khởi động; lần khởi chạy này và các instance trùng lặp không bật cửa sổ cảnh báo.

## Build lại

Windows installer:

```powershell
cd Installer
.\Build-Installer.ps1
```

Android APK:

```powershell
cd AndroidClient
gradle clean assembleDebug
```

## Discovery

Discovery LAN dùng UDP multicast `239.255.255.250:5001`, broadcast `255.255.255.255:5001` và probe subnet Wi‑Fi tới UDP 5002. Discovery Tailscale dùng Host CLI để lấy IPv4 các peer online rồi gửi unicast UDP 5001; Tailscale không chuyển tiếp broadcast/multicast. Cấu hình, điều khiển và ping RTT dùng UDP 5002; video dùng TCP 5003, âm thanh dùng TCP 5004. Bộ cài Windows giới hạn các cổng stream/điều khiển từ subnet cục bộ và dải IPv4 Tailscale `100.64.0.0/10`.

Với Tailscale, cài ứng dụng Tailscale trên Android và Windows, đăng nhập cùng tailnet, và để `tailscale.exe` có sẵn trên Windows Host. Nếu CLI hoặc ACL tailnet chặn discovery, nhập IPv4 Tailscale/MagicDNS thủ công.
