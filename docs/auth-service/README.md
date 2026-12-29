# Auth Service (Source2Deploy)

`auth-service` quản lý tài khoản, đăng nhập, xác minh email, đặt lại mật khẩu, OAuth client, xác nhận ủy quyền (consent) và phát hành token. Service sử dụng Java 21, Spring Boot 3.5.16 và Spring Authorization Server 1.5.8. API Gateway chạy trên nền Spring Boot 3.3.5 của hệ thống và xác thực chữ ký access JWT bằng Spring Security Resource Server.

## Phát triển cục bộ

```sh
docker compose up --build --wait auth-service
curl -fsS http://localhost:8089/actuator/health
curl -fsS http://localhost:8089/.well-known/openid-configuration
```

Docker Compose chạy một instance PostgreSQL 16 riêng cho `auth-service` và tự động áp dụng các migration Flyway khi khởi động. Cơ sở dữ liệu và khóa ký (signing key) phát triển nằm trên các named volume tách biệt. Cổng của `auth-service` chỉ bind vào loopback. Chạy `docker compose up --build --wait` để dựng toàn bộ hệ thống. API Gateway mở các API ứng dụng ở cổng 8080; cổng HTTP của các backend service là nội bộ trong mạng Compose và các service nghiệp vụ trao đổi sự kiện qua Kafka. Public client mặc định cho môi trường dev là `source2deploy-web` với callback `http://localhost:5173/callback`. Chạy OIDC client tại origin đó hoặc khai báo chính xác callback trong `AUTH_DEV_REDIRECT_URIS`.

Nếu chạy trực tiếp bằng Java trên máy host, hãy chuẩn bị một instance PostgreSQL có sẵn database trống `auth_db`, thiết lập `AUTH_DB_URL`, `AUTH_DB_USERNAME`, `AUTH_DB_PASSWORD` và chạy từ thư mục gốc repository:

```sh
mvn -pl auth-service -am package -DskipTests
java -jar auth-service/target/auth-service-1.0.0-SNAPSHOT.jar --spring.profiles.active=dev
```

## Cấu hình

| Biến cấu hình | Mục đích và giá trị mặc định |
| --- | --- |
| `SERVER_PORT` | Cổng lắng nghe HTTP của Auth Service, mặc định `8089`. |
| `AUTH_PORT` | Cổng publish trên host của Compose. Cần khớp với URL công khai trong `AUTH_ISSUER`. |
| `AUTH_DB_URL`, `AUTH_DB_USERNAME`, `AUTH_DB_PASSWORD` | Thông tin kết nối PostgreSQL. Compose tự cung cấp giá trị local. |
| `AUTH_ISSUER` | Origin công khai của issuer (không có dấu `/` ở cuối). Dev mặc định là `http://localhost:8089`. |
| `AUTH_AUDIENCE` | Giá trị `aud` kỳ vọng cho API, mặc định `source2deploy-api`. |
| `AUTH_SIGNING_KEY`, `AUTH_PREVIOUS_KEYS` | Đường dẫn file private RSA JWK và file public JWKS tùy chọn (phục vụ xoay vòng khóa). |
| `AUTH_JWKS_URI`, `AUTH_SERVICE_URL` | URL lấy public key và upstream user-API cho Gateway. Compose dùng DNS container nội bộ. |
| `AUTH_ACCESS_LIFETIME`, `AUTH_REFRESH_LIFETIME`, `AUTH_CODE_LIFETIME` | Thời hạn token/code: mặc định lần lượt 5 phút, 8 giờ và 2 phút. |
| `AUTH_CORS_ORIGINS`, `GATEWAY_CORS_ORIGINS` | Danh sách frontend origin (ngăn cách bởi dấu phẩy) được phép gọi tới Auth / Gateway. |
| `AUTH_DEV_CLIENT_ID`, `AUTH_DEV_REDIRECT_URIS`, `AUTH_DEV_POST_LOGOUT_URIS`, `AUTH_DEV_CLIENT_CONSENT` | Cấu hình OAuth client mặc định ở môi trường phát triển. |
| `AUTH_RECOVERY_ENABLED`, `AUTH_MAIL_FROM`, `SPRING_MAIL_HOST` | Bật tính năng khôi phục tài khoản cùng địa chỉ người gửi và máy chủ SMTP. Dùng cấu hình SMTP chuẩn của Spring Boot cho xác thực, cổng và TLS. |
| `AUTH_LIMITS_LOGIN_IP`, `AUTH_LIMITS_LOGIN_PAIR`, `AUTH_LIMITS_LOGIN_ACCOUNT`, `AUTH_LIMITS_REGISTRATION`, `AUTH_LIMITS_TOKEN` | Giới hạn số request mỗi phút, mặc định lần lượt là `60`, `8`, `25`, `10` và `180`. |

## Khóa xác thực nội bộ của Gateway

Compose tự sinh một khóa 256-bit riêng cho từng backend service và cho account API của `auth-service`. Mỗi backend chỉ mount đúng khóa của riêng nó; Gateway mount tất cả các khóa ở chế độ chỉ đọc (read-only). Các volume khóa được giữ bền vững qua các lần khởi động lại.

Khi triển khai ngoài Compose, hãy tạo một khóa hex chữ thường dài 64 ký tự cho mỗi dịch vụ đích trong secret manager. Mount khóa của từng backend qua `GATEWAY_KEY_FILE`, và mount cùng các khóa đó ở chế độ chỉ đọc trên Gateway tại `GATEWAY_KEY_DIRECTORY/<route-id>/key`. Account API dùng route ID `auth-user-api`; các route WebSocket của build và monitoring dùng lại khóa của service tương ứng. Sau khi cập nhật khóa đã mount, cần khởi động lại đồng thời Gateway và các service liên quan. Ở môi trường production, bắt buộc sử dụng mạng riêng và TLS cho các kết nối mang khóa này.

Thiết lập `GATEWAY_ORIGIN` trên các backend bằng đúng origin công khai của Gateway (ví dụ `https://api.example.com`). Đây là browser origin duy nhất được phép ở backend API; truy cập HTTP trực tiếp bị kiểm soát bởi khóa nội bộ. Cấu hình origin của frontend tại `GATEWAY_CORS_ORIGINS` cho các API công khai và `AUTH_CORS_ORIGINS` cho các endpoint công khai của issuer.

## Kiểm thử

```sh
mvn test
```

Cần có Docker Engine đang chạy. Cấu hình kiểm thử của `auth-service` sử dụng Docker API `1.44` để tương thích với các phiên bản Docker Engine mới; với daemon cũ hơn, truyền phiên bản hỗ trợ qua `-Dapi.version`. Bộ kiểm thử tích hợp của Auth Service tự khởi chạy container PostgreSQL riêng và kiểm tra toàn bộ filter chain thật của Spring Security và Spring Authorization Server.

Xem thêm: [kiến trúc](architecture.md), [luồng OAuth2.1 & OIDC](oauth-flow.md), [xác thực JWT](jwt-authentication.md), [phân quyền RBAC](rbac.md), [vận hành bảo mật](security.md) và [danh mục API](api.md).
