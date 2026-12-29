# Luồng Authorization Code với PKCE và OIDC

Hãy sử dụng một thư viện OIDC client chuẩn. Với mỗi lần đăng nhập, sinh độc lập các giá trị ngẫu nhiên `state`, `nonce` và chuỗi `PKCE verifier` dài 43–128 ký tự; truyền bản băm SHA-256 mã hóa base64url của `verifier` làm `code_challenge` với `code_challenge_method=S256`. Khi nhận callback (cả thành công lẫn lỗi), so sánh `iss` trả về với issuer đã cấu hình và xác minh `state` của phiên trước khi đổi `code`. Kiểm tra đầy đủ chữ ký, thời hạn, `iss`, `aud` của client và `nonce` trên ID token. Khi gọi `/userinfo`, đối chiếu `sub` trả về khớp với `sub` trong ID token. Tham khảo [RFC 9207](https://www.rfc-editor.org/rfc/rfc9207.html#section-2.4) và [OpenID Connect Core](https://openid.net/specs/openid-connect-core-1_0.html#CodeFlowAuth).

```mermaid
sequenceDiagram
    participant U as Người dùng
    participant C as OIDC Client
    participant A as Auth Service
    C->>A: Chuyển hướng trình duyệt tới /oauth2/authorize kèm state, nonce và S256 challenge
    A->>U: Hiển thị form đăng nhập và màn hình consent (nếu cần)
    U->>A: Thông tin đăng nhập và xác nhận ủy quyền
    A-->>C: Gọi đúng callback đã đăng ký kèm code, state và iss
    C->>A: POST /oauth2/token kèm code, redirect_uri và verifier
    A-->>C: Access JWT và OIDC ID token
    C->>A: GET /userinfo kèm access JWT
    A-->>C: Các identity claim chuẩn được cấp phép
```

Yêu cầu scope `openid` để bật OIDC. Bổ sung `profile` để nhận `preferred_username`, `email` để nhận các claim email và đúng các API scope mà client cần. Các public client (trình duyệt, ứng dụng di động) dùng `client_id` và PKCE. Các confidential web backend xác thực bổ sung bằng `client_secret_post` (form body) hoặc `client_secret_basic` (HTTP Basic) trên TLS và có thể nhận refresh token xoay vòng (mỗi request chỉ dùng một phương thức). Spring Authorization Server đảm nhiệm việc cấp `code`, đổi token, OIDC discovery, consent và introspection.

| Yêu cầu | OAuth Authorization với PKCE | OIDC Authentication với PKCE |
| --- | --- | --- |
| `redirect_uri` khi authorize | Tùy chọn nếu chỉ đăng ký đúng 1 callback; bắt buộc nếu có nhiều callback. | Bắt buộc. |
| `redirect_uri` khi đổi token | Có thể bỏ qua; nếu truyền thì phải khớp callback của grant đó. | Bắt buộc và phải khớp chính xác request ban đầu. |
| Đăng nhập im lặng (silent login) | Tính năng của OIDC | `prompt=none` chỉ trả về `code` khi phiên hiện tại và consent đã thỏa mãn; ngược lại callback trả lỗi `login_required` hoặc `consent_required`. |

Hệ thống hỗ trợ callback dạng query và bearer access token. Các tham số ép xác thực lại, chọn tài khoản, ép hiện consent, `max_age` và `id_token_hint` ở bước authorize sẽ trả lỗi. ID token không bao gồm claim tùy chọn `auth_time`; client cần bằng chứng đăng nhập gần đây sẽ cần hỗ trợ bổ sung ở provider. Chuẩn tương thích OAuth mục tiêu là [draft-ietf-oauth-v2-1-17](https://datatracker.ietf.org/doc/html/draft-ietf-oauth-v2-1-17#section-10.2).

## Khai báo OAuth Client

Cấu hình `auth.clients` trong file Spring YAML bên ngoài hoặc dùng biến môi trường dạng `AUTH_CLIENTS_0_ID`, sau đó khởi động lại Auth Service để cấp phát hoặc cập nhật bản ghi client. Khi thay đổi cấu hình một client, hệ thống sẽ xóa các grant và consent đã lưu của client đó. Định dạng khai báo như sau:

```yaml
auth:
  clients:
    - id: web
      redirect-uris: [https://app.example.com/oidc/callback]
      post-logout-redirect-uris: [https://app.example.com/]
      scopes: [openid, profile, email, 'identity:read', 'project:read']
      consent: true
    - id: web-backend
      secret-hash: ${WEB_BACKEND_CLIENT_SECRET_HASH}
      redirect-uris: [https://bff.example.com/oidc/callback]
      scopes: [openid, 'identity:read', 'deployment:read']
      consent: true
```

Hãy sinh secret có entropy cao cho confidential client. Truyền chuỗi băm BCrypt có tiền tố `{bcrypt}` (cost 12–16) cho Auth Service từ secret store, và cấp giá trị secret gốc cho confidential backend qua secret store riêng của nó. Với ứng dụng di động, dùng HTTPS redirect gắn với app (app-claimed HTTPS redirect); môi trường phát triển hỗ trợ thêm HTTP `localhost` và loopback khớp chính xác.

Khi ngừng sử dụng một client, gỡ client đó khỏi cấu hình cấp phát trước khi xóa bản ghi theo `client_id` trong bảng `oauth2_registered_client`. Khóa ngoại sẽ tự động xóa các OAuth grant và consent liên quan; các access JWT đã phát hành trước đó vẫn còn hiệu lực cho đến hết thời hạn. Cần đồng bộ cấu hình client giống nhau giữa tất cả các replica của Auth Service.
