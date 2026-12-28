# Nợ kỹ thuật: Build, Registry & bảo vệ tải trên API Gateway

**Trạng thái** · Đã ghi nhận ngày 28/12/2026 (chưa xử lý).  
**Module liên quan** · `gateway-service`, `build-service`, `deployment-service`.

---

## 1. Route WebSocket treo & thiếu bảo vệ tải trên API Gateway

- **Thực trạng**:
  - [gateway-service/application.yml](../../gateway-service/src/main/resources/application.yml) đã khai báo route `/ws/builds/**` (trỏ tới `build-service`) và `/ws/monitoring/**` (trỏ tới `monitoring-service`), nhưng cả hai backend service hiện **chưa triển khai WebSocket/SSE endpoint tương ứng**.
  - `gateway-service` chưa cấu hình **rate limiting** theo user/IP/API key (dù `redis` đã có sẵn trong `docker-compose.yml`), chưa có **circuit breaker** (Resilience4j) và timeout chuẩn hóa cho từng nhóm route.
- **Hướng xử lý**:
  - Đồng bộ hóa thiết kế streaming (chọn SSE hoặc WebSocket) giữa Gateway với `build-service` / `monitoring-service` (gắn liền với [logging-pipeline.md](logging-pipeline.md)), hoặc gỡ route chưa tồn tại cho tới khi backend sẵn sàng.
  - Bổ sung `RequestRateLimiter` dùng Redis trên Gateway (đặc biệt bảo vệ các endpoint tốn tài nguyên như tạo deployment/release-group, phân tích, đăng nhập) và cấu hình timeout + circuit breaker rõ ràng.

---

## 2. Thiếu template tự sinh Dockerfile cho `.NET` & `Go`, và giới hạn incremental build

- **Thực trạng**:
  - Bước 10.2 đã hoàn thiện nhận diện dự án `.NET` và `Go` trong `analyzer-service`, nhưng [DockerRecipe.java](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/DockerRecipe.java) chưa có template tự sinh Dockerfile cho `.NET` và `Go` khi repo không cung cấp Dockerfile sẵn.
  - Bước 10.1 (incremental build — tái sử dụng digest không đổi) mới áp dụng cho nhóm **monorepo chỉ build**; nhóm **polyrepo** (Bước 10.3) hoặc nhóm bật `rollout=true` hiện vẫn build lại toàn bộ tập service đã chọn.
- **Hướng xử lý**:
  - Bổ sung multi-stage Dockerfile template cho `.NET` (`sdk` → `aspnet`) và `Go` (`golang` → `distroless`/`alpine`) kèm kiểm thử build + khởi chạy container thật.
  - Mở rộng `BuildInputs` fingerprint và cơ chế đối chiếu chứng cứ (`reuseFromGroupId`) cho nhóm polyrepo (so theo từng `sourceKey` + `sourceSnapshotId`) và hỗ trợ tái sử dụng digest đã ký hợp lệ khi bật rollout.

---

## 3. Mở rộng `BUILD_MODE=ecr`, kiểm thử Harbor thật & dọn rác Registry (GC)

- **Thực trạng**:
  - [RunnerConfiguration.java](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/RunnerConfiguration.java) mới bật `BUILD_MODE=ecr` cho luồng đơn ứng dụng, chưa mở rộng sang `BuildWorker` của `release-groups`.
  - Adapter Harbor (Bước 10.4) mới được kiểm thử trên HTTP server mô phỏng giao thức Harbor v2.0 + Bearer token, chưa có integration test chạy với Harbor instance thật.
  - Hệ thống đã ghi nhãn giữ digest trong 7 ngày sau khi thu hồi (`sandbox_image_holds`), nhưng **chưa có worker/job garbage collection** tự động xóa các tag/digest hết hạn trên Zot/Harbor/ECR.
- **Hướng xử lý**:
  - Nối `BUILD_MODE=ecr` (cấp STS/ECR token theo project, kiểm tra repository policy) vào `BuildWorker` của release groups.
  - Thêm bài integration test tùy chọn chạy trên Harbor thật và xây dựng job GC định kỳ chỉ xóa các digest không còn hold và quá hạn lưu giữ.

---

## 4. Tiêu chí nghiệm thu khi khắc phục

- Gateway áp dụng rate limit bằng Redis (vượt ngưỡng trả `429 Too Many Requests` kèm header chuẩn) và không còn route trỏ tới endpoint không tồn tại.
- Build thật thành công dự án `.NET` và `Go` không có Dockerfile sẵn từ `DockerRecipe`.
- Incremental build chạy được cho nhóm polyrepo (chỉ build lại service thuộc repo thay đổi) và job GC dọn đúng digest hết hạn mà không xóa nhầm digest đang giữ cho rollback.
