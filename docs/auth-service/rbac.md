# Vai trò (Roles), Quyền hạn (Permissions) và Scopes

Mỗi tài khoản có thể có nhiều vai trò (`role`) và mỗi vai trò sở hữu nhiều quyền (`permission`). Khi đăng ký mới, người dùng được gán mặc định vai trò `USER`. Vai trò `ADMIN` chỉ được cấp thông qua thao tác quản trị tin cậy trên cơ sở dữ liệu và có toàn bộ quyền khởi tạo. Danh sách vai trò và quyền ban đầu nằm trong migration `V1__identity.sql`.

| Thao tác | Scope và Permission yêu cầu |
| --- | --- |
| Xem thông tin tài khoản và quyền của chính mình | `identity:read` |
| Liệt kê hoặc xem chi tiết dự án / repository | `project:read` |
| Tạo dự án / quản lý danh mục repository & grant | `project:create` |
| Xem các job phân tích mã nguồn | `source:read` |
| Kích hoạt lấy mã nguồn / phân tích | `source:clone` |
| Xem dữ liệu deployment, release-group, build, hạ tầng, registry, rollout hoặc giám sát | `deployment:read` |
| Tạo hoặc hủy deployment / release-group | `deployment:create` hoặc `deployment:cancel` |

API Gateway yêu cầu đồng thời: một vai trò hợp lệ, permission tương ứng được ký trong token và OAuth scope tương ứng. Scope đến từ cấu hình client đã đăng ký và sự chấp thuận của người dùng; permission đến từ vai trò của người dùng trong cơ sở dữ liệu tại thời điểm phát hành token. Endpoint lấy người dùng hiện tại tra cứu tài khoản bằng `sub` đã xác thực do Gateway chuyển tiếp và trả về trạng thái mới nhất.

Các quyền trên là quyền thao tác ở cấp toàn nền tảng. Riêng các quy tắc kiểm soát truy cập theo từng đối tượng (ví dụ theo project, environment và repository trong `release_project_grants` / `project_repository_grants`) được thực thi tại từng microservice nghiệp vụ tương ứng.

Để gán vai trò hợp lệ, chèn bản ghi vào bảng `auth_user_role` bằng UUID của người dùng và `auth_role.id` tương ứng; khi thu hồi vai trò cần lưu ý thời hạn còn lại của các access token đã phát hành.
