# Nợ kỹ thuật: Hạ tầng Cloud thật (Terraform / ECS / Kubernetes) & Multi-Node

**Trạng thái** · Đã ghi nhận ngày 29/12/2026 (chưa xử lý).  
**Module liên quan** · `infrastructure-service`, `deploy-service`, `deployment-service`.

---

## 1. Triển khai Cloud Production thật thay vì chỉ dừng ở Docker Sandbox

- **Thực trạng**:
  - Nhánh `release-groups` hiện vận hành thật trên **Docker Sandbox một Engine cục bộ** (mạng bridge, DNS nội bộ, HAProxy trên loopback, Vault KV v2, PostgreSQL).
  - Phần mục tiêu production ban đầu (**Terraform + AWS ECS Fargate + ALB + Auto Scaling + S3 state** hoặc **Kubernetes / Helm**) chưa được triển khai trong `infrastructure-service` và `deploy-service`; luồng đơn `/api/v1/deployments` vẫn đang hardcode ARN và URL giả lập.
- **Rủi ro**: Hệ thống chưa thể triển khai ứng dụng người dùng lên hạ tầng đám mây có khả năng chịu lỗi, tự động mở rộng (auto-scaling) và phục vụ lưu lượng internet thật.
- **Hướng xử lý**:
  - Tách rõ giao diện `RuntimeProvisioner` / `RolloutDriver` với nhiều backend thực thi có thể chọn theo môi trường:
    - `docker-sandbox` (hiện có — dùng cho dev/staging/E2E test).
    - `kubernetes` (tạo Namespace, NetworkPolicy, Deployment, Service, Ingress + TLS, Secret từ Vault/External Secrets, rollout status & rollback native).
    - `aws-ecs-terraform` (chạy Terraform module cô lập theo workspace/state trên S3 + DynamoDB lock, cập nhật ECS Task Definition/Service & ALB target group).

---

## 2. Multi-Node Cluster thật & Self-Deploy toàn bộ 10 service

- **Thực trạng**:
  - Bài kiểm thử hai node trong [Bước 8.4](../microservices-support/08.4-sandbox-runtime.md) và [Bước 9.2](../microservices-support/09.2-rollout-upgrades.md) hiện mới dừng ở **mô phỏng hai node** trên một Docker Engine thật.
  - Kiểm thử E2E (`EndToEndReleaseIT`) mới rollout đồng thời 2 ứng dụng mẫu nhẹ (`api`, `worker`), chưa thử triển khai đồng thời toàn bộ **10 service của chính Source2Deploy** kèm PostgreSQL, Kafka, MinIO, Vault và kiểm tra tải dài hạn.
- **Hướng xử lý**:
  - Bổ sung kiểm thử trên cụm multi-node thật (ví dụ k3s/kind hoặc 2 Docker host có overlay network), kiểm chứng mất node thật và phục hồi lưu lượng.
  - Thiết lập bài kiểm thử nghiệm thu định kỳ tự triển khai bộ service đầy đủ của Source2Deploy.

---

## 3. Giới hạn của Database Migration trong Sandbox

- **Thực trạng**:
  - `PostgresSandboxMigration` hiện chỉ cho phép các câu lệnh DDL an toàn cơ bản (tạo bảng và thêm cột cho phép `NULL`), chưa hỗ trợ backup snapshot tự động trước migration, chưa hỗ trợ chiến lược expand-and-contract cho thay đổi cột phức tạp, và khi một nhóm có nhiều database mà database thứ hai lỗi thì migration đã commit ở database thứ nhất không được hoàn tác.
- **Hướng xử lý**:
  - Bổ sung cơ chế chụp backup/snapshot trước khi áp dụng migration cho môi trường quan trọng, hỗ trợ Dry-run / kiểm tra tương thích ngược (backward compatibility check) trước khi chuyển lưu lượng, và ghi nhận rõ trạng thái từng DB để điều hành xử lý nhất quán khi sự cố.

---

## 4. Tiêu chí nghiệm thu khi khắc phục

- Có ít nhất một driver production thật (`kubernetes` hoặc `aws-ecs-terraform`) triển khai, nâng cấp và rollback thành công một nhóm nhiều service (có cả `PUBLIC` và `INTERNAL`) với kiểm thử tích hợp tự động.
- Mất một node trong cụm multi-node thật không làm gián đoạn dịch vụ `PUBLIC` và được phát hiện trong runtime monitoring.
- Migration lỗi không làm hỏng dữ liệu đang chạy và có quy trình khôi phục đã kiểm thử.
