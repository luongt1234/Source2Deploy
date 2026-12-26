# Bước 10.1 — Build theo thay đổi cho release group

[Bước 10.1](implementation-plan.md#step-10-1) · [Duyệt nhóm](04-release-groups.md) · [Scheduler và worker](05-group-builds.md) · [Xác minh image](08.3-image-policy.md)

Khi duyệt một nhóm **chỉ build**, truyền `reuseFromGroupId` để so sánh với một nhóm đã build thành công. Service có đầu vào giữ nguyên và digest còn tồn tại có thể dùng lại image. Mỗi service vẫn có deployment con để theo dõi kết quả. Bỏ trường này để yêu cầu build mới cho toàn bộ nhóm.

## Cách dùng

1. Triển khai migration V12 và phiên bản mới của deployment-service cùng analyzer-service. Thiết lập [quyền và cấu hình build local](05-group-builds.md). Giữ `RELEASE_BUILD_TRUSTED_SOURCE` của deployment-service và build-service trùng với `<projectId>@<commit>` đang chuẩn bị build. Khi đổi commit, cập nhật cả hai tiến trình. Việc chọn nhóm mốc không cấp thêm quyền cho commit.
2. Tạo và duyệt nhóm đầu tiên như bình thường. Chờ `BUILD_SUCCEEDED`. Lưu `data.id` làm mốc. Cần cùng chủ nhóm, project, repository URL, branch và môi trường.
3. Tạo nhóm cho commit tiếp theo. Khi nhóm ở `AWAITING_APPROVAL`, đọc `data.proposal.draft.manifestVersion` và chọn **đầy đủ** các service mong muốn cùng dependency. Gửi `POST /api/v1/release-groups/{id}/approve` với bearer token có `deployment:create`, khóa `Idempotency-Key` mới và body như dưới đây. Thay UUID và tên service theo nhóm thực tế.

```json
{
  "manifestVersion": 1,
  "selectedServices": ["app-1", "app-2", "app-3", "app-4"],
  "failurePolicy": "ALL_OR_NOTHING",
  "maxParallelBuilds": 2,
  "reuseFromGroupId": "8c9c6884-822d-4b54-9c33-74907316aefb",
  "overrides": {
    "app-3": { "imageInputs": { "S2D_IMAGE_BASE": "app-1" } }
  }
}
```

4. Đọc `GET /api/v1/release-groups/{id}` với quyền `deployment:read`. Trường `data.reuse` chỉ xuất hiện khi người duyệt chọn mốc. Ví dụ khi `app-1` và `app-2` dùng chung thư viện vừa sửa, `app-3` nhận image từ `app-1` và `app-4` độc lập.

```json
{
  "fromGroupId": "8c9c6884-822d-4b54-9c33-74907316aefb",
  "reason": "COMPARED",
  "rebuild": ["app-1", "app-2", "app-3"],
  "reusedJobs": { "app-4": "62f4065c-9391-407f-a8b0-099880958ad6" }
}
```

`rebuild` là danh sách cần build tại thời điểm duyệt. Xem tiến độ hiện tại trong `data.children`. Service dùng lại image có `status=BUILD_SUCCEEDED`, `attempt=0`, không có job mới và giữ repository cùng digest gốc. `reusedJobs` trỏ về job thực sự tạo image, kể cả khi qua nhiều nhóm trung gian. Nếu mọi service đều dùng lại được, biên nhận HTTP 202 trả ngay `data.status=BUILD_SUCCEEDED`. Gửi lại cùng khóa và cùng nội dung trả biên nhận ban đầu.

## Quyết định build

```mermaid
flowchart TD
    A[Analyzer xác minh archive và lập manifest] --> B[Duyệt tập service]
    B --> C{Có mốc hợp lệ và chỉ build?}
    C -->|Không| F[Build toàn bộ tập đã duyệt]
    C -->|Có| D{Đủ bằng chứng cho mọi service?}
    D -->|Không| F
    D -->|Có| E[So sánh đầu vào và lần theo các cạnh image]
    E --> G{Xác minh được mọi image định dùng lại?}
    G -->|Không| F
    G -->|Có| H[Ghi nguồn gốc và digest vào nhóm mới]
    H --> I{Còn service chờ?}
    I -->|Có| J[Scheduler chỉ cấp job cho service PENDING]
    I -->|Không| K[BUILD_SUCCEEDED]
    F --> J
```

- [Bộ giải nén](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/infrastructure/storage/TarGzSafeExtractor.java) xác minh kích thước và checksum, lập chỉ mục đường dẫn, thư mục, nội dung file và bit thực thi từ tar. Archive có đường dẫn không chuẩn hoặc trùng không cung cấp bằng chứng dùng lại. Chỉ fingerprint tổng hợp theo service được đưa vào `proposal.buildFingerprints`.
- [Analyzer](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/application/service/BuildInputs.java) tính SHA-256 theo thứ tự đường dẫn ổn định. Đầu vào gồm app root, các module nguồn, Dockerfile, quy tắc ignore và phạm vi build context. Mặc định tính toàn context. Có thể thu hẹp với Dockerfile `FROM scratch` chỉ dùng `COPY` đường dẫn tĩnh trong tập lệnh giới hạn, hoặc `Dockerfile.dockerignore` bắt đầu bằng `**` với ngoại lệ đường dẫn cụ thể và `!**/pom.xml`. Quy tắc chưa hỗ trợ sẽ mở rộng lại phạm vi. Không chạy shell để suy đoán phụ thuộc.
- [Deployment](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/BuildReusePlanner.java) đối chiếu fingerprint phiên bản `v1`, build plan ngoài ID snapshot, module, ánh xạ image và phụ thuộc build đã duyệt. Khi producer thay đổi, tất cả consumer trực tiếp và gián tiếp được build lại. Cạnh chờ runtime `readyAfter` không tạo phụ thuộc image.
- [Tra cứu registry](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/registry/BuildImageLookup.java) đối chiếu repository của đúng project và service. Gửi HEAD theo digest tới `BUILD_REGISTRY`, yêu cầu HTTP 200 và `Docker-Content-Digest` trùng khớp. Endpoint dùng HTTPS hoặc HTTP loopback, không chuyển hướng. Thời hạn mỗi lần kiểm tra là 2 giây. Sau 3 giây không bắt đầu thêm lần kiểm tra mới. Phần tra cứu chạy trong giao dịch duyệt, trước khi giữ slot build. Khi cấu hình `BUILD_REGISTRY_TRUST_DIR` (thư mục tuyệt đối chứa file đọc `<projectId>.basic` như [bước 8.3](08.3-image-policy.md)), yêu cầu gắn `Authorization: Basic` theo từng project và đóng mặc định nếu thiếu hoặc sai file thông tin đăng nhập; để trống biến này chỉ gửi HEAD ẩn danh cho registry thử nghiệm không bật xác thực.
- [Kho dữ liệu](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/ReleaseStore.java) kiểm tra job gốc đã thành công và đúng digest, lưu quyết định cùng bản duyệt và deployment con trong một giao dịch. Các job mới vẫn đi qua scheduler, cơ chế retry, hủy và giới hạn song song hiện có.

| `data.reuse.reason` | Hành vi |
|---|---|
| `COMPARED` | Đã so sánh đầy đủ. Từ 0 đến toàn bộ service có thể cần build lại. |
| `BASELINE_UNAVAILABLE` | Mốc không tồn tại, sai phạm vi hoặc chưa thành công. Build toàn bộ. |
| `INPUTS_UNKNOWN` | Mốc cũ thiếu fingerprint, thiếu service, sai phiên bản bằng chứng hoặc không đối chiếu được job gốc. Build toàn bộ. |
| `REGISTRY_UNVERIFIED` | Có ít nhất một digest dự kiến dùng lại không xác minh được. Build toàn bộ. |
| `UNTRUSTED` | Không dùng lại image. Scheduler vẫn chờ pin hợp lệ để cấp job. |
| `ROLLOUT` | Build toàn bộ để giữ bằng chứng đã ký theo job, nhóm và snapshot mới. Cờ bật rollout trên máy chủ vẫn bắt buộc. |

**Giới hạn** · So sánh theo đầu vào nội bộ của source. Tag image nền thay đổi, package từ mạng, phiên bản builder hoặc yêu cầu quét lại cần một lượt build đầy đủ bằng cách bỏ `reuseFromGroupId`. Kiểm tra HEAD chỉ xác nhận digest tại thời điểm duyệt, không thay thế chính sách giữ image của registry.

## Áp dụng cho Source2Deploy

Mười Dockerfile dùng `COPY . .` ở gốc reactor. Mỗi [file ignore riêng của Dockerfile](../../build-service/Dockerfile.dockerignore) cho phép đọc các POM, thư mục `src` của chính service và `src` của các thư viện cần biên dịch. Khi thêm module hoặc tài nguyên build ngoài `src`, cập nhật các file tương ứng và kiểm tra lại bản build. Giữ quy tắc bảo vệ của `.dockerignore` gốc trong từng file riêng.

| Thay đổi mô phỏng trên cấu hình hiện tại | Tập phải build khi chọn đủ 10 |
|---|---|
| Mã nguồn `build-service` | 1 service |
| `shared/event-contracts/src` | 8 service, trừ `auth-service` và `gateway-service` |
| `shared/resource-security/src`, POM gốc hoặc POM của gateway | Cả 10 service |
| `docs/readme.md` | 0 service |

## Kiểm thử ngày 25/12/2026

`mvn -B -ntp verify` qua 268 test trên 14 module, không lỗi hoặc bỏ qua. Các test tích hợp `*IT` bên dưới chạy riêng.

Từ gốc repository với JDK 21, Maven, Docker và Buildx.

```powershell
mvn -B -ntp verify
if ($LASTEXITCODE -ne 0) { throw 'verify failed' }
mvn -B -ntp -pl analyzer-service -am test "-Dtest=BuildInputsTest,Source2DeployImpactIT" "-Dsurefire.failIfNoSpecifiedTests=false"
if ($LASTEXITCODE -ne 0) { throw 'impact checks failed' }
mvn -B -ntp -pl deployment-service -am test "-Dtest=BuildImageLookupIT" "-Dsurefire.failIfNoSpecifiedTests=false"
if ($LASTEXITCODE -ne 0) { throw 'registry checks failed' }
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT#deploymentThroughAllWorkers" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true" "-Ds2d.incremental=true"
if ($LASTEXITCODE -ne 0) { throw 'incremental workflow failed' }
Get-ChildItem -Path '*-service/Dockerfile' | ForEach-Object {
    docker buildx build --output=type=cacheonly --file $_.FullName .
    if ($LASTEXITCODE -ne 0) { throw "Build failed for $($_.Directory.Name)" }
}
```

- [Test phạm vi của repository](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/application/service/Source2DeployImpactIT.java) dùng manifest và quy tắc thật, mô phỏng thay đổi trên chỉ mục file. 10/10 Dockerfile đã build riêng với Buildx, chỉ lưu cache, không push.
- [Test API](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/ReleaseGroupIntegrationTest.java) dùng MockMvc và PostgreSQL với Kafka và registry mô phỏng. Đã kiểm tra lệnh trùng, sai chủ sở hữu, sai digest gốc, thiếu bằng chứng, rollout, chuỗi phụ thuộc image, thay đổi override và dùng lại qua nhiều phiên bản.
- [Test HTTP & Zot registry](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/infrastructure/registry/BuildImageLookupIT.java) và [BuildImageLookupTest](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/infrastructure/registry/BuildImageLookupTest.java) dùng máy chủ loopback và Zot bật phân quyền theo project để xác nhận chỉ chấp nhận đúng repository, đúng digest, đúng thông tin đọc `<projectId>.basic` và HTTP 200. Các phản hồi 307, 401, 404, 429, 503, header thiếu hoặc sai, đường dẫn trust tương đối hoặc thiếu file `.basic` đều bị từ chối.
- [Pipeline bốn service](../../build-service/src/test/java/com/source2deploy/buildservice/ReleaseGroupScenarios.java) đi qua HTTP của deployment-service, Kafka, MinIO, PostgreSQL, các worker, Docker và registry cục bộ. [Checkout thử](../../source-service/src/test/java/com/source2deploy/fixtures/PipelineSource.java) mô phỏng hai commit. Tiến trình deployment và build worker khởi động lại với pin mới. Ba nhóm đều đạt `BUILD_SUCCEEDED`, lần lượt có **4, 3 và 0 job**. Lượt hai build lại hai service có chung thư viện và một consumer image. Lượt ba giữ nguyên cả bốn digest.
