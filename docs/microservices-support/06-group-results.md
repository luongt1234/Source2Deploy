# Bước 6 — Kết quả build theo nhóm

[Kế hoạch](implementation-plan.md#step-6)

Sau khi [scheduler cấp job](05-group-builds.md), mỗi deployment con giữ kết quả riêng. Nhóm mặc định chỉ build và xác minh image. Kể cả khi tất cả service thành công, hệ thống chỉ gửi yêu cầu hạ tầng nếu cả người duyệt và máy chủ cùng bật rollout.

## Ví dụ ba service

Gửi phần thân sau đến `POST /api/v1/release-groups/{id}/approve` với [quyền và khóa idempotency](04-release-groups.md). Trong ví dụ, Dockerfile của `api` đã khai báo `ARG S2D_IMAGE_BASE` và sử dụng giá trị này. `worker` build độc lập.

```json
{
  "manifestVersion": 1,
  "selectedServices": ["base", "api", "worker"],
  "failurePolicy": "ALL_OR_NOTHING",
  "maxParallelBuilds": 2,
  "overrides": {
    "api": {"imageInputs": {"S2D_IMAGE_BASE": "base"}}
  }
}
```

- Mỗi giá trị trong `imageInputs` là tên service được chọn. Hệ thống suy ra `buildDependsOn`, kiểm tra đích và chu trình. Cạnh chờ runtime và module dùng chung không giữ slot build.
- Scheduler chỉ cấp job cho `api` sau khi có kết quả thành công của `base`. Worker kiểm tra registry, prefix và project, rồi truyền `--build-arg S2D_IMAGE_BASE=<repository>@sha256:<digest>` cho Docker Buildx. Dockerfile quyết định cách dùng tham chiếu. Nếu dùng làm base image, builder phải truy cập được registry.
- Chỉ hỗ trợ Dockerfile có sẵn và tên biến khớp `S2D_IMAGE_[A-Z0-9_]{1,64}`. Tham số build có thể xuất hiện trong image. Không dùng chúng để truyền secret. Chưa chuyển file, JAR hay thư mục giữa các job.

```mermaid
flowchart TD
    A["Duyệt base, api, worker"] --> B["Build base"]
    A --> W["Build worker"]
    B -->|Lỗi| F["base FAILED, api BLOCKED"]
    W -->|Thành công| D["Giữ digest worker"]
    F --> X["BUILD_FAILED khi hết job khả thi"]
    D --> X
    X -->|Retry base| R["Job và stage mới"]
    R -->|Thành công| I["Có digest base"]
    B -->|Thành công| I
    I --> C["Build api với S2D_IMAGE_BASE"]
    C -->|Thành công| G{"Đủ digest của mọi service?"}
    G -->|Có| S["BUILD_SUCCEEDED"]
    S -->|Hai cờ rollout cùng bật| O["Ghi một lệnh hạ tầng chung vào outbox"]
```

## Theo dõi và khôi phục

`GET /api/v1/release-groups/{id}` trả `data.statusCounts` theo trạng thái có mặt và `data.blockingServices` gồm các service lỗi hoặc bị chặn. Mỗi phần tử `children` có `attempt` của job hiện tại (0 khi chưa cấp job) và `blockedBy` liệt kê các đầu vào trực tiếp còn thiếu.

| Khi xảy ra | Hành vi |
| --- | --- |
| Một job thất bại | Các service phụ thuộc trực tiếp hoặc gián tiếp chuyển sang `BLOCKED` với `DEPENDENCY_FAILED`. Job độc lập tiếp tục. Khi hết việc khả thi, nhóm sang `BUILD_FAILED`. |
| Worker thử lại | Giữ cùng job, stage, số lần chạy của deployment và slot. |
| Người dùng gọi `POST /api/v1/release-groups/{id}/services/base/retry` | Khi snapshot còn hạn, đặt lại riêng service lỗi. Scheduler cấp job và stage mới, giữ lịch sử cũ và digest đã có. Chỉ mở lại service bị chặn khi đã đủ đầu vào. |
| Gọi `POST /api/v1/release-groups/{id}/cancel` khi đang build | Dừng cấp job. Hủy ngay các service đang chờ hoặc bị chặn. Với job đang chạy, gửi lệnh hủy đúng job, deployment và stage. Chờ kết quả hoặc deadline trước khi kết thúc. Image đã push có thể còn ở registry. Sau build, xem [hủy rollout](09.4-rollout-controls.md). |

[Consumer](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/messaging/consumer/GroupBuildResultConsumer.java) chỉ nhận kết quả chính. [Kho trạng thái](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/ReleaseBuildStore.java) ghi inbox theo consumer và event ID, khóa nhóm, đối chiếu project, snapshot, phiên bản, service, deployment, job và stage. Cập nhật attempt, slot, deployment, trạng thái nhóm và outbox trong cùng giao dịch. Nếu rollback, có thể xử lý lại cùng event ID. Bản tin muộn không thay đổi job đã kết thúc.

[Monitoring](../../monitoring-service/src/main/java/com/source2deploy/monitoringservice/infrastructure/messaging/consumer/ReleaseMonitoringConsumer.java) nhận `ReleaseBuildProgressEvent` trên `release.group.events` khi cấp và kết thúc job. Log dùng ID sự kiện làm khóa, có nhóm, service, lần chạy, job, trạng thái và các số đếm tại thời điểm ghi. Không sao chép output Docker, cấu hình hay lý do lỗi tự do. GET đọc trạng thái hiện tại từ DB khi Kafka đang phát lại sự kiện.

## Điều kiện gửi yêu cầu hạ tầng

Mặc định `RELEASE_ROLLOUT_ENABLED=false` trên deployment-service. Nếu gửi `"rollout": true` khi cờ này tắt, API trả 409. Khi cờ bật, bỏ qua trường `rollout` vẫn chỉ build. [Bộ phát sự kiện](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/ReleaseBuildEvents.java) kiểm tra lại cờ, bản duyệt, chính sách phát hành (`ALL_OR_NOTHING` yêu cầu toàn bộ service thành công; từ [bước 10.5](10.5-partial-releases.md), `PARTIAL` cho phép phát hành tập service độc lập đủ điều kiện khi nhóm ở `PARTIALLY_FAILED`) và tập image trước khi ghi lệnh.

[Migration V8](../../deployment-service/src/main/resources/db/migration/V8__release_transitions.sql) giới hạn một lệnh cho mỗi nhóm, phiên bản và bước chuyển. Lệnh `GroupInfrastructureRequestedEvent` trên `group.infrastructure.events` chứa ID lệnh, nhóm, phiên bản, project, môi trường và ánh xạ service sang image theo digest. Lệnh còn mang `workloads` từ manifest đã duyệt, gồm cổng, visibility, readiness và `configRefs`. [Worker sandbox ở bước 8](08.1-sandbox.md) có thể nhận lại cùng `commandId` để đối chiếu với Docker. Nhóm giữ `BUILD_SUCCEEDED` và trả thêm trường `rollout` khi [bộ điều phối](09.1-rollout.md) phát quyết định cho nhóm.

## Kiểm chứng

- [ReleaseGroupIntegrationTest](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/ReleaseGroupIntegrationTest.java) dùng PostgreSQL thật, mô phỏng Kafka và kết quả worker. Các ca gồm hai kết quả cuối đồng thời, phát lặp, rollback, relay khởi động lại, lỗi dây chuyền, retry, hủy và deadline.
- [BuildPipelineIT](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPipelineIT.java) dùng checkout mẫu, Kafka, PostgreSQL, MinIO, Buildx và registry local. Test xác minh digest, đọc label từ cấu hình image của service tiêu thụ, kiểm tra log của cả ba service và yêu cầu không có lệnh hạ tầng.
- [Bước 7](implementation-plan.md#step-7) mở rộng sang kiểm tra ứng dụng đang chạy và build đủ 10 service của Source2Deploy.
