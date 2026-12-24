# Bước 7.1 — Bảo vệ đầu vào và khôi phục worker

## Giới hạn build context

[SnapshotReader](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/SnapshotReader.java) kiểm tra checksum, kích thước, đường dẫn, loại entry và tổng quota trước khi cấp file cho Docker. [ContextPolicy](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/ContextPolicy.java) kiểm tra từng thành phần đường dẫn ở mọi độ sâu, không phân biệt hoa thường. Các file bị loại vẫn tính vào quota archive.

- Không ghi vào workspace các file như `.env`, `.env.*`, `*.env`, khóa và keystore, thư mục `.git`, `.ssh`, `.aws`, `.docker`, `secrets` và một số file xác thực của package manager. Danh sách đầy đủ nằm trong code. Điều này cũng loại file mẫu như `.env.example`.
- Khi gặp header private key PEM trong file mang tên khác, worker dừng với `SENSITIVE_BUILD_INPUT`. Thông báo không chứa đường dẫn hay nội dung khóa. Lệnh build phụ thuộc vào file bị loại có thể thất bại. Hãy dùng cấu hình mẫu công khai và cấp credential ngoài source.
- Bộ lọc hoạt động trước Docker và độc lập với `.dockerignore`. Nó không thay đổi archive gốc ở source-service. Người dùng vẫn cần giữ secret ngoài Git. Bộ lọc theo tên và header không nhận diện được mọi mật khẩu, token tùy ý hay dữ liệu mã hóa.

## Builder offline

Đặt `BUILD_MODE=isolated` và `BUILD_REGISTRY` trỏ tới registry thử nghiệm. Nạp sẵn image `moby/buildkit:rootless` vào daemon Docker của worker. [IsolatedBuilder](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/IsolatedBuilder.java) dùng `--pull=never`. Nếu máy thiếu image hoặc Docker không hỗ trợ cấu hình này, job sẽ thất bại. Không tự chuyển sang builder dùng chung.

| Thuộc tính | Cấu hình |
| --- | --- |
| Tách job | Một container BuildKit rootless cho từng lần build. Worker gửi tar qua stdin và nhận OCI qua stdout. Không bind mount thư mục host, Docker socket hay cache giữa các job |
| Mạng | `--network=none`. Build offline, ví dụ Dockerfile dùng `FROM scratch` với binary có sẵn. Worker bên ngoài container đọc snapshot và push OCI |
| CPU và RAM | 2 CPU, RAM 3 GiB, giới hạn memory và swap bằng nhau, 512 PID |
| Ghi file | Root filesystem chỉ đọc. tmpfs 1 GiB ở `/tmp`, 1536 MiB cho dữ liệu BuildKit và 16 MiB ở `/run/user/1000` |
| Kết thúc | Deadline của job, dọn container khi hủy, `--rm` và giới hạn 900 giây trong container để tránh bỏ lại build vô thời hạn nếu worker chết |

Chế độ này dành cho thử nghiệm trên Docker Linux. RootlessKit ở đây dùng profile seccomp và AppArmor `unconfined` cùng `--oci-worker-no-process-sandbox`. Chỉ chạy trên máy worker chuyên dụng, có kiểm soát nguồn. Không coi đây là ranh giới cách ly an toàn cho nhiều khách hàng không tin cậy. Cần VM hoặc worker chuyên biệt, kiểm soát egress và quota ở hạ tầng trước khi nhận repository tùy ý.

`simulated` vẫn là mặc định. `local` và `ecr` tiếp tục dùng Buildx đã cấu hình. Các giới hạn của `isolated` không áp dụng cho hai chế độ đó. Bài build 10 service cần tải base image và dependency nên chạy ở `local` với commit đã ghim.

## Kiểm thử

Chạy từng lệnh từ gốc repository. Dùng JDK 21, Maven, Docker Linux có Buildx và image rootless đã nạp. Các cờ workflow cần JAR đã đóng gói bởi `verify`.

```powershell
mvn -B -ntp verify
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT,IsolatedBuilderIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true"
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT#deploymentThroughAllWorkers" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true" "-Ds2d.publication=true"
```

- [IsolatedBuilderIT](../../build-service/src/test/java/com/source2deploy/buildservice/infrastructure/runner/IsolatedBuilderIT.java) build và push image scratch vào registry tạm. Dockerfile cố copy `.env` phải thất bại.
- [BuildPipelineIT](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPipelineIT.java) gửi job có deadline 12 giây với lệnh ngủ 90 giây. Worker phải vào bước build, trả `BUILD_TIMEOUT`, giải phóng claim và không lưu image. Ca deadline phía deployment dùng SQL vẫn được giữ riêng để kiểm tra bản tin muộn.
- [PublicationRecovery](../../build-service/src/test/java/com/source2deploy/buildservice/PublicationRecovery.java) dùng [worker thử nghiệm](../../build-service/src/test/java/com/source2deploy/fixtures/PublicationWorker.java) tạm dừng tại ranh giới ghi nhận ý định push và xác nhận manifest. Tiến trình cha dừng cưỡng bức worker ở mỗi mốc. Hai JVM mới cùng thăm dò hàng đợi, job chỉ được nhận thêm một lần. Relay được giữ lại trong giai đoạn này để có thể dừng worker sau DB commit. JVM production tiếp theo phải phát được kết quả còn trong outbox. Kiểm tra một digest xuyên suốt và một kết quả được inbox áp dụng.
- [BuildPublishingTest](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPublishingTest.java) đồng bộ tám luồng trước khi tranh lease đã hết hạn trong PostgreSQL. Chỉ một luồng được nhận job. Token cũ không thể gia hạn hoặc ghi đè kết quả.
- Xem [các ca phục hồi và build cả repository](pipeline-validation.md) để chạy hai chế độ còn lại. Tách [môi trường](../../build-service/src/test/java/com/source2deploy/buildservice/PipelineEnvironment.java), [kịch bản nhóm](../../build-service/src/test/java/com/source2deploy/buildservice/ReleaseGroupScenarios.java) và [xác minh registry](../../build-service/src/test/java/com/source2deploy/buildservice/RegistryImageVerifier.java) để giữ nguyên điểm gọi Maven.

## Kết quả ngày 24/12/2026

- `mvn verify` đạt 198 test trên 14 module. Lượt Docker riêng đạt 9 test trong `BuildPipelineIT` và 1 test trong `IsolatedBuilderIT`.
- Chế độ `s2d.publication` đạt với cùng một job qua ba lần nhận. Digest đã lưu trước push trùng với digest sau khôi phục. Outbox được phát sau khi JVM mới khởi động.
- Lượt `s2d.recovery` đầu hết thời gian chờ health check trước khi chạy kịch bản, log báo Kafka consumer khởi động trễ. JVM deployment-service trong bài test được đặt `-Djdk.virtualThreadScheduler.parallelism=16` khi giới hạn hai CPU. Lượt chạy lại đạt sau 108,1 giây. Không thay đổi cấu hình production.
- [Bảng hồi quy 10 service](self-build-results.md) ghi lại job và đối chiếu digest trên cùng commit đầu vào.
