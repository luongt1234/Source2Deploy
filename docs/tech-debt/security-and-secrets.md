# Nợ kỹ thuật: Bảo mật bí mật, private Git credentials & cô lập multi-tenant

**Trạng thái** · Đã ghi nhận ngày 28/12/2026 (chưa xử lý).  
**Module liên quan** · `deployment-service`, `source-service`, `build-service`, `infrastructure-service`.

---

## 1. Lưu biến môi trường nhạy cảm dạng plaintext ở luồng cũ

- **Thực trạng**:
  - [JpaEnvironmentVariablesAdapter.java](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/JpaEnvironmentVariablesAdapter.java) ở luồng `/api/v1/deployments` vẫn lưu giá trị gốc (`value`) trực tiếp vào bảng `deployment_env_vars` trong PostgreSQL dù đã đổi sang `s2d-secret://...` trên event.
  - Trong khi đó, luồng `release-groups` đã tích hợp Vault KV v2 theo project/environment/service/version.
- **Rủi ro**: Nếu DB bị lộ bản sao lưu hoặc quyền đọc SQL, toàn bộ biến bí mật của các deployment luồng cũ sẽ bị lộ ở dạng văn bản rõ.
- **Hướng xử lý**:
  - Chuyển toàn bộ việc lưu giá trị bí mật sang Vault KV v2 (hoặc mã hóa envelope KMS nếu chưa có Vault), viết migration dọn giá trị thô khỏi `deployment_env_vars` và chỉ giữ tham chiếu `secretRef` + metadata.

---

## 2. Chưa có quản lý credential cho Private Git Repository

- **Thực trạng**:
  - `source-service` hiện hỗ trợ clone public repository và local fixture; chưa có cơ chế lưu trữ, cấp phát và xoay vòng credential riêng cho từng private repository (GitHub App installation token, PAT, hoặc SSH deploy key).
- **Rủi ro**: Không triển khai được kho mã nguồn nội bộ/riêng tư của doanh nghiệp một cách an toàn; dễ dẫn tới việc nhúng token vào URL Git (nguy cơ lộ qua log/DB).
- **Hướng xử lý**:
  - Tích hợp GitHub App (sinh installation token ngắn hạn theo repo) hoặc lưu PAT/SSH key trong Vault gắn theo `(projectId, repositoryUrl)`, chỉ truyền vào bước `git fetch` qua `GIT_ASKPASS` / `GIT_SSH_COMMAND` tạm thời và đảm bảo không bao giờ ghi URL chứa credential vào DB hay log.

---

## 3. Cô lập build multi-tenant và TLS cho ingress

- **Thực trạng**:
  - Chế độ build `isolated` dùng BuildKit rootless nhưng hiện chạy với `seccomp=unconfined` và `apparmor=unconfined` — chưa đủ an toàn để nhận mã nguồn không tin cậy từ nhiều khách hàng (multi-tenant).
  - Ingress HAProxy của sandbox hiện chỉ phục vụ HTTP trên loopback, chưa có chấm dứt TLS/HTTPS công khai hay tự động cấp chứng chỉ (ACME/Let's Encrypt).
  - Sandbox database migration hiện giới hạn tạo bảng và thêm cột cho phép `NULL`; chưa hỗ trợ backup snapshot trước migration hoặc cơ chế xử lý khi một nhóm có nhiều DB mà DB thứ hai lỗi.
- **Hướng xử lý**:
  - Di chuyển build không tin cậy sang microVM / sandbox mạnh hơn (gVisor, Kata Containers hoặc Firecracker) với seccomp profile chặt và egress network policy.
  - Bổ sung quản lý chứng chỉ TLS tự động (ACME / cert-manager) cho các service `PUBLIC` và cơ chế snapshot/backup dữ liệu trước khi chạy migration có rủi ro.

---

## 4. Tiêu chí nghiệm thu khi khắc phục

- Không còn cột giá trị bí mật plaintext nào được ghi mới vào `deployment_env_vars`.
- Clone thành công private Git repository qua credential từ Vault và xác nhận không có token xuất hiện trong bảng DB, Kafka event hay log.
- Build untrusted Dockerfile độc hại (thử đọc host filesystem hoặc gọi mạng ngoài) bị chặn ở mức runtime isolation.
