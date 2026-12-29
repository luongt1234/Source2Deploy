# Xác thực JWT Bearer

Client gửi access JWT trong header `Authorization: Bearer <access_token>` tới API Gateway. Gateway xác minh chữ ký RS256 dựa trên JWKS của Auth Service, kiểm tra `iss` (issuer), `aud` (API audience), thời hạn `exp`, giá trị `nbf` (nếu có) và dấu hiệu định danh access token. Trước khi chuyển tiếp request, Gateway tiếp tục đối chiếu scope, permission và role yêu cầu của route.

```mermaid
sequenceDiagram
    participant C as Client
    participant A as Auth Service
    participant G as Gateway
    participant B as Backend
    C->>A: Đăng nhập OIDC và đổi Authorization Code
    A-->>C: Access JWT
    C->>G: GET /api/v1/projects kèm Bearer access JWT
    opt Không có public key trong cache
        G->>A: Tải public signing keys (/oauth2/jwks)
    end
    G->>G: Xác thực JWT và kiểm tra quyền của route
    G->>B: Chuyển tiếp request kèm Gateway credential của service đích
    B->>B: Xác minh Gateway credential
    B-->>G: Phản hồi từ Project Service
    G-->>C: Phản hồi về Client
```

Các service nghiệp vụ mở HTTP trong mạng nội bộ Compose. Gateway gỡ bỏ bearer token gốc, cookie trình duyệt và mọi header danh tính/credential nội bộ do client tự gửi lên; đồng thời loại bỏ header `Set-Cookie` từ upstream trước khi trả phản hồi API. Riêng với hai route thông tin người dùng hiện tại (`/api/v1/users/me*`), Gateway chuyển tiếp `sub` đã xác thực tới Auth Service. Endpoint `/userinfo` chuẩn OIDC nhận trực tiếp access token tại issuer theo đúng giao thức.

Cấu hình `AUTH_ISSUER`, `AUTH_AUDIENCE` và `AUTH_JWKS_URI` trên Gateway. Ngoài profile `dev`, URL của issuer và JWKS bắt buộc dùng HTTPS. Auth Service và Gateway phải dùng cùng giá trị issuer và audience. Gateway trả `401` khi thiếu hoặc sai JWT, và trả `403` khi không đủ scope, role hoặc permission.

Thao tác thu hồi (revocation) và kiểm tra (introspection) cập nhật trạng thái token tập trung ngay lập tức. Lưu ý rằng các access JWT đã phát hành trước đó vẫn có thể vượt qua bước xác thực cục bộ tại Gateway cho tới khi hết hạn (tính cả độ lệch đồng hồ cho phép).
