# Bước 5 — Lập lịch và build các service trong nhóm

[Kế hoạch](implementation-plan.md#step-5)

Sau khi [duyệt manifest](04-release-groups.md), mỗi service đã chọn có một deployment con. Trong chế độ build thật (`local`, `isolated` hoặc `harbor`), scheduler cấp job cho từng deployment con đang chờ, worker tạo image và registry xác nhận digest. Nhóm dừng tại `BUILD_SUCCEEDED`, `BUILD_FAILED`, `PARTIALLY_FAILED` (với chính sách [phát hành một phần](10.5-partial-releases.md)) hoặc `CANCELLED`. Mặc định chỉ build. Có thể chọn [mốc so sánh](10-incremental-builds.md) khi duyệt để dùng lại image không đổi. Xem [điều kiện gửi yêu cầu hạ tầng chung](06-group-results.md).

## Bật trên fixture đã kiểm soát

Mặc định `RELEASE_BUILD_TRUSTED_SOURCE` rỗng. Nhóm đã duyệt sẽ chờ ở `APPROVED`. Để chạy thử, dùng cùng giá trị `<project UUID>@<commit Git đầy đủ>` (hoặc danh sách nhiều cặp ngăn cách bởi dấu phẩy cho [polyrepo](10.3-polyrepo.md)) trên deployment-service và build-service, với commit đã được rà soát. Có thể lấy ID project và commit từ `data.proposal.draft.source` (hoặc `data.proposal.draft.sources`) trước khi duyệt. Cấp quyền project và môi trường theo [hướng dẫn bước 4](04-release-groups.md).

| Biến | Service | Ý nghĩa |
| --- | --- | --- |
| `RELEASE_BUILD_TRUSTED_SOURCE` | Cả hai | Cho phép một cặp `<projectId>@<commit>` hoặc danh sách nhiều cặp ngăn cách bởi dấu phẩy (polyrepo). Worker đối chiếu lại khi nhận job |
| `RELEASE_BUILD_CAPACITY` | deployment | Trần tổng số lần build nhóm đang giữ chỗ trong cùng database. Mặc định 1 |
| `BUILD_WORKER_CONCURRENCY` | build | Số job chạy đồng thời trên một tiến trình, dùng chung cho cả luồng đơn và nhóm. Mặc định 1, khoảng 1–32 |
| `BUILD_MODE` | build | Dùng `local`, `isolated` ([bước 7.1](07.1-build-hardening.md) / [8.3](08.3-image-policy.md)) hoặc `harbor` ([bước 10.4](10.4-harbor-registry.md)) cho nhóm. Worker từ chối `simulated` và `ecr` cho nhóm |
| `BUILD_REGISTRY` | Cả hai | Cùng gốc HTTP hoặc HTTPS của registry local. Cần khớp cả host và port |
| `BUILD_REPOSITORY_PREFIX` | Cả hai | Cùng tiền tố repository, mặc định `source2deploy` |
| `BUILD_BUILDER` | build | Builder Buildx có khả năng xuất OCI. Xem [hướng dẫn build-service](../build-service/README.md) |

Đặt trần tổng theo số worker và tài nguyên thực có. Ví dụ cấu hình một worker chạy được hai job, đặt cả hai giới hạn bằng 2. Trong yêu cầu duyệt, `maxParallelBuilds` có thể thấp hơn để giới hạn riêng nhóm. Nếu thay project hoặc commit, cần giữ nguyên cấu hình đến khi các job đang chạy kết thúc.

**Phạm vi an toàn** · Chỉ dùng mã nguồn thử đã kiểm soát. Cấu hình project và commit không cô lập Dockerfile. Chưa hỗ trợ nhận mã không tin cậy. Trước khi mở rộng cần builder cách ly, giới hạn CPU, RAM, disk, thời gian và egress. Không thêm mount Docker socket, secret runtime hoặc quyền triển khai cho mã trong build. Compose không tự cấp Docker socket. Bài test dùng Docker Buildx trên máy chạy test và các container tạm.

## Thứ tự xử lý

```mermaid
sequenceDiagram
    participant S as Scheduler
    participant D as DB deployment
    participant K as Kafka
    participant B as BuildQueue và BuildWorker
    participant R as OCI registry
    S->>D: Khóa, tính số slot và kiểm tra bản duyệt
    S->>D: Lưu attempt DISPATCHED, child BUILDING và outbox
    D->>K: Relay phát BuildRequestedEvent
    K->>B: group.build.events
    B->>B: Claim lease, kiểm tra snapshot, Buildx
    B->>R: Push các layer và manifest
    R-->>B: Digest của tag
    B->>K: BuildCompletedEvent hoặc BuildFailedEvent
    B-->>K: ImagePushedEvent khi push thành công
    K->>D: Đối chiếu đúng lần chạy, lưu kết quả và giải phóng slot
    S->>D: Cấp tiếp job PENDING nếu còn chỗ
```

[ReleaseBuildScheduler](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/ReleaseBuildScheduler.java) đọc trạng thái bền vững sau khi duyệt hoặc retry. Mỗi lượt dùng khóa giao dịch PostgreSQL để tính trần chung, sau đó khóa nhóm. Replica không lấy được khóa sẽ thử lại trong lượt kế tiếp.

- Tổng slot còn lại bằng trần chung trừ các attempt `DISPATCHED` hoặc `BUILDING`. Mỗi child chuyển sang `BUILDING` ngay khi ghi lệnh, bao gồm thời gian chờ Kafka và hàng đợi worker.
- Số lệnh mới cho một nhóm tối đa bằng phần nhỏ hơn giữa slot chung còn lại và `maxParallelBuilds` trừ số child đang build. Chỉ xét child `PENDING` trong bản duyệt. Job dùng chung module nguồn hoặc chờ runtime vẫn có thể build đồng thời. Service có `imageInputs` chờ đủ các digest trước khi nhận slot.
- Mỗi lần chạy có ID job và stage riêng. Deadline lấy mốc sớm hơn giữa hạn stage và hạn snapshot. Retry nội bộ của worker giữ slot. Retry qua API cấp job mới cho service lỗi và giữ nguyên kết quả của service đã thành công.
- [ReleaseBuildStore](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/ReleaseBuildStore.java) lưu phiên bản, deadline, digest và lỗi trong `release_build_attempts`. Bản tin lặp, sai group, service, project, snapshot, stage, job hay phiên bản không thể thay kết quả của lần chạy khác.
- Khi hủy, scheduler ngừng cấp job mới. Job đang chạy chờ kết quả hoặc deadline. Worker kiểm tra lệnh hủy theo cả nhóm và lần chạy. Một image đã push vẫn có thể còn trong registry.

## Kiểm tra image

[BuildWorker](../../build-service/src/main/java/com/source2deploy/buildservice/application/service/BuildWorker.java) kiểm tra heartbeat trong khi runner chạy và gia hạn lease trước khi lấy snapshot, build và publish. Mỗi job dùng workspace tạm riêng. Dockerfile có sẵn lấy theo gốc snapshot, context có thể là thư mục cha của ứng dụng. Với công thức tự sinh, lỗi `GENERATED_CONTEXT_REQUIRES_DOCKERFILE` yêu cầu cung cấp Dockerfile có thể build từ context đã chọn.

Repository nhóm có dạng `<registry>/<prefix>/<projectId>/<serviceKey>`. Khóa service phải đúng định dạng chữ thường của manifest, tránh tự đổi tên dẫn đến trùng. Tag dùng `sha-<12 ký tự đầu commit>-job-<UUID job>`. Luồng đơn giữ tên cũ.

[OciRegistry](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/OciRegistry.java) kiểm tra tag trước khi ghi và đối chiếu digest sau push. Nếu mất phản hồi, worker dùng manifest đã lưu trước khi push để đối chiếu lại. Chỉ sử dụng lại tag khi repository và digest khớp. Nên bật chính sách tag bất biến ở registry để bảo vệ trước writer bên ngoài.

[GroupBuildResultConsumer](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/messaging/consumer/GroupBuildResultConsumer.java) chỉ dùng kết quả chính trên `group.build.events` để chuyển trạng thái. Sự kiện `ImagePushedEvent` trên `group.registry.events` phục vụ audit. GET nhóm trả trạng thái từng service, job, repository, digest và mã lỗi trong `data.children`.


## Kết quả ngày 23/12/2026

`mvn verify` qua 186 test trên 14 module. Hai lượt riêng `BuildPipelineIT` và `Source2DeployBaselineIT` lần lượt qua 8 và 5 test. Không có test bị bỏ qua. `docker compose config --quiet` thành công.

Bài tích hợp lấy một snapshot, sinh 10 plan, duyệt 3 service và xác minh 3 digest khác nhau. Hai job đầu chạy chồng thời gian. Job thứ ba được cấp khi có slot và digest của job đầu tiên. Test đọc cấu hình OCI để đối chiếu label `base` với tham chiếu image đã truyền vào Dockerfile. Không có lệnh hạ tầng cho nhóm. Bài chạy riêng trên Source2Deploy đã [xác minh đủ 10 image](07-self-build-results.md).

## Chạy lại kiểm thử

Tại gốc repo với JDK 21, Maven, Docker và Buildx, chạy các lệnh sau. Bộ test tự cấu hình project và commit của fixture. Không dùng thông tin đăng nhập registry bên ngoài.

```powershell
docker compose config --quiet
mvn -B -ntp verify
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true"
mvn -B -ntp -pl analyzer-service -am test "-Dtest=Source2DeployBaselineIT" "-Dsurefire.failIfNoSpecifiedTests=false"
```

- [ReleaseGroupIntegrationTest](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/ReleaseGroupIntegrationTest.java) kiểm tra hai scheduler tranh slot, hạn snapshot, timeout, hủy, retry, kết quả lặp hoặc đến muộn và digest không hợp lệ trên PostgreSQL.
- [BuildPublishingTest](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPublishingTest.java) kiểm tra việc claim, mất lease, xác định đúng nhóm khi hủy, phát lại và khôi phục dữ liệu push. [RegistryTestSupportTest](../../build-service/src/test/java/com/source2deploy/buildservice/infrastructure/runner/RegistryTestSupportTest.java) mô phỏng phản hồi lỗi sau khi registry đã ghi manifest.
- [BuildPipelineIT](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPipelineIT.java) chạy qua HTTP, Kafka, PostgreSQL, MinIO, Docker Buildx và registry local. [Checkout thử](../../source-service/src/test/java/com/source2deploy/fixtures/PipelineSource.java) sinh 10 ứng dụng. Duyệt hai nhóm riêng gồm hai và ba service dùng chung một file ở gốc, giới hạn hai job. [Bài kiểm tra HTTP](07-pipeline-validation.md) tải từng image theo digest và kiểm tra phản hồi của từng service. Test đối chiếu thời gian bắt đầu và kết thúc, tải manifest theo tag, tính lại SHA-256 và so sánh với digest đã lưu. Luồng nhóm yêu cầu số lệnh cấp hạ tầng bằng 0.
