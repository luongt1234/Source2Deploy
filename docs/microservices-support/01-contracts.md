# Bước 1 — Hợp đồng manifest và sự kiện nhóm

[Bước 1](implementation-plan.md#step-1) · 23/12/2026 · [Mã nguồn DTO](../../shared/event-contracts/src/main/java/com/source2deploy/event/manifest)

**Phạm vi đã có** gồm DTO bất biến, kiểm tra dữ liệu, đường ghi lệnh phân tích vào outbox và quy tắc phân tách sự kiện. Luồng đơn vẫn chạy độc lập. [Luồng nhóm](04-release-groups.md) đã tạo bản nháp, lưu bản duyệt và tạo deployment con. [Bước 5](05-group-builds.md) đã bật lập lịch cho fixture local có cấu hình cho phép.

## Từ phân tích đến phê duyệt

1. `ManifestAnalysisRequestedEvent` mang `analysis`, `source`, `storagePath` và `requestedAt`. Trong `analysis`, `commandId` định danh lệnh, `releaseGroupId` nối cả nhóm, `deploymentId` và `stageExecutionId` chỉ lần phân tích của deployment điều phối.
2. `ManifestProposedEvent` mang cùng `analysis`, bản nháp `draft`, danh sách `findings` và `analyzedAt`. Mỗi phát hiện lưu root, đường dẫn bằng chứng, detector, độ tin cậy 0–100, cảnh báo và các trường cần xác nhận. Một thành phần chưa phân loại có thể xuất hiện trong bằng chứng mà chưa có plan. Nếu phân tích thất bại, dùng `ManifestAnalysisFailedEvent` với `analysis`, `source`, `errorCode` và `failedAt`.
3. `ApprovedRelease` gắn một bản manifest với nhóm, môi trường, danh sách đã chọn, chính sách và giới hạn đồng thời. Chỉ chấp nhận lựa chọn có phần tử, không trùng và thuộc manifest. Kiểm tra quyền người duyệt, phiên bản mới nhất, dependency và lưu DB thuộc bước 3–4.
4. Khi lập lịch, từng job mang `deploymentId` con và `stageExecutionId` riêng. `buildJobId` phân biệt các lần chạy. Khi xử lý kết quả, đối chiếu cả ba ID này cùng `projectId` và thông tin nhóm. Không dùng riêng `serviceKey` để nhận kết quả retry.

## Ví dụ JSON của ApprovedRelease

Dữ liệu minh họa dưới đây dùng một service. [ManifestContractTest](../../shared/event-contracts/src/test/java/com/source2deploy/event/manifest/ManifestContractTest.java) kiểm tra cả hai chế độ build trong cùng manifest hai service.

```json
{
  "releaseGroupId": "44444444-4444-4444-8444-444444444444",
  "environment": "staging",
  "selectedServices": ["api"],
  "failurePolicy": "ALL_OR_NOTHING",
  "maxParallelBuilds": 2,
  "manifest": {
    "schemaVersion": 1,
    "manifestVersion": 7,
    "source": {
      "projectId": "11111111-1111-4111-8111-111111111111",
      "sourceSnapshotId": "22222222-2222-4222-8222-222222222222",
      "commitHash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
      "archiveChecksum": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
      "sizeBytes": 1024
    },
    "services": [{
      "serviceKey": "api",
      "kind": "APPLICATION",
      "visibility": "PUBLIC",
      "buildPlan": {
        "schemaVersion": 1,
        "sourceSnapshotId": "22222222-2222-4222-8222-222222222222",
        "appRoot": "api",
        "buildContext": ".",
        "mode": "EXISTING_DOCKERFILE",
        "dockerfilePath": "api/Dockerfile",
        "buildConfiguration": null,
        "targetPort": 8080
      },
      "sourceModules": ["common"],
      "buildDependsOn": [],
      "readyAfter": [],
      "readiness": {"path": "/ready", "timeoutSeconds": 30},
      "configRefs": {
        "DB_PASSWORD": "s2d-secret://33333333-3333-4333-8333-333333333333/DB_PASSWORD"
      }
    }]
  }
}
```

- `schemaVersion` chọn cấu trúc giải mã. `manifestVersion` là số phiên bản nội dung dương trong nhóm. [BuildPlanDto v1](../../shared/event-contracts/src/main/java/com/source2deploy/event/analysis/BuildPlanDto.java) giữ phiên bản riêng. Ở nhóm monorepo, mọi plan trong một manifest dùng chung `source`. Từ [bước 10.3](10.3-polyrepo.md), `DeploymentManifest` bổ sung trường tùy chọn `sources` (`Map<sourceKey, ManifestSource>`) cho phép nhóm polyrepo chốt nhiều snapshot cùng `projectId` vào một manifest thống nhất. Dữ liệu ví dụ dùng ID giả.
- `serviceKey` dùng chữ thường và số, có thể ngăn bằng dấu chấm, gạch ngang hoặc gạch dưới. `kind` nhận `APPLICATION`, `WORKER`, `GATEWAY`. Cổng lấy từ `buildPlan.targetPort`. `readiness` có thể để null. `sourceModules`, `buildDependsOn`, `readyAfter` luôn là các mảng riêng. `failurePolicy` hỗ trợ `ALL_OR_NOTHING` và từ [bước 10.5](10.5-partial-releases.md) hỗ trợ thêm `PARTIAL`.
- `configRefs` chỉ nhận tham chiếu dạng `s2d-secret://<UUID>/<key>` có tên trùng khóa. Kiểm tra hình thức chưa chứng minh người dùng có quyền đọc secret. Với mẫu tự sinh, `buildArgs` chỉ nhận phiên bản Java, Node, Python, `.NET` (`DOTNET_VERSION`), `Go` (`GO_VERSION`) dạng số hoặc trình quản lý gói npm, yarn, pnpm. Không đưa giá trị bí mật vào command, evidence hoặc cảnh báo.

## Quan hệ trong bản nháp

Từ [bước 3](03-build-context.md), `ServiceDefinition` có thêm `runtimeLinks` tùy chọn. Mỗi mục gồm `target`, `relation`, `evidencePath` và `requiredStart`. Bản ghi cũ thiếu trường này được đọc thành danh sách rỗng. Khi rỗng, trường được lược bỏ khỏi JSON. Schema của `BuildPlanDto` giữ nguyên.

`DeploymentManifest` kiểm tra đích và chu trình riêng cho build và runtime. Mỗi cạnh `buildDependsOn` phải tương ứng với một [đầu vào image theo digest](06-group-results.md) trong `imageInputs` của Dockerfile có sẵn. Các loại artifact còn lại trả `UNSUPPORTED_BUILD_ARTIFACT`. `ApprovedRelease` kiểm tra tập service được chọn có đủ các đích chờ bắt buộc.

## Định tuyến Kafka

| Topic | Mục đích | Bảo vệ luồng cũ |
| --- | --- | --- |
| `manifest.analysis.events` | Lệnh phân tích và phản hồi manifest | Dùng [enqueueManifestAnalysis](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/port/output/DeploymentOutboxPort.java). Adapter kiểm tra topic, loại event và ID. Consumer phân tích cũ chỉ xử lý `AnalysisRequestedEvent` |
| `release.group.events` | Thông báo bản duyệt và yêu cầu retry của [nhóm](04-release-groups.md) | Chỉ mang ID nhóm, phiên bản và danh sách service. Scheduler phải đọc lại trạng thái nhóm |
| `group.build.events` | Dành cho lệnh nhóm và kết quả build thành công, thất bại | Worker xử lý lệnh build và hủy riêng theo nhóm. Consumer `build.events` từ chối lệnh build hoặc hủy có group. Consumer deployment cũ bỏ qua kết quả nhóm |
| `group.registry.events` | Audit khi push image của nhóm | Có ID job, stage và group. Sự kiện audit không được chuyển trạng thái deployment |

`SourceFetchedEvent` bổ sung `expiresAt` theo hạn lưu archive. Luồng đơn vẫn đọc được sự kiện cũ thiếu trường này. Luồng nhóm cần hạn cụ thể để kiểm tra trước khi duyệt và retry.

`DomainEvent.version` vẫn bằng 1. Với nhóm, `correlationId` là ID nhóm. `aggregateId` là deployment điều phối khi phân tích hoặc deployment con khi build. Phần `group` của lệnh và kết quả gồm `releaseGroupId`, `serviceKey`, `manifestVersion`, `sourceSnapshotId`. Các trường bổ sung được bỏ khỏi JSON khi không có nhóm để giữ phép so sánh JSONB của lệnh cũ. Consumer phiên bản cũ có thể bỏ qua trường lạ, vì vậy cần giữ topic tách biệt trong khi nâng cấp.

## Kiểm tra

Ngày 23/12/2026, `mvn verify` thành công trên 14 mục của reactor với 121 test. Sau khi siết kiểm tra giá trị build args, chạy lại module contracts đạt 24/24 test (thêm 3 ca), đóng gói lại các JAR rồi chạy `BuildPipelineIT` đạt 8/8. Tổng hợp báo cáo Surefire mới nhất theo từng suite có **132 test đạt, 0 lỗi, 0 bỏ qua**.

Trong luồng một ứng dụng, `main` và `node` hoàn tất, `bad` trả `DOCKER_BUILD_FAILED`, `cancel` trả `CANCELLED`, `no-app` trả `UNSUPPORTED_STACK`. Kafka, PostgreSQL, MinIO, BuildKit và registry chạy cục bộ. Phần lấy Git dùng fixture, hạ tầng và rollout vẫn mô phỏng.

- [BuildEventCompatibilityTest](../../shared/event-contracts/src/test/java/com/source2deploy/event/build/BuildEventCompatibilityTest.java) đọc JSON cũ và kiểm tra thông tin nhóm qua một vòng serialize và deserialize.
- [LegacyWorkflowRoutingTest](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/LegacyWorkflowRoutingTest.java) kiểm tra outbox của lệnh phân tích và ngăn kết quả nhóm đi vào workflow đơn.
- [BuildPublishingTest](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPublishingTest.java) dùng PostgreSQL thật trong Testcontainers. Test kết quả nhóm đưa lệnh thẳng vào queue để kiểm tra lưu trữ, phát lại, thành công, lỗi và audit. Chưa kiểm thử luồng nhóm qua Kafka.
- [EventContractBackwardCompatibilityTest](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/EventContractBackwardCompatibilityTest.java) xác nhận listener cũ ghi nhận bản tin gửi nhầm và không chạy phân tích.

Chạy từ gốc repo với JDK 21, Maven 3.9 và Docker.

```powershell
mvn -B -ntp -pl shared/event-contracts test
mvn -B -ntp -pl analyzer-service,deployment-service,build-service -am test "-Dtest=EventContractBackwardCompatibilityTest,LegacyWorkflowRoutingTest,DeploymentWorkflowServiceTest,BuildPublishingTest" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp verify
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true"
```
