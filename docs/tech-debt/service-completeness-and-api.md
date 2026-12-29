# Nợ kỹ thuật: Hoàn thiện các service sơ khai, dọn snapshot & chuẩn hóa API

**Trạng thái** · Đã ghi nhận ngày 29/12/2026 (chưa xử lý).  
**Module liên quan** · `project-service`, `source-service`, `infrastructure-service`, `deploy-service`, `monitoring-service`.

---

## 1. Hoàn thiện nghiệp vụ cho `project-service`

- **Thực trạng**:
  - [ProjectController.java](../../project-service/src/main/java/com/source2deploy/projectservice/presentation/controller/ProjectController.java) và [ProjectApplicationService.java](../../project-service/src/main/java/com/source2deploy/projectservice/application/service/ProjectApplicationService.java) mới chỉ có khung tạo/xem dự án cơ bản (`POST /api/v1/projects`, `GET /api/v1/projects`, `GET /api/v1/projects/{id}`) cùng danh mục repository & grant vừa thêm ở Bước 10.3.
  - `GET /api/v1/projects` đang gọi `projectRepository.findAll()` và **trả toàn bộ dự án trong DB mà không lọc theo chủ sở hữu** (`@CurrentUser` / `X-S2D-User-Subject`), chưa có phân trang (`PageQuery` / `PageResponse`).
  - Chưa có các thao tác cập nhật, lưu trữ (archive) hoặc xóa mềm dự án.
  - `githubConnectionId` mới là một chuỗi lưu trong DB, chưa có luồng liên kết GitHub OAuth / GitHub App installation thật để liệt kê repository và kiểm tra quyền truy cập của người dùng.
  - Khi trùng tên dự án, [ProjectApplicationService.java](../../project-service/src/main/java/com/source2deploy/projectservice/application/service/ProjectApplicationService.java) đang ném `IllegalArgumentException` (dễ trả mã lỗi chung `400` không đa ngôn ngữ) thay vì `ConflictException` (`409`) kèm `MessageCode`.
- **Hướng xử lý**:
  - Thêm cột `owner_subject` (hoặc bảng thành viên project), kiểm tra quyền sở hữu ở mọi thao tác đọc/ghi/cập nhật/xóa và bật phân trang chuẩn `PageResponse<ProjectResponse>`.
  - Chuẩn hóa toàn bộ ngoại lệ sang `ConflictException` / `ResourceNotFoundException` với `ProjectMessageCode` hỗ trợ `vi`/`en`.
  - Bổ sung tích hợp GitHub App / OAuth connection quản lý theo từng tài khoản (gắn với quản lý private Git credentials trong [security-and-secrets.md](security-and-secrets.md)).

---

## 2. Thiếu Cleanup Scheduler dọn snapshot quá hạn trong `source-service`

- **Thực trạng**:
  - `source-service` đã tính và lưu thời hạn `expires_at` (mặc định 24 giờ theo `SOURCE_ARTIFACT_TTL_HOURS`) cho mỗi snapshot `.tar.gz` trên MinIO/S3, nhưng hiện **chưa có `@Scheduled` Cleanup Job** để quét các snapshot đã quá hạn (`status = READY` và `expires_at < now()`), xóa file/object trên MinIO/S3 và chuyển trạng thái sang `EXPIRED`.
- **Rủi ro**: Storage MinIO/S3 tăng dung lượng liên tục theo mỗi lần fetch hoặc webhook mà không tự thu hồi được không gian lưu trữ.
- **Hướng xử lý**:
  - Bổ sung job định kỳ (có khóa phân tán / `FOR UPDATE SKIP LOCKED` để chạy an toàn khi nhiều replica) quét theo lô các snapshot quá hạn, kiểm tra không còn release group nào đang giữ lease, xóa object trên MinIO/S3 và cập nhật trạng thái `EXPIRED`.

---

## 3. Chuẩn hóa REST API, ngoại lệ & phân quyền ở các controller cũ

- **Thực trạng**:
  - [InfrastructureController.java](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/presentation/controller/InfrastructureController.java) trả thẳng domain model `ResponseEntity<InfrastructureDeployment>`.
  - [ReleaseController.java](../../deploy-service/src/main/java/com/source2deploy/deployservice/presentation/controller/ReleaseController.java) trả thẳng `ResponseEntity<ApplicationRelease>`.
  - [MonitoringController.java](../../monitoring-service/src/main/java/com/source2deploy/monitoringservice/presentation/controller/MonitoringController.java) trả thẳng `ResponseEntity<List<DeploymentLog>>`.
  - Cả `InfrastructureApplicationService` và `DeployApplicationService` đều ném `IllegalArgumentException` khi không tìm thấy bản ghi thay vì `ResourceNotFoundException` (`404`), chưa bọc `ApiResponse<T>` + `MessageCode` theo chuẩn [i18n-and-response-standard.md](../i18n-and-response-standard.md), và chưa kiểm tra quyền truy cập theo `projectId`/`owner` của người gọi.
- **Hướng xử lý**:
  - Chuyển toàn bộ các endpoint trên sang trả DTO chuyên biệt bọc trong `ApiResponse<T>` kèm `MessageCode` (`vi`/`en`), dùng `ResourceNotFoundException` (`404`) và áp dụng kiểm tra quyền sở hữu nhất quán với `deployment-service`.

---

## 4. Tiêu chí nghiệm thu khi khắc phục

- Người dùng A không thể xem danh sách hoặc chi tiết project, infrastructure, release hay log thuộc dự án của người dùng B (`403` / lọc theo quyền).
- Tạo project trùng tên trả `409` với thông điệp đúng ngôn ngữ `Accept-Language: vi|en`.
- Snapshot hết hạn trong `source-service` được Cleanup Scheduler xóa khỏi MinIO/S3 và chuyển sang `EXPIRED` trong test tích hợp.
- Mọi endpoint của `infrastructure-service`, `deploy-service` và `monitoring-service` đều trả đúng định dạng `ApiResponse<T>` và không để lộ trực tiếp domain entity.
