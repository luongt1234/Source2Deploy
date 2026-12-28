# Nợ kỹ thuật: Kiến trúc, đồng bộ phân quyền & hợp nhất luồng triển khai

**Trạng thái** · Đã ghi nhận ngày 28/12/2026 (chưa xử lý).  
**Module liên quan** · `project-service`, `deployment-service`, `infrastructure-service`, `deploy-service`, `source-service`.

---

## 1. Lệch đồng bộ phân quyền giữa `project-service` và `deployment-service`

- **Thực trạng**:
  - [ProjectRepositoryCatalog.java](../../project-service/src/main/java/com/source2deploy/projectservice/application/service/ProjectRepositoryCatalog.java) lưu danh sách repository và phân quyền vào `project_repositories` / `project_repository_grants` (DB của `project-service`).
  - `deployment-service` kiểm tra quyền từ bảng cục bộ `release_project_grants` (DB của `deployment-service`).
  - Hiện **chưa có luồng outbox/Kafka đồng bộ** khi người dùng cấp hoặc thu hồi quyền trên `project-service`.
- **Rủi ro**: Dữ liệu phân quyền giữa hai service lệch nhau; thu hồi quyền ở `project-service` không tự động có hiệu lực ở `deployment-service` nếu không cập nhật thủ công.
- **Hướng xử lý**:
  - Bổ sung bảng outbox trong `project-service` phát sự kiện `ProjectRepositoryGrantChangedEvent` (có `version`/timestamp đơn điệu) lên Kafka.
  - `deployment-service` tiêu thụ sự kiện qua inbox idempotent để đồng bộ `release_project_grants`, kèm job đối soát định kỳ (reconciliation).

---

## 2. Luồng đơn ứng dụng (`/api/v1/deployments`) vẫn đang giả lập hạ tầng & triển khai

- **Thực trạng**:
  - [InfrastructureApplicationService.java](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/application/service/InfrastructureApplicationService.java) đang hardcode ARN AWS giả (`arn:aws:ecs:us-east-1:123456789012:...`) và đánh dấu `READY` ngay lập tức.
  - [DeployApplicationService.java](../../deploy-service/src/main/java/com/source2deploy/deployservice/application/service/DeployApplicationService.java) hardcode URL giả (`https://app.source2deploy.io`) và đánh dấu `ACTIVE` ngay lập tức.
  - Trong khi đó, luồng `/api/v1/release-groups` đã chạy thật trên Docker sandbox (mạng riêng, HAProxy, Vault, PostgreSQL migration, healthcheck, rollback).
- **Rủi ro**: Hai luồng có hành vi hoàn toàn khác nhau, dễ gây nhầm lẫn cho người dùng khi tưởng `/api/v1/deployments` đã triển khai thật.
- **Hướng xử lý**:
  - Thống nhất hạ tầng thực thi bằng cách biến đơn ứng dụng thành trường hợp đặc biệt 1-service dùng chung engine triển khai thật (Docker sandbox / Terraform + AWS ECS Fargate / Kubernetes), chỉ giữ chế độ `simulated` khi cấu hình tường minh cho test/dev.

---

## 3. Webhook GitHub chưa nối với `release-groups` và dùng secret tĩnh toàn cục

- **Thực trạng**:
  - [GitHubWebhookService.java](../../source-service/src/main/java/com/source2deploy/sourceservice/application/service/GitHubWebhookService.java) mới chỉ xác thực bằng **một `webhookSecret` tĩnh chung** cho toàn hệ thống và chỉ gọi `FetchSourceUseCase` độc lập.
  - Chưa hỗ trợ tạo/kích hoạt tự động `release-group` (hoặc tái sử dụng manifest theo cấu hình auto-deploy của project/branch) khi có `push` hợp lệ.
- **Hướng xử lý**:
  - Lưu `webhookSecret` riêng theo từng `project_repository` (lưu tham chiếu trong Vault) và xác thực HMAC-SHA256 theo đúng repository đích.
  - Phát sự kiện `RepositoryPushDetectedEvent` có kiểm soát để `deployment-service` tự tạo bản nháp `release-group` (hoặc kích hoạt rollout nếu project bật auto-deploy).

---

## 4. Tiêu chí nghiệm thu khi khắc phục

- Cấp/thu hồi quyền trong `project-service` tự động đồng bộ sang `deployment-service` trong vài giây (xác minh bằng test tích hợp Kafka + PostgreSQL).
- Không còn ARN/URL hardcode ở đường chạy non-simulated của `infrastructure-service` và `deploy-service`.
- Webhook từ hai repository khác nhau dùng hai `webhookSecret` độc lập và không thể giả mạo chéo.
