# Luồng triển khai qua các service của Source2Deploy

Khi người dùng bấm **Deploy**, `deployment-service` tạo một lần triển khai và điều phối năm bước qua Kafka. Mỗi worker trả kết quả về cho `deployment-service`. Service này lưu kết quả, cập nhật trạng thái và quyết định có gửi lệnh tiếp theo hay dừng.

> **Phạm vi hiện tại** — Hệ thống đã lấy và phân tích mã nguồn. Build và push image mặc định dùng mô phỏng. Chế độ local và ECR dùng BuildKit và xác minh digest. Tạo hạ tầng và rollout ứng dụng vẫn được mô phỏng. Vì vậy, trạng thái `COMPLETED` cho biết luồng xử lý đã hoàn tất. Cần kiểm tra riêng trước khi kết luận ứng dụng đang chạy trên AWS.

Để theo dõi đề xuất triển khai nhiều ứng dụng từ cùng một repository, xem [phân tích 16 vấn đề](microservices-support/README.md) và [kế hoạch từng bước](microservices-support/implementation-plan.md). Các sơ đồ bên dưới mô tả luồng hiện tại cho một ứng dụng.

## 1. Người dùng và các service

Sơ đồ tập trung vào các đường đi chính khi tạo và theo dõi deployment. Mũi tên hai chiều qua Kafka biểu thị lệnh đi và kết quả về.

```mermaid
flowchart TB
    U["Người dùng"] -->|"Đăng nhập"| A["auth-service · 8089"]
    U -->|"HTTP kèm JWT"| G["gateway-service · 8080"]
    G -->|"Hồ sơ và quyền"| A
    G -->|"Quản lý dự án"| P["project-service · 8081"]
    G -->|"Tạo, xem, hủy"| D["deployment-service · 8082"]
    G -->|"Tra cứu nhật ký"| M["monitoring-service · 8088"]
    D <--> K[["Kafka"]]
    K -->|"Ghi nhận sự kiện"| M
    K <--> S["1. source-service · 8090"]
    K <--> N["2. analyzer-service · 8083"]
    K <--> B["3. build-service · 8084"]
    K <--> I["4. infrastructure-service · 8086"]
    K <--> R["5. deploy-service · 8087"]
    S -->|"Clone"| Git["GitHub"]
    S -->|"Ghi snapshot"| Store[("Kho lưu trữ")]
    Store -->|"Đọc snapshot"| N
    style D fill:#1d4ed8,color:#fff
    style K fill:#6d28d9,color:#fff
```

Người dùng chọn dự án và repository trước khi tạo deployment. `project-service` quản lý dự án. Chính request tạo deployment cung cấp `projectId` và `repositoryUrl`. Trong suốt quá trình chạy, `monitoring-service` nghe sự kiện trên cả bảy topic nghiệp vụ để ghi nhật ký.

## 2. Từ yêu cầu triển khai đến URL

Các mũi tên giữa bộ điều phối và worker dưới đây đều đi qua Kafka. Sơ đồ lược bỏ broker để thể hiện thứ tự xử lý. Phản hồi HTTP đầu tiên trả về ngay sau khi tạo deployment.

```mermaid
sequenceDiagram
    actor U as Client
    participant G as Gateway
    participant D as Deployment
    participant S as Source
    participant A as Analyzer
    participant B as Build
    participant I as Infrastructure
    participant R as Deploy
    U->>G: POST /api/v1/deployments
    G->>D: Tạo deployment
    D-->>G: 201 Created và id
    G-->>U: id để theo dõi
    D->>S: SourceFetchRequestedEvent
    S-->>D: SourceFetchedEvent
    D->>A: AnalysisRequestedEvent
    A-->>D: AnalysisCompletedEvent
    Note over B,R: Build tùy theo cấu hình, hạ tầng và rollout mô phỏng
    D->>B: BuildRequestedEvent
    par Hai sự kiện độc lập
        B-->>D: ImagePushedEvent (audit)
    and Kết quả điều phối
        B-->>D: BuildCompletedEvent
    end
    D->>I: InfrastructureRequestedEvent
    I-->>D: InfrastructureReadyEvent
    D->>R: ApplicationDeployRequestedEvent
    R-->>D: ReleaseCompletedEvent
    D->>D: Lưu liveUrl và chuyển sang COMPLETED
    U->>G: GET /api/v1/deployments/{id}
    G->>D: Đọc trạng thái
    D-->>G: Trạng thái và liveUrl
    G-->>U: Kết quả
```

### Dữ liệu chuyển qua từng bước

| Trạng thái | Worker và công việc | Dữ liệu bộ điều phối nhận được |
| --- | --- | --- |
| `FETCHING_SOURCE` | `source-service` lấy mã nguồn theo branch hoặc commit, đóng gói và lưu snapshot. | `sourceSnapshotId`, `commitHash`, `storagePath`, `archiveChecksum` |
| `ANALYZING` | `analyzer-service` đọc snapshot, nhận diện công nghệ và xác định cách build. | `analysisJobId`, `buildTool`, `buildPlan` với thư mục ứng dụng, build context, Dockerfile và cổng đích |
| `BUILDING` | `build-service` nhận đường dẫn snapshot và kế hoạch build. Service này quản lý cả việc publish image. | `buildJobId`, `imageRepository`, `imageTag`, `imageDigest` |
| `PROVISIONING_INFRA` | `infrastructure-service` chuẩn bị thông tin hạ tầng theo môi trường và cổng ứng dụng. | `ecsClusterArn`, `targetGroupArn`, `albDnsName` |
| `DEPLOYING` | `deploy-service` nhận thông tin image, hạ tầng và cấu hình chạy ứng dụng. | `releaseId`, `liveUrl` |

Kafka chuyển **tham chiếu đến snapshot** qua `storagePath`. Analyzer đọc nội dung từ kho lưu trữ. Với build thật, analyzer và build cùng kiểm tra checksum của archive. Build worker tạo image, push vào registry và xác minh digest. Bộ điều phối gửi URI gắn digest sang deploy-service.

Tại bước `ANALYZING`, analyzer [phân loại thành phần](microservices-support/02-discovery.md) trước khi chọn ứng dụng. POM tổng hợp, thư viện, test, migration và công cụ không nhận BuildPlan. Nếu có nhiều ứng dụng hoặc bằng chứng mâu thuẫn, luồng một ứng dụng dừng ở `AMBIGUOUS_PROJECT` trước khi tạo job. Với ứng dụng đã chọn, analyzer [xác định context](microservices-support/03-build-context.md) riêng với thư mục ứng dụng. Ví dụ `build-service` dùng Dockerfile trong thư mục service và context ở gốc snapshot. Luồng [release group](microservices-support/04-release-groups.md) dùng API riêng để lưu bản nháp và duyệt nhiều service từ cùng snapshot. Mỗi service được chọn có một deployment con. Khi duyệt nhóm chỉ build, có thể [chọn mốc để so sánh đầu vào](microservices-support/10-incremental-builds.md). Deployment đối chiếu digest với registry, dùng lại image đủ điều kiện, sau đó chuyển các service còn chờ cho scheduler. [Scheduler build nhóm](microservices-support/05-group-builds.md) cấp job cho fixture local được phép, giữ slot đến khi nhận kết quả chính hoặc hết hạn. [Deployment tổng hợp kết quả nhóm](microservices-support/06-group-results.md) và mặc định dừng ở kết quả build. Khi bật rollout trên máy chủ và trong bản duyệt, nhóm chỉ gửi lệnh hạ tầng chung sau khi tất cả service đã chọn có digest hợp lệ.

Khi sandbox đã chuẩn bị container, [luồng rollout lần đầu](microservices-support/09.1-rollout.md) cho phép `deploy-service` điều phối khởi chạy qua Kafka. `infrastructure-service` quan sát sức khỏe trên Docker Engine đã cấp phát. Nếu một service lỗi, nhóm ngừng khởi chạy. [Khi nâng cấp](microservices-support/09.2-rollout-upgrades.md), worker giữ bản cũ trên mạng riêng và chỉ chuyển HAProxy sau khi bản mới đã đạt điều kiện khởi động. Nếu chuyển thất bại, worker kiểm tra lại digest, readiness và ingress của bản cũ trước khi thu hồi bản mới. API nhóm giữ kết quả build và trả tiến độ riêng trong `data.rollout`.

Chủ nhóm có thể [hủy khi khởi chạy hoặc chuyển ingress và thử lại khi rollback lỗi](microservices-support/09.4-rollout-controls.md). `deployment-service` gửi yêu cầu qua `group.rollout.controls`. `deploy-service` khóa nhóm, kiểm tra trạng thái và gửi quyết định qua `group.rollout.control.results`. Đọc `data.rolloutControls` để tra lệnh và `data.rollout.phase` để xác nhận phục hồi.

[Giám sát runtime](microservices-support/09.3-runtime-monitoring.md) tiếp tục lấy mẫu trên Engine đã cấp phát. `infrastructure-service` gửi số liệu và log đã phân loại lên `group.runtime.samples`. `monitoring-service` đọc quyết định rollout và gửi cảnh báo lên `group.runtime.alerts`. `deployment-service` đối chiếu lệnh và quyền của người dùng trước khi trả số liệu, lịch sử digest và cảnh báo qua `GET /api/v1/release-groups/{id}/runtime`.

Xem [cách vận hành và kiểm thử build-service](build-service/README.md) để theo dõi cách xử lý snapshot, BuildPlan, image và sự kiện khi gửi lại lệnh.

## 3. Tra cứu sự kiện Kafka

| Topic | Lệnh | Kết quả thành công | Kết quả lỗi |
| --- | --- | --- | --- |
| `source.events` | `SourceFetchRequestedEvent` | `SourceFetchedEvent` | `SourceFetchFailedEvent` |
| `manifest.analysis.events` | `ManifestAnalysisRequestedEvent` | `ManifestProposedEvent` | `ManifestAnalysisFailedEvent` |
| `analysis.events` | `AnalysisRequestedEvent` | `AnalysisCompletedEvent` | `AnalysisFailedEvent` |
| `group.build.events` | `BuildRequestedEvent`, `BuildCancelRequestedEvent` | `BuildCompletedEvent` | `BuildFailedEvent` |
| `group.registry.events` | Audit image của nhóm | `ImagePushedEvent` | Không chuyển trạng thái |
| `build.events` | `BuildRequestedEvent` | `BuildCompletedEvent` | `BuildFailedEvent` |
| `infrastructure.events` | `InfrastructureRequestedEvent` | `InfrastructureReadyEvent` | `InfrastructureFailedEvent` |
| `deploy.events` | `ApplicationDeployRequestedEvent` | `ReleaseCompletedEvent` | `ReleaseFailedEvent` |

- **Vòng đời deployment** — Bộ điều phối phát `DeploymentStartedEvent`, `DeploymentCompletedEvent` hoặc `DeploymentFailedEvent` trên `deployment.events`.
- **Registry** — `ImagePushedEvent` trên `registry.events` chỉ phục vụ ghi nhận. Nếu deployment vẫn ở `BUILDING` sau sự kiện này, hãy tìm `BuildCompletedEvent` trên `build.events`. Đây là tín hiệu để tạo `InfrastructureRequestedEvent`.

## 4. Trạng thái, lỗi và hủy

```mermaid
stateDiagram-v2
    [*] --> FETCHING_SOURCE
    FETCHING_SOURCE --> ANALYZING
    ANALYZING --> BUILDING
    BUILDING --> PROVISIONING_INFRA
    PROVISIONING_INFRA --> DEPLOYING
    DEPLOYING --> COMPLETED
    FETCHING_SOURCE --> FAILED
    ANALYZING --> FAILED
    BUILDING --> FAILED
    PROVISIONING_INFRA --> FAILED
    DEPLOYING --> FAILED
    COMPLETED --> [*]
    FAILED --> [*]
```

- **Lỗi hoặc hết hạn** — Khi nhận lỗi hợp lệ hoặc phát hiện bước hiện tại quá hạn, bộ điều phối đóng bước đó, đánh dấu deployment `FAILED` và dừng gửi lệnh mới.
- **Hủy deployment đơn trước khi rollout** — Nếu lệnh chưa được chuyển đi, deployment có thể chuyển thẳng sang `CANCELLED`. Nếu worker đang xử lý, trạng thái chuyển sang `CANCEL_REQUESTED` rồi sang `CANCELLED` khi bộ điều phối nhận kết quả. Từ `DEPLOYING`, hệ thống từ chối yêu cầu hủy.
- **Nhận diện yêu cầu đã hủy** — Khi xác nhận hủy, bộ điều phối phát `DeploymentFailedEvent` với bước `CANCELLED`. Dùng trạng thái deployment để phân biệt hủy với lỗi thực thi.
- **Sự kiện trùng hoặc đến muộn** — Bộ điều phối lưu lệnh chờ gửi trong outbox, dùng inbox để nhận diện `eventId` đã xử lý và đối chiếu `stageExecutionId` khi có để tránh chuyển bước theo kết quả cũ.

## 5. Theo dõi một lần triển khai

| API qua gateway | Cách sử dụng |
| --- | --- |
| `POST /api/v1/deployments` | Gửi `projectId` và `repositoryUrl`. Có thể chỉ định `branch`, `commitHash`, `environment` và `environmentVariables`. Lưu trường `id` trong kết quả. |
| `GET /api/v1/deployments/{id}` | Xem trạng thái tổng, `liveUrl` hoặc `errorCode` và `errorMessage`. |
| `GET /api/v1/deployments/{id}/stages` | Xác định bước đang chạy, bước đã hoàn thành hoặc nơi xảy ra lỗi. |
| `POST /api/v1/deployments/{id}/cancel` | Yêu cầu hủy và kiểm tra lại trạng thái cho đến khi kết thúc. |

Khi gửi lại cùng yêu cầu tạo deployment, dùng lại header `Idempotency-Key` và giữ nguyên nội dung. Lần tạo mới trả HTTP `201`, lần dùng lại kết quả trả `200`. Hệ thống từ chối dùng cùng khóa với nội dung khác.

Nếu một bước chạy quá lâu, lấy `id` từ API và tìm `deploymentId` tương ứng trong sự kiện Kafka. Đối chiếu lệnh và kết quả trên topic của bước đó, sau đó kiểm tra `stageExecutionId` để xác định kết quả có thuộc lần chạy hiện tại hay không.

## Tham chiếu mã nguồn

- [Route của gateway](../gateway-service/src/main/resources/application.yml) và [API deployment](../deployment-service/src/main/java/com/source2deploy/deploymentservice/presentation/controller/DeploymentController.java)
- [Tạo và hủy deployment](../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/DeploymentApplicationService.java) và [xử lý kết quả từ worker](../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/DeploymentWorkflowService.java)
- [Quy tắc chuyển trạng thái](../deployment-service/src/main/java/com/source2deploy/deploymentservice/domain/model/Deployment.java) và [định nghĩa topic, payload](../shared/event-contracts/src/main/java/com/source2deploy/event/)
