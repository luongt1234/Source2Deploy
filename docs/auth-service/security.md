# Vận hành bảo mật Auth Service

Trong môi trường production, bắt buộc dùng issuer qua HTTPS và chấm dứt TLS tại lớp biên (edge). Nếu reverse proxy chấm dứt TLS, hãy cấu hình Spring Boot forwarded headers và đảm bảo proxy ghi đè mọi header chuyển tiếp do client gửi lên. Chạy với profile `prod` và mount file signing JWK ở chế độ chỉ đọc từ secret store. Cookie phiên trình duyệt được đặt cờ `Secure`, `HttpOnly` và `SameSite=Lax`. Đăng nhập và đăng xuất cục bộ yêu cầu CSRF token. Các endpoint giao thức OAuth dùng cơ chế đối chiếu phiên và kiểm tra client sẵn có của Spring Authorization Server. Các endpoint JSON đăng ký và khôi phục tài khoản chỉ chấp nhận CORS origin tường minh và không cho phép cross-origin credentials.

## Khóa ký (Signing Keys)

Chuẩn bị private RSA JWK có độ dài tối thiểu 2048 bit (khuyến nghị 3072 bit). Dùng RFC 7638 thumbprint làm `kid` hoặc để hệ thống tự suy ra khi khởi động. Profile `dev` chỉ tự sinh khóa cục bộ khi file chưa tồn tại; cần dùng file hoặc volume bền vững để giữ nguyên khóa qua các lần khởi động lại.

Quy trình xoay vòng khóa (key rotation) không gián đoạn:
1. Tạo file JWKS chỉ chứa public key gồm khóa mới và các public key hiện tại đang giữ lại.
2. Triển khai trước toàn bộ các replica của Auth Service với private key hiện tại kèm public key mới trong tập JWKS bổ sung.
3. Tiếp theo, chuyển sang triển khai private key mới cùng file JWKS bổ sung chứa public key cũ và các khóa cần giữ lại.
4. Sau khi mọi access token và ID token phát hành bằng khóa cũ đã hết hạn (tính cả độ lệch đồng hồ và cửa sổ đăng xuất), gỡ bỏ public key cũ.

Luôn giữ đồng bộ file khóa giữa mọi replica của Auth Service. Tập public key được công bố qua endpoint `/oauth2/jwks`.

## Bảo vệ thông tin xác thực và chống lạm dụng

Mật khẩu người dùng được băm bằng BCrypt với `cost = 12`. Khi đăng ký, mật khẩu phải dài tối thiểu 12 ký tự và tối đa 72 byte UTF-8. Phản hồi đăng nhập thất bại luôn ở dạng tổng quát để tránh dò tài khoản. Bộ giới hạn tần suất (rate limiter) áp dụng hạn mức theo địa chỉ peer trực tiếp và tên đăng nhập; cần kết hợp thêm rate limit ở lớp edge nếu có reverse proxy phía trước và đảm bảo biên tin cậy proxy trước khi lấy địa chỉ IP thật của client.

Chỉ bật tính năng khôi phục tài khoản sau khi đã cấu hình máy chủ SMTP. Các endpoint yêu cầu xác minh/đặt lại mật khẩu luôn trả `202` cho payload hợp lệ bất kể tài khoản có tồn tại hay không. Mỗi mã khôi phục chỉ dùng một lần, được lưu dưới dạng hash và có thời hạn cố định. Khi đặt lại mật khẩu thành công, hệ thống tăng phiên bản credential và thu hồi toàn bộ OAuth authorization đã lưu để các phiên trình duyệt cũ không thể tiếp tục xin token.

Confidential client nhận refresh token xoay vòng; việc dùng lại một refresh token đã từng xoay vòng trong thời hạn gốc sẽ vô hiệu hóa toàn bộ grant còn lại. Các bảng OAuth và bản sao lưu cơ sở dữ liệu cần được kiểm soát truy cập chặt và mã hóa khi lưu trữ (encryption at rest). Spring JDBC lưu token và metadata phục vụ thu hồi, introspection và UserInfo. Không ghi log request body, query string hay header `Authorization` ở lớp edge. Nếu triển khai nhiều replica Auth Service, cần bật session affinity cho trình duyệt hoặc sử dụng shared session store.
