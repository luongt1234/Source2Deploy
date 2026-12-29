# Nợ kỹ thuật: Bảo mật bí mật, IAM theo từng service, private Git & cô lập multi-tenant

**Trạng thái** · Cập nhật ngày 29/12/2026 (chưa xử lý).  
**Module liên quan** · `deployment-service`, `source-service`, `analyzer-service`, `build-service`, `infrastructure-service`, `deploy-service`, `monitoring-service`.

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

## 4. Quản lý IAM Role & Policy riêng theo từng service (Least Privilege)

- **Thực trạng**:
  - Hiện chưa có tầng quản lý IAM / policy tập trung tách biệt theo từng service; khi chạy tích hợp cloud/storage/registry rất dễ rơi vào tình trạng dùng chung một cặp credential hoặc một IAM role quyền rộng cho toàn bộ các service.
- **Rủi ro**: Nếu một service bị xâm nhập hoặc lỗi cấu hình (ví dụ `analyzer-service` hay một container ứng dụng người dùng), kẻ tấn công có thể dùng chung quyền đó để xóa snapshot, đẩy image giả mạo, đọc secret của project khác hoặc thay đổi hạ tầng.
- **Hướng xử lý (Áp dụng cho cả hai lớp)**:
  1. **IAM Role / Policy riêng cho từng microservice nội bộ của Source2Deploy** (AWS IAM Role / IRSA, Vault AppRole + Policy, hoặc Kubernetes ServiceAccount):
     - `source-service`: chỉ ghi/xóa snapshot trong prefix snapshot của S3/MinIO và đọc Git credential trong Vault (`secret/data/git/*`).
     - `analyzer-service`: chỉ **đọc** snapshot (`s3:GetObject` read-only), không có quyền ghi/xóa S3, không truy cập Registry hay secret runtime.
     - `build-service`: chỉ đọc snapshot, đẩy image đúng prefix ECR/Registry (`ecr:PutImage`, `ecr:BatchCheckLayerAvailability`, ...) và ghi proof/SBOM; không có quyền cấp phát ECS/ALB hay đọc secret runtime của app.
     - `infrastructure-service`: cấp phát tài nguyên hạ tầng và Terraform state/lock trong phạm vi project/env được phép, giới hạn bằng **IAM Permissions Boundary** (không tự nâng đặc quyền `iam:*` vượt biên).
     - `deploy-service`: chỉ cập nhật ECS Service / Task Definition hoặc điều phối rollout theo digest đã xác minh; không có quyền đẩy image hay tạo DB/IAM tùy ý.
     - `monitoring-service`: chỉ đọc/ghi log và metric theo phạm vi quy định.
  2. **IAM Role / Policy riêng cho từng service người dùng được triển khai (`release-groups` / `deployments`)**:
     - Mỗi `serviceKey` được cấp **Task Execution Role** riêng (chỉ pull đúng repo image của service đó và đọc đúng danh sách `configRefs` đã duyệt) và **Task Role** riêng (chỉ cấp quyền gọi dịch vụ cloud khi người dùng khai báo tường minh), luôn kèm **Permissions Boundary** để cách ly tuyệt đối giữa các project/service.
     - Quản lý policy dưới dạng mã (Terraform/IaC) kết hợp nguyên tắc cấp credential ngắn hạn (STS / OIDC federation / Vault dynamic token) thay vì static key dài hạn.

---

## 5. Tiêu chí nghiệm thu khi khắc phục

- Không còn cột giá trị bí mật plaintext nào được ghi mới vào `deployment_env_vars`.
- Clone thành công private Git repository qua credential từ Vault và xác nhận không có token xuất hiện trong bảng DB, Kafka event hay log.
- Build untrusted Dockerfile độc hại (thử đọc host filesystem hoặc gọi mạng ngoài) bị chặn ở mức runtime isolation.
- Mỗi service nội bộ của Source2Deploy và mỗi service người dùng triển khai có IAM Role/Policy riêng; kiểm thử xác nhận `analyzer-service` không thể ghi/xóa S3 hay đọc secret runtime, và service A không đọc được secret hoặc tài nguyên của service/project B.
