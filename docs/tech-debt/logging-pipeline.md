# Nợ kỹ thuật: Luồng lưu trữ, truy vấn và stream log

**Trạng thái** · Đã ghi nhận ngày 28/12/2026 (chưa xử lý).  
**Module liên quan** · `monitoring-service`, `build-service`, `infrastructure-service`, `deployment-service`, `gateway-service`.

---

## 1. Thực trạng hiện tại trong codebase

1. **Lưu toàn bộ log vào một bảng PostgreSQL phẳng**:
   - [V1__init_monitoring.sql](../../monitoring-service/src/main/resources/db/migration/V1__init_monitoring.sql) chỉ có một bảng `deployment_logs(id, deployment_id, source_service, log_level, message TEXT, created_at)` với duy nhất index theo `deployment_id`.
2. **Audit event từ Kafka thiếu cấu trúc và thiếu chống trùng**:
   - [UnifiedMonitoringConsumer.java](../../monitoring-service/src/main/java/com/source2deploy/monitoringservice/infrastructure/messaging/consumer/UnifiedMonitoringConsumer.java) mới chỉ ghi chuỗi tóm tắt `"Captured event: <eventType> at <occurredAt>"` dưới `source_service="EventBus"`, tạo UUID mới mỗi lần nhận sự kiện nên Kafka redelivery sẽ sinh bản ghi trùng.
   - [ReleaseMonitoringConsumer.java](../../monitoring-service/src/main/java/com/source2deploy/monitoringservice/infrastructure/messaging/consumer/ReleaseMonitoringConsumer.java) và [MonitoringApplicationService.java](../../monitoring-service/src/main/java/com/source2deploy/monitoringservice/application/service/MonitoringApplicationService.java) nối toàn bộ thông tin `group`, `service`, `attempt`, `job`, `status`, `counts`, `blockers` thành một chuỗi `TEXT`, không lọc/truy vấn có cấu trúc được theo `releaseGroupId` hay `serviceKey`.
3. **API đọc log chưa đáp ứng tải thực tế và bảo mật**:
   - [MonitoringController.java](../../monitoring-service/src/main/java/com/source2deploy/monitoringservice/presentation/controller/MonitoringController.java) chỉ có `GET /api/v1/monitoring/logs/{deploymentId}` trả thẳng `List<DeploymentLog>` không phân trang (cursor/page), không lọc theo `level` / `sourceService` / khoảng thời gian, chưa kiểm tra quyền sở hữu `projectId` của người gọi, và chưa có real-time stream (SSE/WebSocket).
4. **Build log và runtime log đang bị phân mảnh, dễ mất dữ liệu**:
   - Output `stdout`/`stderr` chi tiết từ `docker buildx` / BuildKit trong `build-service` chưa được gom chunk, stream theo thời gian thực và lưu trữ bền vững theo `(releaseGroupId, serviceKey, buildJobId, attempt)`.
   - Log container runtime hiện đọc trực tiếp từ Docker Engine trong sandbox (`infrastructure-service`); khi container bị thu hồi hoặc rollback xong thì lịch sử log chi tiết không còn tập trung ở một nơi.
5. **Thiếu vòng đời dữ liệu, lọc secret và tracing xuyên dịch vụ**:
   - Chưa có partition bảng theo thời gian, chưa có chính sách retention/TTL hoặc đẩy log khối lượng lớn sang object storage (MinIO/S3) / log store chuyên dụng (Loki, OpenSearch hoặc ClickHouse).
   - Chưa có bộ lọc **secret redaction** thống nhất cho raw build/runtime logs (nguy cơ lộ token, mật khẩu trong URL Git, biến môi trường).
   - Chưa truyền `traceId` / `correlationId` đồng nhất vào log có cấu trúc (JSON) của tất cả 10 microservice để gom theo một request/deployment.

---

## 2. Rủi ro nếu không xử lý

- **Phình PostgreSQL và chậm truy vấn**: Khi nhiều dự án build/deploy song song, bảng `deployment_logs` tăng nhanh không kiểm soát; truy vấn `findByDeploymentId` trả toàn bộ bản ghi không phân trang dễ gây OOM hoặc timeout gateway.
- **Khó debug sự cố build/rollout**: Người dùng chỉ thấy trạng thái sự kiện hoặc mã lỗi rút gọn, không xem được dòng log thật của `docker build` hay container crash theo từng `attempt`.
- **Rủi ro rò rỉ dữ liệu & quyền truy cập**: Thiếu kiểm tra quyền theo `projectId` trên API đọc log và thiếu redaction cho raw log có thể làm lộ thông tin nhạy cảm giữa các project.

---

## 3. Hướng xử lý đề xuất

### Ngắn hạn (trong kiến trúc hiện có)
1. **Tách rõ 2 loại dữ liệu log**:
   - **Audit / lifecycle events** (ít, cần truy vấn chính xác): lưu PostgreSQL với schema có cấu trúc (`event_id UNIQUE` để chống trùng, `project_id`, `release_group_id`, `deployment_id`, `service_key`, `stage_execution_id`, `attempt`, `source_service`, `log_level`, `message`, `metadata JSONB`, `created_at`).
   - **Raw build & runtime log streams** (dung lượng lớn, append-only): ghi chunk/nén (`.log.gz`) lên MinIO/S3 theo khóa `logs/<projectId>/<releaseGroupId>/<serviceKey>/<jobId>.log.gz`, chỉ lưu con trỏ (object key, byte offset, checksum, dòng lỗi cuối) trong DB.
2. **Nâng cấp API truy vấn & bảo mật**:
   - Bổ sung kiểm tra quyền theo `projectId`/grant tương đương `deployment-service`.
   - Hỗ trợ phân trang cursor (`afterSeq`/`limit`), lọc theo `releaseGroupId`, `serviceKey`, `attempt`, `level`, `from`/`to`.
   - Thêm endpoint SSE (`GET /api/v1/monitoring/logs/{id}/stream`) để UI/CLI theo dõi log build & rollout theo thời gian thực.
3. **Secret redaction tập trung**:
   - Áp dụng bộ lọc mask token/credential (Bearer, Basic, AWS key, Git HTTPS token, giá trị biến `configRefs`) tại `build-service` và `infrastructure-service` **trước khi** ghi log hoặc gửi lên Kafka/S3.

### Dài hạn (khi mở rộng production)
1. **Chuẩn hóa structured JSON logging + OpenTelemetry (`traceId`, `spanId`, `deploymentId`, `releaseGroupId`)** trong `shared/service-base` cho toàn bộ 10 microservice.
2. **Đưa log ứng dụng & runtime sang hệ thống log chuyên dụng** (Grafana Loki hoặc OpenSearch/ClickHouse) với chính sách retention rõ ràng (ví dụ: hot 7–14 ngày, archive lạnh trên S3 30–90 ngày, tự động xóa sau TTL).
3. **Partition bảng audit theo tháng** (PostgreSQL declarative partitioning) và job dọn định kỳ.

---

## 4. Tiêu chí nghiệm thu khi khắc phục

- Gửi lặp cùng một `DomainEvent` từ Kafka không tạo bản ghi trùng trong `monitoring-service`.
- Người dùng không có quyền trên project nhận `403` khi gọi API đọc/stream log.
- Raw build log chứa token/mật khẩu giả lập được mask 100% trước khi lưu và trước khi trả qua API.
- API đọc log hỗ trợ phân trang cursor, lọc theo `releaseGroupId` + `serviceKey` + `attempt`, và có bài kiểm thử tải với hàng chục nghìn dòng log không vượt ngưỡng bộ nhớ.
