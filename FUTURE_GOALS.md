# Mục tiêu đã triển khai

Các mục điều khiển và kết nối mạng ảo đã được triển khai, sau đó hoàn thiện trong RemoteView v1.2.6.

## 1. Điều khiển máy Host từ Android

- Chuyển giữa touchpad tương đối và joystick ảo; chạm để click trái, nhấn giữ để click phải.
- Dùng bàn phím Android để gửi văn bản, hoặc bàn phím vật lý để gửi phím.
- Nhận nút bấm, D-pad và cần analog của tay cầm Android.

## 2. Tìm và kết nối qua Tailscale

- Khi Windows Host có Tailscale CLI và đang online, Host lấy danh sách peer online bằng `tailscale status --json` rồi gửi discovery unicast; Android tự hiện Host trong danh sách mà không cần nhập IP.
- Nếu discovery bị chặn, vẫn có thể nhập IPv4 Tailscale hoặc tên MagicDNS thủ công. Cài Tailscale riêng trên Android và Windows, đăng nhập cùng tailnet; không mở cổng dịch vụ ra Internet công cộng.
- Menu có thanh chỉnh chất lượng/độ phân giải và giới hạn băng thông 1–50 Mbps (0 là không giới hạn), không còn nút profile tiết kiệm dữ liệu.
- Bảng thông số hiển thị FPS, tốc độ mạng và RTT đo giữa Android với Host.
