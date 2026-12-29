# API của Auth Service

## Các endpoint quản lý tài khoản

Mọi request body JSON đều yêu cầu header `Content-Type: application/json`.

| Phương thức và đường dẫn | Quyền truy cập | Dữ liệu đầu vào và phản hồi thành công |
| --- | --- | --- |
| `POST /api/v1/auth/register` | Công khai | `username`, `email`, `password` → `201` kèm thông tin tài khoản. |
| `GET /api/v1/users/me` | Bearer, `identity:read` | `200` gồm `id`, `username`, `email`, `emailVerified` và `createdAt`. |
| `GET /api/v1/users/me/permissions` | Bearer, `identity:read` | `200` gồm mảng `roles` và `permissions`. |
| `POST /api/v1/auth/request-verification` | Công khai (khi bật recovery) | `email` → `202`. |
| `POST /api/v1/auth/verify-email` | Công khai (khi bật recovery) | `token` → `204`. |
| `POST /api/v1/auth/forgot-password` | Công khai (khi bật recovery) | `email` → `202`. |
| `POST /api/v1/auth/reset-password` | Công khai (khi bật recovery) | `token`, `password` → `204`. |

Request sai định dạng trả về `400`. Đăng ký trùng tài khoản trả về `409` dạng tổng quát (không tiết lộ thông tin). Request vượt ngưỡng giới hạn tần suất trả về `429` kèm header `Retry-After`. Hãy gọi trực tiếp tới origin của Auth Service cho đăng ký, điều hướng trình duyệt và các endpoint giao thức OAuth/OIDC; gửi các request lấy thông tin người dùng hiện tại (`/api/v1/users/me*`) qua API Gateway.

## Các endpoint giao thức Spring Authorization Server

Các endpoint `token`, `revoke` và `introspect` nhận POST body dạng `application/x-www-form-urlencoded`. Với confidential client, gửi thông tin xác thực qua form body hoặc HTTP Basic trên kết nối TLS. Không truyền tham số nhạy cảm trên query string của URL.

| Phương thức và đường dẫn | Mục đích |
| --- | --- |
| `GET /login`, `POST /login` | Biểu mẫu đăng nhập trình duyệt và gửi form có bảo vệ CSRF. |
| `POST /logout` | Đăng xuất phiên trình duyệt cục bộ (yêu cầu CSRF token). |
| `GET /oauth2/authorize` | Bắt đầu luồng Authorization Code với PKCE (màn hình consent dùng cùng endpoint). |
| `POST /oauth2/token` | Đổi authorization code lấy token hoặc làm mới token cho confidential client (form-encoded). |
| `POST /oauth2/revoke` | Thu hồi token bằng thông tin xác thực của confidential client. |
| `POST /oauth2/introspect` | Cho phép confidential client kiểm tra trạng thái access/refresh token thuộc phạm vi của chính mình; token ngoài phạm vi trả về `{"active":false}`. |
| `GET /.well-known/openid-configuration` | Tài liệu discovery của OpenID Provider. |
| `GET /.well-known/oauth-authorization-server` | Metadata của OAuth Authorization Server. |
| `GET /oauth2/jwks` | Tập public signing key dùng để xác minh chữ ký JWT. |
| `GET /userinfo`, `POST /userinfo` | Trả về các OIDC claim tương ứng với phạm vi của access token. |
| `GET /connect/logout`, `POST /connect/logout` | Đăng xuất theo chuẩn OIDC RP-Initiated Logout. |
| `GET /actuator/health` | Kiểm tra tình trạng hoạt động của service. |
