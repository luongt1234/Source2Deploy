# Bước 8.3 — Xác minh image trước khi cấp hạ tầng

[Kế hoạch](implementation-plan.md#step-8) · [Builder cô lập](build-hardening.md) · [Sandbox](sandbox.md) · [Database ứng dụng](sandbox-databases.md)

Mục tiêu là kiểm tra đúng image của job thành công trước khi đụng tới database hay workload. Phạm vi đã kiểm thử gồm builder offline, registry Zot thử nghiệm và worker sandbox. Chữ ký Ed25519 bao phủ digest OCI, nguồn build, chính sách quét và hash SBOM. Đây là định dạng nội bộ của Source2Deploy. Chưa có chứng nhận SLSA, kho khóa tập trung hoặc cơ chế ký Cosign.

## Luồng xử lý

1. [ContainerRunner](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/ContainerRunner.java) đọc snapshot và kiểm tra checksum theo luồng build hiện tại. Đường ký chỉ chấp nhận job nhóm ở `BUILD_MODE=isolated`. Mỗi job dùng BuildKit rootless riêng, không có mạng, tối đa 2 CPU, 3 GiB và 512 PID.
2. [OciRegistry](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/OciRegistry.java) kiểm tra SHA-256 của manifest, config và từng layer, đối chiếu kích thước trước khi quét. Worker chạy [Trivy](https://github.com/aquasecurity/trivy/releases/tag/v0.77.0) trong container riêng, không mạng, 2 CPU, 2 GiB, 128 PID. Container chỉ được đọc OCI và cache quét. Thời gian chạy tối đa 3 phút mỗi lệnh, chịu thêm deadline của job.
3. [SignedPublisher](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/SignedPublisher.java) yêu cầu scanner kết thúc thành công và trả về CycloneDX có thành phần, kích thước tối đa 12 MiB. Chặn các mức HIGH, CRITICAL, UNKNOWN. Từ chối dữ liệu quét cũ hơn 48 giờ. Không gửi output scanner, khóa hoặc SBOM lên Kafka. Nếu bị chặn khi quét, worker chưa ghi tag.
4. Worker ký [statement](../../shared/event-contracts/src/main/java/com/source2deploy/event/build/ImageEvidence.java) bằng khóa riêng của project, ghi file tạm rồi đổi tên nguyên tử thành `<evidence-dir>/<projectId>/<buildJobId>.json`. File chứa statement, chữ ký và SBOM dạng Base64. Thông tin nguồn gồm job, nhóm, service, phiên bản manifest, project, ID snapshot, commit, checksum và số byte archive. File được ghi trước khi lưu ý định push nên worker có thể phục hồi khi tag đã ghi. File tồn tại một mình chưa đủ để cấp phát.
5. Sau khi nhóm build thành công, [deployment-service](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/ReleaseBuildEvents.java) đính kèm `workloads.<service>.origin` lấy từ job thực tế và nguồn đã duyệt. [SandboxImages](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxImages.java) so sánh các trường này với statement đã xác minh, từ chối nguồn khác nhau trong cùng nhóm, kiểm tra hash và nội dung SBOM. Lần cấp mới yêu cầu scan trong 24 giờ. Cho phép lệch đồng hồ tối đa 60 giây về tương lai.
6. Worker dùng tài khoản đọc riêng để HEAD manifest qua digest và qua tag `sha-<12 ký tự đầu của commit>-job-<buildJobId>`. Cả hai phải trả đúng `Docker-Content-Digest`. Sau đó worker ghi [bản ghi giữ image](../../infrastructure-service/src/main/resources/db/migration/V4__sandbox_image_holds.sql). Chỉ khi toàn bộ nhóm đạt mới sang migration và Docker.

## Cấu hình trên máy thử

Mặc định luồng build cũ vẫn chạy khi ba biến ký đều trống. Cấu hình thiếu một phần hoặc bật ký trên builder có mạng khiến service từ chối khởi động. Khi bật sandbox, bằng chứng hợp lệ luôn bắt buộc. Các lệnh cũ thiếu `origin` cần build lại. Dòng `sandbox_image_reviews` cũ được giữ làm điều kiện từ chối bổ sung. Gán tất cả cờ thành true vẫn không thay thế được chữ ký.

| Tiến trình | Biến môi trường | Giá trị mẫu |
| --- | --- | --- |
| build | `BUILD_MODE`, `BUILD_REGISTRY`, `BUILD_REPOSITORY_PREFIX` | `isolated`, `https://registry.example.test`, `source2deploy` |
| build | `BUILD_SIGNING_DIR` | `C:/s2d-private/build` |
| build | `BUILD_EVIDENCE_DIR` | `C:/s2d-evidence` |
| build | `BUILD_TRIVY_CACHE` | `s2d-trivy-db` |
| infrastructure | `RELEASE_SANDBOX_ENABLED` | `true` |
| infrastructure | `RELEASE_SANDBOX_REGISTRY`, `RELEASE_SANDBOX_REGISTRY_SCHEME` | `registry.example.test/source2deploy`, `https` |
| infrastructure | `RELEASE_SANDBOX_TRUST_DIR` | `C:/s2d-private/infra` |
| infrastructure | `RELEASE_SANDBOX_EVIDENCE_DIR` | Cùng kho bằng chứng với build, mount chỉ đọc |

Dùng đường dẫn tuyệt đối nằm ngoài checkout. Mỗi project dùng một cặp khóa Ed25519 riêng do người vận hành cấp. Trong thư mục build đặt `<projectId>.pk8` dạng PKCS#8 DER và `<projectId>.basic` chứa `user:password` của writer. Trong thư mục infra đặt `<projectId>.pub` dạng X.509 SubjectPublicKeyInfo DER và file `.basic` cho reader. Tách ACL thư mục, giới hạn quyền đọc theo tiến trình. Không chia sẻ khóa riêng qua thư mục bằng chứng. Cơ chế hiện tại có một khóa tin cậy cho mỗi project. Khi đổi khóa phải tính tới các lệnh cần xác minh lại.

Chỉ cho phép HTTP trên loopback. Trên registry thử nghiệm, áp dụng [phân quyền theo repository của Zot](https://zotregistry.dev/articles/authn-authz/) cho `source2deploy/<projectId>/**`. Dùng writer riêng với `read,create`, reader riêng với `read`. Không cấp `update`, `delete`, quyền quản trị hoặc chính sách mặc định mở. Giữ tag bất biến, không đặt quy tắc xóa tag tự động. Xem cấu hình chạy thật trong [SignedPublicationIT](../../build-service/src/test/java/com/source2deploy/buildservice/infrastructure/runner/SignedPublicationIT.java). Cấp quyền ở registry do người vận hành thực hiện. Worker không tự tạo user hay sửa ACL của registry.

## Bảo vệ digest và phục hồi

- `sandbox_image_holds.protected_until` là `infinity` trong khi đang chuẩn bị hoặc đang sử dụng. Khi thu hồi hay từ chối, các bản ghi đã tạo được giữ thêm 7 ngày. Nếu nhiều nhóm cùng dùng digest, phải xét tất cả bản ghi. Khi phát lại lệnh `PREPARED` với cùng statement, worker dùng thời điểm xác minh đầu tiên để kiểm tra tuổi scan và vẫn kiểm tra chữ ký, hash cùng hai tham chiếu registry.
- Chưa có tiến trình xóa image. Registry thử nghiệm giữ tag lâu hơn cửa sổ rollback. Quản trị viên hoặc công cụ dọn dẹp ngoài hệ thống phải kiểm tra truy vấn dưới đây trước khi thay đổi retention. Bản ghi PostgreSQL không ngăn quản trị viên registry tự xóa dữ liệu.
- Khi registry tạm thời không phản hồi, trả 429 hoặc 5xx, worker sandbox hẹn kiểm tra lại sau 30 giây. Với `REGISTRY_DENIED`, kiểm tra quyền đọc, đường dẫn project và tag. Với `IMAGE_REJECTED`, kiểm tra nguồn, chữ ký, khóa và SBOM. Với `IMAGE_SCAN_STALE`, cập nhật dữ liệu quét và chạy lại build. Không sửa trực tiếp statement hoặc thay digest của job cũ.

```sql
select image_ref, max(protected_until) as keep_until
  from sandbox_image_holds
 where protected_until > now()
 group by image_ref;
```

## Chạy test

Các lệnh sau nạp dữ liệu quét qua mạng ở bước chuẩn bị. Chỉ mount cache đọc trong lúc quét. Cần Docker Engine Linux, Maven, Java 21 và các image của [bài thử hạ tầng](sandbox.md). Dùng volume riêng cho từng lần cập nhật và chuyển worker sang volume mới sau khi tải thành công.

```powershell
$scanner = 'aquasec/trivy@sha256:6c905f47039ccead7e05e9c452b9a880e02d5a410d7eb6b70fa71fd9f7f54a36'
$env:BUILD_TRIVY_CACHE = 's2d-trivy-db'
docker pull $scanner
docker pull moby/buildkit:rootless
docker volume create $env:BUILD_TRIVY_CACHE
docker run --rm --mount "type=volume,source=$env:BUILD_TRIVY_CACHE,target=/cache" $scanner image --cache-dir /cache --no-progress --download-db-only
mvn -B -ntp -pl build-service -am test "-Dtest=SignedPublisherTest,SignedPublicationIT,IsolatedBuilderIT" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp -pl infrastructure-service -am test "-Dtest=SandboxImagesTest,SandboxDockerIT" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp verify
```

Bài build thật dùng một package mẫu trong image `FROM scratch`. [SandboxDockerIT](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxDockerIT.java) dùng hai image Python chạy thật, Kafka, PostgreSQL, Docker và HAProxy, cùng bằng chứng ký bằng khóa tạm và HTTP registry mô phỏng. Hai bài chạy riêng. Chưa chạy mười service của Source2Deploy qua đường ký offline. Trivy được cấu hình offline, không tự cập nhật Java index. Cần xác minh độ phủ và chuẩn bị cache phù hợp với từng hệ sinh thái trước khi dùng ngoài sandbox.

## Kết quả ngày 24/12/2026

- `mvn verify` qua 14/14 module với 233 test. Hai lượt kiểm thử riêng qua 5/5 mỗi lượt. Trong 10 test này có 7 ca đã tính trong verify. Tổng cộng 236 ca khác nhau, không lỗi, không bỏ qua.
- `SignedPublicationIT` xác minh SBOM của package mẫu, chữ ký, tra cứu manifest bằng digest và tag, phục hồi từ ý định đã lưu. Zot chặn writer ghi đè hoặc xóa, chặn reader ghi và từ chối truy cập chéo project. `IsolatedBuilderIT` kiểm tra build offline, loại file nhạy cảm và push image.
- `SandboxDockerIT` xác nhận hai bản ghi giữ image vô thời hạn khi đang sử dụng, chuyển sang cửa sổ 7 ngày sau thu hồi. Các test thường kiểm tra thiếu bằng chứng, sai khóa, sai digest, sửa SBOM, sai nguồn, kết quả quá hạn, báo cáo rủi ro giả lập, mất quyền đọc, tag bị thay và cờ thủ công không thể bỏ qua chữ ký. Chưa thử quét image chứa lỗ hổng thật.
