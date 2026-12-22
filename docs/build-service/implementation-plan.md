# Build service — phân tích hiện trạng và kế hoạch triển khai

> Tài liệu này ghi lại phân tích **trước khi triển khai**. Xem [hướng dẫn vận hành và kiểm thử hiện tại](README.md) để biết tính năng đã có và giới hạn còn lại.

Đối chiếu mã nguồn tại `9dcb480` ngày 22/12/2026. Xem [luồng toàn hệ thống](../deployment-flow.md) để đặt bước build vào quy trình triển khai.

`build-service` đã nhận lệnh, ghi PostgreSQL và phát kết quả Kafka. Nó chưa đọc snapshot, chạy Dockerfile hay push image lên registry. Ở phiên bản này, `SUCCESS` cho biết đã lưu kết quả mô phỏng. Khi chạy thật, chỉ được báo thành công sau khi xác minh image trong registry và lưu kết quả có thể phát lại.

**Ưu tiên đầu tiên** là thống nhất cách định danh job và image với `deployment-service` và `deploy-service`, rồi tách tiếp nhận lệnh khỏi thực thi. Nếu chỉ thay lời gọi mô phỏng bằng Docker build, việc gửi lặp có thể gây build lại và rollout vẫn có thể dùng sai image.

## 1. Luồng hiện tại

```mermaid
sequenceDiagram
    participant D as deployment-service
    participant C as BuildRequestedConsumer
    participant B as BuildApplicationService
    participant R as RegistryApplicationService
    participant P as build_db
    participant K as Kafka
    D->>K: BuildRequestedEvent
    K->>C: build.events
    C->>B: triggerBuild với 7 tham số
    B->>P: Tìm job theo buildJobId
    alt Chưa có job
        B->>B: QUEUED → BUILDING
        B->>R: recordImage
        R->>P: Tìm hoặc lưu image mô phỏng
        B->>P: Lưu job SUCCESS
    else Đã có job
        P-->>B: Trả job đã lưu
    end
    Note over B,P: Kết thúc transaction
    B->>R: Đọc image theo cùng ID
    B->>K: ImagePushedEvent trên registry.events
    B->>K: BuildCompletedEvent trên build.events
    K-->>D: BuildCompletedEvent
    D->>D: Mở PROVISIONING_INFRA
```

1. [DeploymentWorkflowService](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/DeploymentWorkflowService.java) nhận kết quả phân tích, mở stage build, sinh `buildJobId` và dùng chính ID này làm ID lệnh trong outbox. Kafka key là `deploymentId`. Trường `buildJobId` trên [Deployment](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/domain/model/Deployment.java) chỉ được gán khi nhận kết quả thành công. Vì vậy, trong lúc build, client có thể chưa biết ID để tra cứu job.
2. [BuildRequestedConsumer](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/messaging/consumer/BuildRequestedConsumer.java) thuộc `build-service-group`, lọc theo tên event và payload khác null. Consumer ưu tiên `buildPlan.dockerfilePath` khi có plan. Nó truyền xuống ID job, deployment, stage, project, commit, Dockerfile và build tool.
3. [BuildApplicationService](../../build-service/src/main/java/com/source2deploy/buildservice/application/service/BuildApplicationService.java) tìm theo ID, sinh UUID mới nếu ID rỗng. Job mới đi qua `QUEUED → BUILDING → SUCCESS` trong bộ nhớ. Lần lưu đầu đã là `SUCCESS`, nên API không quan sát được hai trạng thái trung gian. Thời lượng luôn là 12.500 ms.
4. [RegistryApplicationService](../../build-service/src/main/java/com/source2deploy/buildservice/application/service/RegistryApplicationService.java) dùng chung ID job cho image, tạo repository `source2deploy/<projectId>` theo thông tin bên build truyền vào, tag là 7 ký tự đầu của commit hoặc `latest`. Digest là `simulated:<id>`, kích thước 145.000.000 byte và URL dùng tài khoản AWS mẫu. Job và image được ghi chung transaction ở luồng chính.
5. Sau commit, [publisher registry](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/messaging/producer/KafkaRegistryEventPublisher.java) và publisher build cũ lần lượt gọi `send(...).join()`. Thứ tự gửi không bảo đảm thứ tự nhận giữa hai topic. Deployment chỉ ghi nhận `ImagePushedEvent` cho audit. **Chỉ `BuildCompletedEvent` mở bước hạ tầng.**

Ngoài luồng này, [ImagePushRequestedConsumer](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/messaging/consumer/ImagePushRequestedConsumer.java) vẫn nghe `registry.events` với group `registry-service-group`. Nó dùng `eventId` làm ID image, gọi `pushImage` và chỉ phát `ImagePushedEvent`. Không tìm thấy nơi phát `ImagePushRequestedEvent` trong mã Java của repo. Cần kiểm tra client ngoài repo trước khi bỏ đường cũ. Không thêm lệnh push thứ hai vào luồng chính.

## 2. Kết quả kiểm chứng

### Bộ test có sẵn

Chạy từ thư mục gốc bằng JDK 21, Maven 3.9.9 và Docker cho Testcontainers.

```powershell
mvn -B -ntp -pl build-service,analyzer-service,deployment-service,deploy-service -am test
```

Maven báo `BUILD SUCCESS` với 37 test đạt, 0 bỏ qua. Trong đó service-base có 9, deployment 9, analyzer 15, build 3 và deploy 1. Surefire phải kết thúc JVM của deployment sau 30 giây chờ shutdown. Đây là vấn đề khi đóng tiến trình, các assertion của module đều đạt.

| Test trong build | Đã chứng minh | Chưa bao phủ |
| --- | --- | --- |
| [BuildTest](../../build-service/src/test/java/com/source2deploy/buildservice/BuildTest.java) | Đường thành công của domain | Chuyển trạng thái sai, lỗi và timeout |
| [RegistryTest](../../build-service/src/test/java/com/source2deploy/buildservice/RegistryTest.java) | Khởi tạo metadata image | Push, xác minh digest hoặc xử lý trùng tag |
| [BuildPublishingTest](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPublishingTest.java) | PostgreSQL thật qua Testcontainers, mock publisher đầu tiên lỗi, gọi lại cùng ID dùng được dữ liệu đã commit | Kafka thật, mất tiến trình, lỗi ở publisher thứ hai, hai worker tranh job |

### Sáu thử nghiệm bổ sung

Thử bằng chương trình Java tạm ngoài repo. Chạy consumer hoặc application service và các publisher thật, thay repository bằng bộ nhớ, transaction bằng callback trực tiếp và `KafkaTemplate` bằng mock ghi lại envelope. Đây là phép kiểm tra logic, không đo concurrency, commit offset hay hành vi broker thật. Bảng dưới có thể dùng làm đầu bài cho regression test.

| Đầu vào | Kết quả quan sát | Hành vi cần có khi build thật |
| --- | --- | --- |
| Plan `GENERATED_CONFIG` có cấu hình, thiếu `storagePath` | `SUCCESS`, log `Simulated build (maven, null)` | Từ chối khi thiếu snapshot. Dockerfile null hợp lệ trong mode này |
| Gửi cùng envelope, cùng `buildJobId` hai lần liên tiếp | 1 job, 1 image, 4 sự kiện với 4 `eventId` khác nhau | Một kết quả logic. Nếu cần phát lại, giữ nguyên ID từng sự kiện |
| Gọi lại cùng ID nhưng đổi deployment, project, stage và commit | Kết quả ghép deployment và project cũ với stage và tên repository mới | Cách ly lệnh xung đột, giữ nguyên kết quả gốc |
| Gửi hai lần cùng envelope thiếu `buildJobId` | Tạo 2 job | Từ chối hoặc ánh xạ tương thích có ID ổn định |
| Tạo sẵn job `FAILED` còn image rồi gửi lại | Phát `BuildCompletedEvent` | Chỉ phát lại kết quả lỗi. Đây là trạng thái dựng để kiểm tra nhánh replay |
| Cho publisher build ném lỗi sau khi gửi audit | `ImagePushedEvent` đã gửi, exception thoát ra ngoài | Kết quả chính còn chờ gửi độc lập và có thể khôi phục |

## 3. Ba điểm phải thống nhất giữa các service

### 3.1. Build đúng snapshot đã phân tích

[Source](../../source-service/src/main/java/com/source2deploy/sourceservice/infrastructure/storage/S3ArtifactStorageAdapter.java) lưu `.tar.gz` tại `s3://<bucket>/projects/<projectId>/sources/<sourceSnapshotId>.tar.gz` và tính SHA-256 trên archive nén. [SourceFetchedEvent](../../shared/event-contracts/src/main/java/com/source2deploy/event/source/SourceFetchedEvent.java) có `archiveChecksum` và `sizeBytes`. [BuildRequestedEvent](../../shared/event-contracts/src/main/java/com/source2deploy/event/build/BuildRequestedEvent.java) có `sourceSnapshotId`, `storagePath` và `commitHash` nhưng thiếu checksum và kích thước. Consumer hiện bỏ cả đường dẫn lẫn ID snapshot khi gọi service.

Đề xuất chuyển checksum và kích thước từ source qua deployment, lưu cùng snapshot và chuyển tiếp tới analyzer lẫn build. Nếu cần đảm bảo cả hai đọc cùng nội dung, cả hai phải kiểm tra checksum trước khi sử dụng. Khi nâng cấp, cho phép đọc JSON cũ nhưng quy định riêng lệnh nào đủ điều kiện chạy thật. Không clone lại branch vì branch có thể đã trỏ sang commit khác.

Tái sử dụng quy tắc của [S3SourceArtifactReader](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/infrastructure/storage/S3SourceArtifactReader.java) và [TarGzSafeExtractor](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/infrastructure/storage/TarGzSafeExtractor.java). Đối chiếu bucket, project, snapshot và key. Giới hạn số file, dung lượng nén và giải nén, từ chối đường dẫn thoát workspace, liên kết và file đặc biệt. Mỗi lần chạy có thư mục riêng, dọn khi kết thúc và thu hồi thư mục tồn sau crash.

### 3.2. Hiểu đúng BuildPlan v1

[ProjectAnalysisEngine](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/ProjectAnalysisEngine.java) đặt `buildContext` bằng `appRoot` cho cả hai mode. [BuildPlanDto](../../shared/event-contracts/src/main/java/com/source2deploy/event/analysis/BuildPlanDto.java) có version riêng với version của envelope. Kiểm tra version, mode, snapshot trùng lệnh, thư mục thực sự tồn tại, port 1–65535 và tính nhất quán giữa các trường trước khi cấp worker.

| Loại kế hoạch | Cách xử lý đề xuất | Ca cần kiểm chứng |
| --- | --- | --- |
| `EXISTING_DOCKERFILE` | Dùng file đã chọn và context tương ứng. [DockerfileInspector](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/DockerfileInspector.java) trả đường dẫn tính từ gốc repo | Nếu context là `api` và file là `api/docker/Dockerfile`, resolve cả hai từ gốc snapshot. Ghép thêm `api` sẽ sai |
| `GENERATED_CONFIG` | Dùng [BuildConfigurationDto](../../shared/event-contracts/src/main/java/com/source2deploy/event/analysis/BuildConfigurationDto.java), kiểm tra base image, build/run command, args và port. Chọn template đã hỗ trợ | [JavaProjectDetector](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/JavaProjectDetector.java) trả JRE làm base và lệnh Maven/Gradle. Dùng stage JDK có công cụ build, chọn đúng JAR rồi copy sang JRE |
| Legacy thiếu plan | Chỉ chuyển đổi khi có snapshot xác định được và Dockerfile hợp lệ. Ghi nhận số lệnh cũ để loại dần | Lệnh cũ chỉ có repo và branch phải trả lỗi rõ ràng nếu không thể tái tạo snapshot |

Với Node và Python, kiểm thử theo package manager, lockfile và lệnh start do detector tạo. Lệnh/args từ plan là dữ liệu đầu vào. Không nối chúng thành lệnh shell chạy trên máy chủ API. Nếu template chưa hỗ trợ loại ứng dụng, trả mã lỗi cụ thể trước khi chạy.

### 3.3. Deploy đúng image đã push

Ví dụ với commit `abc123456` và repository viết tắt là `source2deploy/P`.

| Nơi lưu hoặc sử dụng | Giá trị hiện tại |
| --- | --- |
| `container_images.image_tag` | `abc1234` |
| `container_images.full_image_url` | `123456789012.dkr.ecr.us-east-1.amazonaws.com/source2deploy/P:abc1234` |
| `build_jobs.image_tag` và `BuildCompletedEvent.imageTag` | `source2deploy/P:abc1234` |
| `ApplicationDeployRequestedEvent.imageUrl` | Lấy trực tiếp `deployment.imageTag`, dự phòng `app-image:latest` |
| [Consumer của deploy](../../deploy-service/src/main/java/com/source2deploy/deployservice/infrastructure/messaging/consumer/InfrastructureReadyConsumer.java) | Chuyển tiếp `imageUrl`, bỏ qua `imageDigest` |

Chỉ sửa `fullImageUrl` ở registry sẽ không đổi URL mà deploy nhận. Chỉ rút gọn `imageTag` thành tag thuần sẽ làm deploy nhận mỗi `abc1234`. [Test workflow](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/DeploymentWorkflowServiceTest.java) còn kiểm tra định dạng cũ. Cột `deployment.image_tag` giới hạn 100 ký tự, nên không nhét URI đầy đủ vào cột này.

**Quy ước đề xuất cho luồng thật**

- `imageRepository` chứa registry host và đường dẫn repository, `imageTag` là tag thuần có ID job, `imageDigest` là digest manifest hoặc index do registry xác nhận. Lưu riêng thông tin mô phỏng để không thể chuyển sang rollout thật.
- Tạo `imageUrl = <registry>/<repository>@sha256:<digest-hex>` khi gửi lệnh deploy. [Amazon ECS hỗ trợ tham chiếu bằng digest](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task_definition_parameters.html). Deploy kiểm tra URL khớp digest và registry cho phép. Nếu thiếu thông tin thì dừng, tránh dùng `latest`.
- Nâng consumer và bộ đọc dữ liệu cũ trước, sau đó đổi producer. Dùng trường mới hoặc version rõ ràng để phân biệt định dạng. Duy trì test legacy và bổ sung test từ payload build đến tham số rollout.
- Repository đích phải có sẵn trước bước build. Nếu Terraform của từng deployment mới tạo ECR thì thứ tự hiện tại sẽ bị kẹt. Đề xuất tạo repository khi thiết lập project hoặc môi trường nền, giới hạn worker ở quyền push cần thiết.

## 4. Xử lý lặp, mất kết nối và khôi phục

### Điều gì có thể xảy ra với code hiện tại?

- **Nếu tiến trình dừng sau khi ghi DB nhưng trước khi gửi Kafka**, job đã `SUCCESS` nhưng deployment vẫn `BUILDING`. Việc gọi lại với cùng ID có thể cứu được kết quả. Chưa có tác vụ độc lập tìm và phát lại các kết quả thiếu.
- **Khi gửi sự kiện audit thất bại**, lỗi từ publisher đầu ngăn ứng dụng gọi publisher thứ hai. Không nên để việc báo cáo phụ quyết định tiến độ deployment.
- **Khi gửi lại**, [DomainEvent.of](../../shared/event-contracts/src/main/java/com/source2deploy/event/DomainEvent.java) sinh UUID và timestamp mới mỗi lần. Cấu hình producer idempotence trong [application.yml](../../build-service/src/main/resources/application.yml) không gộp những envelope do ứng dụng tạo lại. Deployment có thêm kiểm tra trạng thái và stage nên bốn event quan sát được không đồng nghĩa hai lần provision.
- **Khi hai worker cùng nhận job mới**, `findById` rồi mới tạo không phải thao tác giành quyền nguyên tử. Khóa chính bảo vệ tính duy nhất của hàng DB. Nếu chèn build thật vào giữa, hai worker vẫn có thể cùng thực thi trước khi một giao dịch ghi thất bại. Đây là rủi ro suy ra từ code, chưa đo với hai tiến trình.
- **Khi build lỗi**, [BuildJob](../../build-service/src/main/java/com/source2deploy/buildservice/domain/model/BuildJob.java) có `fail` và publisher có `publishBuildFailed`, nhưng đường xử lý hiện tại không gọi chúng. Không có kết quả hợp lệ thì bước có thể phải đợi timeout. Không chuyển lỗi phát Kafka sau commit thành lỗi build.

### Luồng đề xuất

```mermaid
flowchart TD
    A["BuildRequestedEvent"] --> V{"ID và nội dung"}
    V -->|"Trùng khớp"| R["Giữ job cũ, kiểm tra outbox"]
    V -->|"Xung đột"| X["Cách ly lệnh và cảnh báo"]
    V -->|"Mới"| Q["Lưu QUEUED rồi xác nhận Kafka"]
    Q --> W["Worker nhận quyền xử lý có thời hạn"]
    W --> S["Tải và xác minh snapshot"]
    S --> B["Build trong môi trường riêng"]
    B --> P["Push và xác minh digest"]
    P --> T["Ghi SUCCESS, image và outbox"]
    S -->|"Lỗi cuối"| F["Ghi FAILED và outbox"]
    B -->|"Lỗi cuối"| F
    P -->|"Lỗi cuối"| F
    T --> O["Publisher đọc outbox"]
    F --> O
    O --> E["BuildCompletedEvent hoặc BuildFailedEvent"]
    O -->|"Chỉ khi thành công"| I["ImagePushedEvent"]
```

**Giao dịch tiếp nhận.** Kiểm tra envelope và nội dung lệnh. Dùng khóa chính `buildJobId` cùng dấu vết nội dung chuẩn hóa gồm deployment, project, stage, snapshot, checksum, commit, đường dẫn và plan. Chèn job nguyên tử. Nếu trùng khóa, so sánh nội dung và chỉ dùng kết quả đã lưu. Một ID trùng mà nội dung khác phải được cách ly, tránh làm hỏng job gốc. Chỉ xác nhận lệnh sau khi lưu bền vững. Lệnh hỏng đến mức không xác định được deployment hoặc stage cần chuyển sang hàng đợi lỗi và cảnh báo.

**Thực thi.** Worker lấy việc bằng transaction ngắn có điều kiện, ghi `claimToken`, `leaseUntil` và số lần thử. Gia hạn khi chạy, kiểm tra token và trạng thái khi ghi kết quả. Không giữ transaction trong lúc tải, build hay push. Worker mất quyền phải dừng. Token trong DB chỉ ngăn ghi DB muộn, nên vẫn cần quy tắc riêng cho registry.

**Khôi phục sau push.** Dùng tag riêng cho mỗi job hoặc lần thử và lưu ý định push trước khi gọi registry. Nếu mất kết nối sau push, tra lại repository, tag và digest, đối chiếu với artifact và nguồn gốc đã ghi trước khi kết luận. Với [tag ECR bất biến](https://docs.aws.amazon.com/AmazonECR/latest/userguide/image-tag-mutability.html), push lại tag đã tồn tại có thể bị từ chối. Nếu không chứng minh được image thuộc job, dừng và báo xung đột. Không coi việc tag đã tồn tại là thành công.

**Giao dịch hoàn tất.** Khi thành công, lưu metadata image, trạng thái job và hai bản ghi outbox trong cùng transaction. Khi thất bại, lưu trạng thái, mã lỗi và một bản ghi `BuildFailedEvent`. Mỗi bản ghi giữ cố định ID, thời gian và payload. Ràng buộc tối đa một kết quả cuối cho mỗi job, kể cả giữa success và failure. Publisher retry từng bản ghi độc lập. Nếu chết sau khi gửi nhưng trước khi đánh dấu đã gửi, lần phát tiếp theo phải giữ nguyên ID. Tham khảo [DeploymentOutboxPublisher](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/messaging/producer/DeploymentOutboxPublisher.java).

### Thời hạn, hủy và phân loại lỗi

[Deployment](../../deployment-service/src/main/resources/application.yml) đặt mặc định 15 phút mỗi stage, quét 30 giây một lần. [Source](../../source-service/src/main/resources/application.yml) đặt TTL snapshot mặc định 24 giờ. `BuildRequestedEvent` có `requestedAt` nhưng không có deadline. Build chưa nghe lệnh hủy. Do đó, người dùng yêu cầu hủy deployment chưa đồng nghĩa worker dừng tiêu thụ tài nguyên.

- Chuyển tiếp deadline thực tế. Tính cả thời gian nằm trong hàng đợi, tải, build, push, retry và khoảng dành cho phát kết quả. Không bắt đầu lần thử mới khi đã hết ngân sách.
- Nếu cần dừng worker, thêm lệnh hủy theo job và stage, xử lý cả trường hợp hủy đến trước lệnh build. Đồng bộ xác nhận hủy với deployment. Trong `processEvent`, nhánh `CANCEL_REQUESTED` hiện chạy trước kiểm tra stage cũ trên đường thành công. Bổ sung test kết quả đến muộn của stage trước trong lúc hủy.
- Giữ nguyên `stageExecutionId` khi retry nội bộ. Khi orchestrator mở lần chạy mới, cấp stage và job mới. Tránh dùng job cũ với stage mới.

| Loại lỗi | Xử lý đề xuất |
| --- | --- |
| Plan sai, thiếu file, sai checksum, snapshot hết hạn | Dừng với mã lỗi có thể hành động, ví dụ `BUILD_PLAN_INVALID` hoặc `SNAPSHOT_CHECKSUM_MISMATCH` |
| Kho lưu trữ tạm lỗi, registry bận, mất kết nối | Retry có giới hạn, tăng khoảng chờ và thêm độ lệch ngẫu nhiên. Đối chiếu registry nếu chưa rõ push thành công hay chưa |
| Lệnh build lỗi xác định được, vượt tài nguyên hoặc quá deadline | Dừng runner, dọn workspace, lưu lý do đã lọc và phát lỗi cho đúng stage |
| Lỗi publish sau khi lưu kết quả | Retry outbox và cảnh báo theo tuổi bản ghi, giữ nguyên kết quả đã xác minh |

## 5. Dữ liệu, vận hành và API

### Lưu trữ

[V1](../../build-service/src/main/resources/db/migration/V1__init_build.sql) và [V2](../../build-service/src/main/resources/db/migration/V2__container_images.sql) đã có job, image, digest, timestamp, version và index theo deployment. Hai bảng ngầm dùng chung ID trên đường build chính. Chưa có ràng buộc liên kết job với image. Đề xuất migration mới, giữ khả năng đọc dữ liệu cũ.

| Phần | Thông tin cần thêm | Mục đích |
| --- | --- | --- |
| `build_jobs` | Stage, snapshot, checksum, commit, storage path, plan và version, dấu vết lệnh, chế độ mô phỏng/thật | Tiếp tục job sau restart và kiểm tra trùng |
| Quyền thực thi | Thời điểm bắt đầu/kết thúc, deadline, lần thử, token, hạn giữ quyền, thời điểm retry, mã lỗi | Tìm việc chờ, thu hồi job quá hạn và đo thời gian thực |
| `container_images` | Quan hệ tới build job, repository URI, tag, digest, thời điểm xác minh | Phân biệt image của job với bản ghi từ consumer registry cũ |
| `build_outbox` | ID sự kiện, job, loại kết quả, topic, key, payload, trạng thái, lịch retry | Phục hồi khi broker lỗi và chống phát lại với ID mới |

Lập index theo trạng thái và thời điểm có thể nhận việc. Với nhiều lần build của một deployment, các hàm `findByDeploymentId` đang trả `Optional` cần chuyển thành truy vấn có thứ tự hoặc danh sách phân trang. Không khóa duy nhất trên `deployment_id` nếu hỗ trợ nhiều lần chạy.

### Môi trường chạy và log

[Dockerfile](../../build-service/Dockerfile) đóng gói chính ứng dụng Spring Boot. [Compose](../../docker-compose.yml) hiện chưa cấp cấu hình S3, registry hay builder cho build-service. Phương án đề xuất là dùng worker kết nối [BuildKit từ xa qua TLS](https://docs.docker.com/build/builders/drivers/remote/), tách tác vụ chạy mã nguồn khỏi API. Không gắn Docker socket của host vào API. Giới hạn CPU, RAM, dung lượng, thời gian, số job đồng thời và truy cập mạng. Tách cache theo phạm vi tin cậy và tách quyền tải snapshot với quyền publish.

- Chọn cấu hình mô phỏng hoặc thật một cách tường minh. Môi trường thật thiếu cấu hình phải báo lỗi, không tự chuyển sang mô phỏng.
- Không truyền khóa S3, ECR, token Git hay biến môi trường runtime vào context hoặc log. Nếu cần xác thực tải dependency, áp dụng [build secrets](https://docs.docker.com/build/building/secrets/) theo phạm vi job.
- Publisher lỗi đang gán toàn bộ `job.getBuildLogs()` vào `buildLogSnippet`. Khi có log thật, lọc bí mật và giới hạn kích thước trước khi ghi DB hoặc phát event. Lưu log dài ở kho riêng có thời hạn, phân quyền và phân trang.
- Theo dõi độ dài hàng đợi, tuổi job lâu nhất, thời gian từng bước, số lần mất quyền xử lý, số job hết hạn và tuổi outbox. Đưa ID vào log có cấu trúc để truy vết.

### HTTP và khả năng quan sát

[BuildJobController](../../build-service/src/main/java/com/source2deploy/buildservice/presentation/controller/BuildJobController.java) và [RegistryController](../../build-service/src/main/java/com/source2deploy/buildservice/presentation/controller/RegistryController.java) cung cấp `GET /api/v1/builds/{id}` và `GET /api/v1/registry/images/{id}`. Luồng khởi tạo build đi qua Kafka. Gateway đã khai báo `/ws/builds/**`, nhưng trong module chưa có handler WebSocket.

- Hai endpoint trả domain trực tiếp, gồm cả log và version. Service ném `IllegalArgumentException` khi không tìm thấy, [handler dùng chung](../../shared/service-base/src/main/java/com/source2deploy/common/exception/BaseGlobalExceptionHandler.java) ánh xạ thành 400. Đề xuất trả 404 cho UUID hợp lệ không tồn tại, 400 cho định dạng sai. Chuyển sang DTO và [chuẩn i18n vi/en](../i18n-and-response-standard.md) có kế hoạch tương thích client.
- [ApiPermissions](../../shared/resource-security/src/main/java/com/source2deploy/security/ApiPermissions.java) yêu cầu `deployment:read`. Chưa thấy bước kiểm tra thành viên project trong hai hàm lấy dữ liệu theo ID. Kiểm thử quyền theo project trước khi cho đọc log thật.
- Gán `buildJobId` vào deployment ngay lúc tạo lệnh để UI tra cứu được cả job đang chạy và job lỗi. Phân biệt khoảng thời gian lệnh còn ở outbox với trường hợp job không tồn tại.

## 6. Thứ tự triển khai đề xuất

| PR | Phạm vi | Điều kiện nghiệm thu |
| --- | --- | --- |
| 1. Hợp đồng và nhận lệnh | Giữ đủ plan, chuyển checksum và deadline, lưu job sớm, kiểm tra trùng, quy ước image và cập nhật consumer tương thích | Hai lệnh trùng có một job. Cùng ID khác nội dung bị cách ly. Đọc được JSON cũ. Truy được job trước khi build xong |
| 2. Worker và outbox | Claim, timeout, lỗi, hủy, lưu kết quả và phát lại với adapter mô phỏng | Hai worker tranh job chỉ một bên ghi kết quả. Dừng tiến trình sau commit rồi khởi động lại vẫn phát được đúng ID. Lỗi audit không chặn kết quả chính |
| 3. Snapshot và build thật | MinIO, kiểm tra archive, worker cô lập, Dockerfile có sẵn, registry thử nghiệm | Build được ứng dụng mẫu trong thư mục con. Sai checksum hoặc context bị từ chối. Dọn sạch workspace sau lỗi |
| 4. Generated config | Template Java, Node, Python theo từng nhóm có test | Từng fixture build và chạy được, đáp ứng ở port đã khai báo. Mode chưa hỗ trợ trả lỗi rõ ràng |
| 5. ECR và rollout | Registry thật, đối chiếu digest, chuyển URI xuyên deployment đến deploy, log và phân quyền | Push xong mất kết nối vẫn khôi phục đúng artifact. Digest trong lệnh deploy trùng registry. Job lỗi không tạo lệnh hạ tầng |

Để **nghiệm thu hai PR đầu tiên**, chạy thử với PostgreSQL, Kafka và runner mô phỏng có thể chủ động gây lỗi. Đo số job, số lần runner thực thi, ID sự kiện và số lệnh `InfrastructureRequestedEvent`. Thành công phải tạo đúng một lệnh hạ tầng, thất bại hoặc hủy ở bước build phải tạo 0 lệnh hạ tầng. Sau đó mới dùng runner thật để kiểm chứng đường đi của snapshot và image.
