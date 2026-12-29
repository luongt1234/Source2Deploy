# Nợ kỹ thuật: CI/CD, Observability & dọn hạ tầng phát triển

**Trạng thái** · Đã ghi nhận ngày 28/12/2026 (chưa xử lý).  
**Module liên quan** · Toàn repo, `shared/service-base`, `docker-compose.yml`, `registry-service/` (tồn dư).

---

## 1. Chưa có CI/CD tự động (`.github/workflows/`)

- **Thực trạng**:
  - Repository hiện chưa có thư mục `.github/workflows/`; việc kiểm thử (`mvn verify`), kiểm tra bảo mật dependency và đóng gói Docker image đang phải chạy thủ công trên máy lập trình viên.
- **Rủi ro**: Dễ merge nhầm code vỡ build, vỡ migration Flyway hoặc regressions ở các module khác khi nhiều nhánh phát triển song song.
- **Hướng xử lý**:
  - Thiết lập workflow GitHub Actions tối thiểu cho PR và nhánh chính:
    - Chạy `mvn -B -ntp verify` với cache Maven (`actions/cache`) và dịch vụ Docker cho Testcontainers.
    - Quét lỗ hổng dependency (OWASP Dependency-Check / Trivy FS scan) và kiểm tra định dạng/tĩnh (Checkstyle/SpotBugs).
    - Job nightly riêng cho bộ integration test nặng (`EndToEndReleaseIT`, `BuildPipelineIT`).

---

## 2. Thiếu Distributed Tracing & Metrics tập trung

- **Thực trạng**:
  - Các microservice mới chỉ bật `/actuator/health`, chưa chuẩn hóa xuất metrics Prometheus (`/actuator/prometheus`) và chưa gắn OpenTelemetry (`traceId`/`spanId`) xuyên suốt từ `gateway-service` → HTTP/Kafka → các service backend.
  - Các số liệu runtime hiện mới đọc riêng lẻ từ Docker Engine cho container ứng dụng của người dùng, chưa có giám sát sức khỏe bản thân nền tảng Source2Deploy (lag Kafka consumer, thời gian xử lý outbox, số job build đang chờ/lỗi, tỷ lệ rollback).
- **Hướng xử lý**:
  - Cấu hình `micrometer-tracing-bridge-otel` + `micrometer-registry-prometheus` tập trung trong `shared/service-base`, tự động lan truyền `traceparent` qua header HTTP và header Kafka record.
  - Cung cấp bộ metric chuẩn cho outbox/inbox lag, build queue depth, thời gian build/rollout và dashboard Grafana mẫu.

---

## 3. Hạ tầng local (`docker-compose.yml`) và tồn dư module cũ

- **Thực trạng**:
  - [docker-compose.yml](../../docker-compose.yml) mới dựng hạ tầng lõi (PostgreSQL, Kafka + Zookeeper, Redis, MinIO, 10 backend services), **chưa có Docker Compose profile** cho đầy đủ sandbox runtime (Zot/Harbor registry, Vault KV v2, HAProxy) để lập trình viên chạy thử trọn luồng rollout chỉ bằng một lệnh.
  - Kafka vẫn dùng kiến trúc cũ kèm `zookeeper` (chưa chuyển sang KRaft mode để giảm tài nguyên và đơn giản hóa vận hành).
  - Thư mục `registry-service/` đã được hợp nhất vào `build-service` và gỡ khỏi `pom.xml`, nhưng vẫn còn sót thư mục `registry-service/target/` cũ trong môi trường làm việc.
- **Hướng xử lý**:
  - Chuyển Kafka trong `docker-compose.yml` sang KRaft, bỏ container `zookeeper`.
  - Thêm Compose profile `sandbox` (gồm `zot`, `vault`, cấu hình trust/evidence volume) khớp với luồng E2E đã kiểm chứng.
  - Dọn sạch thư mục `registry-service/` cũ trong workspace.

---

## 4. Đồng bộ trạng thái các tài liệu kế hoạch cũ theo từng service

- **Thực trạng**:
  - [docs/source-service/implementation-plan.md](../source-service/implementation-plan.md) và [docs/deployment-service/implementation-plan.md](../deployment-service/implementation-plan.md) vẫn còn nhiều checkbox `- [ ]` cũ chưa được cập nhật dù phần lớn hạng mục đã hoàn thiện trong mã nguồn.
- **Hướng xử lý**:
  - Rà soát, đánh dấu hoàn thành các mục đã kiểm chứng trong 2 file kế hoạch cũ và chuyển các hạng mục thực sự chưa làm sang [docs/tech-debt/](README.md) để chỉ có một nguồn theo dõi duy nhất.

---

## 5. Tiêu chí nghiệm thu khi khắc phục

- Mọi PR tự động chạy CI `mvn verify` và chặn merge nếu có test lỗi hoặc vulnerability nghiêm trọng.
- Một request từ Gateway sinh ra đúng một `traceId` xuất hiện xuyên suốt trong log của `deployment-service`, `source-service`, `analyzer-service`, `build-service`, `infrastructure-service` và `deploy-service`.
- Chạy `docker compose --profile sandbox up -d` dựng được đủ môi trường chạy luồng release-group có registry + Vault mà không cần cấu hình tay.
