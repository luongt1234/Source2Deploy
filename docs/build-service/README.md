# Build service

[Build nhiều service từ một snapshot](../microservices-support/05-group-builds.md) có cấu hình worker, giới hạn job và cách kiểm chứng digest riêng. Các ví dụ triển khai đơn dưới đây vẫn dùng topic cũ.

Service nhận lệnh Kafka, tải đúng snapshot mà analyzer đã đọc, tạo image OCI và phát kết quả cho deployment. Mặc định ứng dụng dùng mô phỏng. Có thể kiểm thử đường build thật với Docker và registry cục bộ mà không cần tài khoản AWS.

## Kết quả kiểm thử ngày 22/12/2026

Maven xác minh thành công 14 mục trong reactor sau 4 phút 23 giây. 29 báo cáo Surefire của lượt chạy này ghi nhận 99 test đạt, 0 lỗi và 0 bỏ qua. Trong đó build-service có 21 test thông thường và 8 bài tích hợp. Báo cáo cũ của registry-service đã gộp không được tính.

| Fixture liên service | Kết quả | Số lệnh chuẩn bị hạ tầng |
| --- | --- | --- |
| `main` có Dockerfile | `COMPLETED`, digest trùng bản phát hành | 1 |
| `node` tự tạo Dockerfile | `COMPLETED`, digest trùng bản phát hành | 1 |
| `bad` lỗi trong Dockerfile | `FAILED / DOCKER_BUILD_FAILED` | 0 |
| `cancel` khi worker đang chạy | `CANCELLED` | 0 |
| `no-app` chỉ có README | `FAILED / UNSUPPORTED_STACK`, không tạo build job | 0 |

Đã build image của chính service và kiểm tra Buildx bên trong. ECR dùng mock cho token và máy chủ HTTP thử nghiệm cho phần xác thực, đối chiếu digest. Chưa xác nhận quyền IAM, push ECR hoặc rollout ECS thật. Trong môi trường kiểm thử, Docker không kéo được `minio/minio:latest` của Compose. Testcontainers dùng `bitnamilegacy/minio` với dữ liệu tạm độc lập.

## Chạy lại kiểm thử

Từ gốc repo, dùng JDK 21, Maven 3.9 và Docker có Buildx. Lệnh thứ nhất đóng gói các service cần cho bài kiểm thử liên service. Chạy lại lệnh này sau khi sửa module khác để tránh dùng JAR cũ.

```powershell
mvn -B -ntp verify
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true"
```

[BuildPipelineIT](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPipelineIT.java) dùng Testcontainers để tạo PostgreSQL, Kafka, MinIO và registry tạm. Cần truy cập các image thử nghiệm và Maven Central khi cache trống. Mặc định bài test chạy Dockerfile mẫu. [Các lượt riêng](../microservices-support/07.1-build-hardening.md) kiểm tra restart lúc push, builder offline và source từ commit đã ghim. Cổng và tên container được cấp riêng. Các tiến trình Spring của bài liên service ghi log vào `build-service/target/workflow-logs`.

| Phạm vi | Dữ liệu và tiêu chí |
| --- | --- |
| Build thật | Dockerfile ở `api/docker/Dockerfile`, Java 21, Node 22 và Python 3.12. Mỗi lệnh được gửi hai lần. Tải lại manifest và blob từ registry, kiểm tra digest, nạp vào Docker và gọi HTTP đến ứng dụng trên cổng 8080 |
| Dừng sớm | Checksum sai, Dockerfile lỗi, lệnh hủy đến trước yêu cầu build. Kiểm tra mã lỗi hoặc trạng thái cuối trong PostgreSQL |
| Luồng liên service | Gọi API tạo deployment hai lần với cùng khóa. Kiểm tra source, analyzer, build, infrastructure, deploy và monitoring. Hai luồng thành công dùng Dockerfile có sẵn và Node tự tạo cấu hình. Ba luồng còn lại gồm lỗi build, hủy khi đang chạy và stack không hỗ trợ |
| [Build theo nhóm](../microservices-support/07-pipeline-validation.md) | Duyệt hai hoặc ba service từ cùng một snapshot mỗi nhóm. Chạy hai worker, xác minh image theo digest, gọi HTTP từng container và kiểm tra log. Chế độ chỉ build phát 0 lệnh hạ tầng |
| Số lệnh hạ tầng khi triển khai đơn | Mỗi lần thành công phát đúng một `InfrastructureRequestedEvent` và ghi URL gắn digest vào bản phát hành. Các nhánh lỗi và hủy phát 0 lệnh |

Bài liên service gọi thẳng HTTP của deployment trên loopback với khóa gateway tạm. [PipelineSource](../../source-service/src/test/java/com/source2deploy/fixtures/PipelineSource.java) thay riêng `GitFetchPort` để chủ động tạo từng tình huống. Source vẫn tự nén, tính checksum, upload và phát sự kiện. Không gọi GitHub, không đăng nhập OAuth, không tạo tài nguyên AWS. Infrastructure và deploy hiện trả kết quả mô phỏng. Bài chạy HTTP độc lập ở trên xác minh ứng dụng trong Docker, không dựa vào URL mô phỏng.

## Cấu hình

| `BUILD_MODE` | Cách hoạt động |
| --- | --- |
| `simulated` | Mặc định. Ghi digest `simulated:<jobId>`, không tải snapshot hay push. Để trống `BUILD_REGISTRY` khi deploy mô phỏng |
| `isolated` | [BuildKit rootless theo job](../microservices-support/07.1-build-hardening.md) dùng image `moby/buildkit:rootless` đã có trên máy. Chặn mạng trong builder, giới hạn CPU, RAM, PID và dung lượng tạm. Dùng cho Dockerfile offline, worker push tới `BUILD_REGISTRY` |
| `local` | Buildx tạo OCI cho `linux/amd64`. Đặt `BUILD_REGISTRY` bằng origin của registry thử nghiệm, ví dụ `http://localhost:5000` khi chạy JVM trên máy. Registry này dùng không xác thực, chỉ dành cho môi trường thử riêng |
| `ecr` | Đặt `BUILD_REGISTRY` bằng `https://<account>.dkr.ecr.<region>.amazonaws.com` không có dấu gạch chéo cuối, khai báo `BUILD_ECR_REGION` và `BUILD_BUILDER`. SDK lấy token bằng chuỗi thông tin xác thực mặc định của AWS. Phải chuẩn bị repository trước |

**Chuẩn bị build thật**

1. Đồng bộ `STORAGE_S3_BUCKET`, `STORAGE_S3_REGION` và endpoint giữa source, analyzer và build. Với MinIO dùng `STORAGE_S3_ENDPOINT`, `STORAGE_S3_ACCESS_KEY`, `STORAGE_S3_SECRET_KEY`. Với S3 thật có thể bỏ endpoint và dùng danh tính của workload cho build. Không dùng khóa MinIO mẫu khi kết nối AWS.
2. Tạo builder Buildx tách riêng và cấu hình cho đúng tài khoản chạy service. Khi dùng [BuildKit remote](https://docs.docker.com/build/builders/drivers/remote/), cấu hình TLS, giới hạn CPU, RAM, đĩa và mạng ở hạ tầng builder. `BUILD_BUILDER` là tên builder đã cấu hình. Image của service chứa Docker CLI và Buildx. Compose không tự tạo builder hay gắn Docker socket của host. Nếu chạy bằng container, cần cấp cấu hình Buildx và chứng chỉ cho user `appuser`.
3. Repository đích là `<BUILD_REPOSITORY_PREFIX>/<projectId>`, prefix mặc định `source2deploy`. Dùng tag `job-<buildJobId>`. Nên bật [tag bất biến](https://docs.aws.amazon.com/AmazonECR/latest/userguide/image-tag-mutability.html). Worker cần quyền đọc snapshot, xác thực, kiểm tra và push vào repository của dự án. Không đưa biến môi trường chạy ứng dụng vào Dockerfile.
4. Đặt cùng `BUILD_REGISTRY` trên deploy-service để từ chối image sai registry hoặc thiếu digest. Bộ điều phối chuyển `<host>/<repository>@sha256:<hex>` tới deploy. Xem [quy ước image ECS](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task_definition_parameters.html).
5. Khi đổi chế độ, xử lý hết hàng đợi cũ trước. Worker chỉ lấy job có `runner_mode` khớp với cấu hình của nó. Lệnh cũ thiếu thông tin kiểm chứng snapshot không đủ điều kiện chạy thật.

## Theo dõi và xử lý lỗi

- Lấy `buildJobId` qua `GET /api/v1/deployments/{id}` từ lúc mở stage build. Có thể có một khoảng ngắn trước khi consumer ghi job.
- `GET /api/v1/builds/{id}` và `GET /api/v1/registry/images/{id}` dùng chung ID cho luồng chính. Client đọc trường `data` trong `ApiResponse` thay cho object gốc. `imageTag` là tag thuần. Image chưa tồn tại hoặc UUID không khớp dữ liệu trả 404.
- Gateway kiểm tra `deployment:read`. Với lệnh mới có `requestedBy`, build kiểm tra thêm subject của người tạo deployment. Đây là kiểm tra theo người tạo, chưa có danh sách thành viên project. Bản ghi cũ thiếu người tạo không trả log. Log giới hạn 4096 ký tự, chỉ gồm mốc xử lý và thông báo kiểm soát được. Chưa có WebSocket hay log thô từ lệnh Dockerfile.
- Khi bị kẹt ở `QUEUED`, kiểm tra `runner_mode`, `available_at` và số worker. Mỗi tiến trình xử lý một job tại một thời điểm. Worker gia hạn quyền xử lý trong lúc chạy. Mặc định `BUILD_LEASE_SECONDS=60`, `BUILD_MAX_ATTEMPTS=3`. Deadline được truyền từ deployment.
- Dùng `POST /api/v1/deployments/{id}/cancel`. Trong lúc build, lệnh hủy dùng bộ ba job, deployment và stage. Nếu đã push xong trước khi nhận hủy, image có thể vẫn còn trong registry. Hủy không tự xóa image.
- Khi job đã thành công nhưng deployment chưa chuyển bước, xem `build_outbox` theo job. Một bản ghi cho kết quả chính, một bản ghi audit khi thành công. Lần gửi lại giữ nguyên ID. Khi mất kết nối sau push, worker đối chiếu digest với manifest đã lưu trước khi ghi tag. Xung đột lệnh được ghi vào `build_rejections`.

```sql
SELECT id, deployment_id, stage_execution_id, status, runner_mode, attempt,
       error_code, deadline_at, lease_until, updated_at
FROM build_jobs ORDER BY updated_at DESC LIMIT 20;

SELECT job_id, event_id, topic, attempts, available_at
FROM build_outbox WHERE published_at IS NULL ORDER BY available_at LIMIT 20;
```

Xem thêm [phân tích trước khi triển khai](implementation-plan.md) và [luồng toàn hệ thống](../deployment-flow.md).
