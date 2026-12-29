# Kiến trúc Auth Service

Maven parent (Java 21) quản lý tập trung Spring Boot 3.3.5, Spring Cloud 2023.0.3 và các phiên bản phụ thuộc của toàn hệ thống. API Gateway dùng Spring Cloud Gateway dạng reactive; 8 service nghiệp vụ còn lại dùng Spring MVC cùng các cơ sở dữ liệu PostgreSQL riêng được khởi tạo bằng Flyway. Apache Kafka và module `shared/event-contracts` vận chuyển các sự kiện nghiệp vụ. Gateway sử dụng reactive JWT decoder để xác thực token và kiểm tra quyền API; các backend HTTP chỉ chấp nhận request chuyển tiếp từ Gateway qua chặng nội bộ có khóa xác thực riêng theo từng service.

| Tầng | Phạm vi sở hữu của Auth Service |
| --- | --- |
| Domain | Mô hình người dùng (`User`), vai trò (`Role`) và quyền (`Permission`). |
| Application | Đăng ký, xem tài khoản, truy vấn phân quyền và khôi phục tài khoản thông qua các repository port và password-hashing port. |
| Infrastructure | JPA adapter, OAuth JDBC repository, security filter, ký RSA, rate limit trên PostgreSQL và gửi email SMTP. |
| Presentation | Kiểm tra dữ liệu đầu vào JSON, DTO phản hồi an toàn và ánh xạ lỗi tài khoản. |

Module `shared/resource-security` chứa logic xác thực JWT ở Gateway, ánh xạ authority, bảng quy tắc phân quyền API và chính sách kiểm tra chặng HTTP nội bộ. Các service nghiệp vụ trao đổi sự kiện qua Kafka; module dùng chung này không chứa mô hình tài khoản hay lớp lưu trữ của Authorization Server.

Migration `V1__identity.sql` tạo các bảng tài khoản, RBAC, theo dõi số lần thử đăng nhập và khôi phục tài khoản. Migration `V2__oauth.sql` điều chỉnh schema JDBC của Spring Authorization Server cho PostgreSQL, bổ sung index tra cứu token và lưu hash của các refresh token đã sử dụng. Trong Docker Compose, `auth-service` sử dụng database riêng. Thao tác đăng ký gán vai trò mặc định trong cùng một transaction với việc tạo tài khoản. Mọi cập nhật token đều chạy trong transaction PostgreSQL và tuần tự hóa thao tác đổi mã, xoay vòng và thu hồi token theo từng OAuth client trên mọi bản sao (replica).

Maven parent dùng Spring Boot plugin để đóng gói JAR thực thi được; trình biên dịch giữ nguyên tên tham số controller phục vụ binding request của Spring MVC. Mỗi Dockerfile build đúng module Maven được chọn cùng các phụ thuộc liên quan với build context là thư mục gốc repository.
