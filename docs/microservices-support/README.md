# Triển khai nhiều service từ một repository

**Trạng thái** · Đã hoàn thành các bước 0–7.1 trên môi trường local và 8–9.4 trên sandbox Docker. Bước 10 đã hoàn thành phần [build theo thay đổi](10-incremental-builds.md) cho nhóm chỉ build. Phân tích ban đầu dựa trên commit `6e4b4f8` ngày 22/12/2026. Xem [kế hoạch triển khai và kiểm thử](implementation-plan.md) và [luồng đang chạy](../deployment-flow.md).

Source2Deploy có hai luồng. `/api/v1/deployments` chạy pipeline của một ứng dụng. `/api/v1/release-groups` lấy một snapshot, phân tích nhiều ứng dụng và dừng để người dùng chọn service. Sau khi duyệt, mỗi service đã chọn có một deployment con. Khi bật cho fixture đã kiểm soát, scheduler phát job theo giới hạn và lưu digest của từng service.

**Mục tiêu đầu tiên** là dùng chính Source2Deploy làm đầu vào. Từ một snapshot, hệ thống phải phân biệt 10 service với 3 thư viện, cho phép chọn tập con, build từng service và đối chiếu từng digest với registry. Một nhóm chỉ được chuyển sang triển khai khi đạt chính sách phát hành. Việc xác nhận ứng dụng hoạt động trên môi trường đích có tiêu chí riêng.

## Tổng quan theo bước triển khai

| Bước | Phần việc và tài liệu | Mốc liên quan | Trạng thái | Kết quả cần kiểm chứng |
|---|---|---|---|---|
| [0](implementation-plan.md#step-0) | [Bộ mẫu kiểm chứng monorepo](00-baseline.md) | — | Hoàn thành | Phân biệt lỗi nhận diện, sai context và lỗi Dockerfile |
| [1](implementation-plan.md#step-1) | [Hợp đồng manifest và sự kiện nhóm](01-contracts.md) | 0 | Hoàn thành | Đọc được payload cũ và manifest mới |
| [2](implementation-plan.md#step-2) | [Phân loại thành phần trong snapshot](02-discovery.md) | 1 | Hoàn thành | Nhận diện 10 service và 3 thư viện |
| [3](implementation-plan.md#step-3) | [Build context và phụ thuộc](03-build-context.md) | 2 | Hoàn thành | Kiểm tra context, module nguồn và phụ thuộc của từng service |
| [4](implementation-plan.md#step-4) | [Tạo nhóm và duyệt manifest](04-release-groups.md) | 1, 3 | Hoàn thành | Duyệt một lần, tạo một deployment con cho mỗi service đã chọn |
| [5](implementation-plan.md#step-5) | [Lập lịch và build từng service](05-group-builds.md) | 4 | Hoàn thành trên mẫu local | Giới hạn số job chạy đồng thời và trả digest đúng service |
| [6](implementation-plan.md#step-6) | [Tổng hợp kết quả, retry và hủy](06-group-results.md) | 5 | Hoàn thành | Bỏ qua kết quả trùng hoặc đến muộn |
| [7](implementation-plan.md#step-7) | [Tích hợp từ API đến registry](07-pipeline-validation.md) · [Kết quả trên Source2Deploy](07-self-build-results.md) | 0–6 | Hoàn thành | Xác minh 10/10 digest và kiểm thử hồi quy toàn luồng |
| [7.1](implementation-plan.md#step-7-1) | [Bảo vệ đầu vào và khôi phục worker](07.1-build-hardening.md) | 7 | Hoàn thành | Khôi phục job sau khi worker dừng, tránh ghi nhận kết quả trùng |
| [8](implementation-plan.md#step-8) | **Hạ tầng, cấu hình và dữ liệu** | 7 | Hoàn thành trên sandbox | Tách tài nguyên và quyền theo service, project và môi trường |
| [8.1](implementation-plan.md#step-8-1) | [Chuẩn bị workload trên Docker](08.1-sandbox.md) | 7 | Hoàn thành trên sandbox | Giữ service nội bộ trong mạng riêng và tránh cấp trùng tài nguyên |
| [8.2](implementation-plan.md#step-8-2) | [Migration PostgreSQL theo service](08.2-sandbox-databases.md) | 8.1 | Hoàn thành trên sandbox | Chỉ áp dụng migration đã duyệt và chống chạy trùng |
| [8.3](implementation-plan.md#step-8-3) | [Xác minh image trước khi cấp hạ tầng](08.3-image-policy.md) | 7.1, 8.1 | Hoàn thành trên sandbox | Chặn image không đạt kiểm tra digest, chữ ký hoặc kết quả quét |
| [8.4](implementation-plan.md#step-8-4) | [Cluster Docker, Vault và kết nối runtime](08.4-sandbox-runtime.md) | 8.1–8.3 | Hoàn thành trên sandbox | Kiểm tra trên một Engine thật và mô phỏng hai node |
| [9](implementation-plan.md#step-9) | **Rollout, rollback và giám sát runtime** | 8 | Hoàn thành trên sandbox | Kiểm tra sức khỏe và phục hồi khi phát hành lỗi |
| [9.1](implementation-plan.md#step-9-1) | [Rollout lần đầu trên Docker](09.1-rollout.md) | 8 | Hoàn thành trên sandbox | Chờ readiness và thu hồi workload khi lỗi |
| [9.2](implementation-plan.md#step-9-2) | [Nâng cấp và phục hồi bản ổn định](09.2-rollout-upgrades.md) | 9.1 | Hoàn thành trên sandbox | Chuyển ingress và đưa traffic về bản trước khi cần |
| [9.3](implementation-plan.md#step-9-3) | [Giám sát runtime theo nhóm và service](09.3-runtime-monitoring.md) | 9.2 | Hoàn thành trên sandbox | Đọc log, số liệu, lịch sử digest và cảnh báo |
| [9.4](implementation-plan.md#step-9-4) | [Hủy rollout và thử lại rollback](09.4-rollout-controls.md) | 9.1–9.3 | Hoàn thành trên sandbox | Hủy khi đang chuyển ingress và thử lại đúng revision lỗi |
| [10](implementation-plan.md#step-10) | **Mở rộng sau nghiệm thu** | Theo từng mục | Hoàn thành một phần | Kiểm thử riêng từng tính năng |
| [10.1](implementation-plan.md#step-10-1) | [Build theo thay đổi](10-incremental-builds.md) | 7 | Hoàn thành cho nhóm chỉ build | Chỉ build lại service bị ảnh hưởng, build toàn bộ khi thiếu bằng chứng |
| [10.2](implementation-plan.md#step-10-2) | Nhận diện dự án .NET và Go | 3 | Dự kiến | Phân biệt ứng dụng, thư viện và test |
| [10.3](implementation-plan.md#step-10-3) | Nhiều repository trong một nhóm | 7 | Dự kiến | Chốt từng commit và tránh trộn snapshot cũ khi một repository lỗi |
| [10.4](implementation-plan.md#step-10-4) | Tích hợp Harbor | 7 | Khi cần | Xác minh quyền, digest và chính sách giữ image phục vụ rollback |
| [10.5](implementation-plan.md#step-10-5) | Phát hành một phần | 9 | Dự kiến | Chỉ phát hành service độc lập đủ điều kiện và chặn các service phụ thuộc bị lỗi |

## 1. Kết quả phân tích monorepo

**Kết quả mới ngày 23/12/2026** · Trên bản xuất Git `ba92ab6` và cây mã hiện tại, analyzer phân loại đúng 10 ứng dụng, 3 thư viện và 1 POM tổng hợp. Luồng một ứng dụng trả `AMBIGUOUS_PROJECT` với đúng 10 ứng viên. Chọn riêng thư viện trả `UNSUPPORTED_STACK`. [Bước 3](03-build-context.md) đã tạo 10 plan khớp Compose và tách các module nguồn khỏi điều kiện chờ giữa service.

### Số liệu ban đầu

Kết quả dưới đây ghi nhận khi gọi trực tiếp `ProjectAnalysisEngine.analyze` trên cây mã nguồn `15ad1d1`. Bản merge `6e4b4f8` có cùng nội dung. Hai trường hợp .NET dùng mẫu tạm gồm năm Web project và Compose. Đây là kết quả phân tích tĩnh, chưa chạy Docker cho các plan này.

| Đầu vào | Kết quả đã quan sát | Hệ quả |
| --- | --- | --- |
| Source2Deploy, bỏ trống `appRoot` | `AMBIGUOUS_PROJECT`, 13 ứng viên | 10 service và cả 3 thư viện trong `shared/` cùng được đề xuất |
| Chọn `shared/service-base` | Sinh lệnh `java -jar target/*.jar` | Có thể đưa thư viện vào hàng đợi build ứng dụng |
| Chọn `build-service` | Đúng Dockerfile và cổng 8084, context là `build-service` | Thiếu POM gốc và mã nguồn dùng chung |
| Năm project .NET không có Dockerfile | `UNSUPPORTED_STACK` | Chưa nhận diện trực tiếp `.csproj` |
| Cùng mẫu .NET có năm Dockerfile | `AMBIGUOUS_PROJECT` | Tìm được năm ứng viên, chưa tạo được năm kế hoạch |

### Vì sao chọn được ứng dụng vẫn chưa đủ?

1. [JavaProjectDetector](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/JavaProjectDetector.java#L134) vẫn có thể nhận diện Java từ POM và cây source. Từ bước 2, detector kiểm tra thêm entry point trước khi đề xuất ứng dụng Java. Dockerfile có đường nhận diện riêng.
2. [ProjectAnalysisEngine](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/ProjectAnalysisEngine.java) báo lỗi khi có nhiều root. [CreateDeploymentRequest](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/presentation/request/CreateDeploymentRequest.java) chưa có trường chọn root. [Workflow](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/DeploymentWorkflowService.java#L82) truyền `null` khi yêu cầu phân tích.
3. Analyzer đã [tách thư mục ứng dụng khỏi build context](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/BuildLayoutResolver.java). Cả 10 mục build trong [Compose](../../docker-compose.yml#L300-L303) dùng context gốc. [Dockerfile của build-service](../../build-service/Dockerfile#L3) cần chạy `mvn -pl build-service -am` từ gốc Maven reactor.
4. [Deployment](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/domain/model/Deployment.java#L31) giữ một snapshot, một plan, một job hiện hành và một image. [Khi nhận BuildCompletedEvent](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/DeploymentWorkflowService.java#L162), workflow kiểm tra ID job rồi chuyển ngay sang hạ tầng. Phát nhiều lệnh cho cùng một deployment sẽ làm sai điều kiện chuyển bước.

Ví dụ một phần tử trong manifest đề xuất. Trích đoạn lược bỏ ID snapshot, commit, `runtimeLinks` và các trường chung của nhóm. Ba module nguồn được lấy từ [POM của build-service](../../build-service/pom.xml#L37).

```json
{
  "serviceKey": "build-service",
  "kind": "APPLICATION",
  "visibility": "INTERNAL",
  "buildPlan": {
    "schemaVersion": 1,
    "mode": "EXISTING_DOCKERFILE",
    "appRoot": "build-service",
    "buildContext": ".",
    "dockerfilePath": "build-service/Dockerfile",
    "targetPort": 8084
  },
  "sourceModules": ["shared/event-contracts", "shared/resource-security", "shared/service-base"],
  "buildDependsOn": [],
  "readyAfter": [],
  "readiness": null,
  "configRefs": {}
}
```

Các module trong `sourceModules` được Maven biên dịch trong job này. Chúng không tạo image hay job độc lập. Hai mảng rỗng cho biết service có thể build độc lập và không yêu cầu service nội bộ nào healthy trước. Khi phát hành cần xác nhận các phụ thuộc runtime.

**Đã kiểm chứng ở bước 0** · Tại `ba92ab6`, Dockerfile của source-service chỉ copy một phần reactor. Maven báo thiếu 12 module. Commit `b011408` sửa [Dockerfile](../../source-service/Dockerfile#L6) để build từ gốc repo. [Build đối chứng](00-baseline.md) đã thành công với cả 10 service. Mốc này chỉ xác nhận đầu vào cho scheduler.

## 2. Đối chiếu 16 vấn đề

Số thứ tự bám theo mục 14 của tài liệu *Source2Deploy Microservices Technical Problem Analysis* ngày 22/12/2026. Cột cuối dẫn tới số bước trong [kế hoạch](implementation-plan.md). Các khả năng dưới đây xét trên ứng dụng do người dùng cung cấp.

| # | Vấn đề | Hiện trạng và khoảng trống cần xử lý | Bước |
| --- | --- | --- | --- |
| 1 | Nhận diện service | Đã phân loại tám nhóm thành phần với Java, Node, Python và Dockerfile. Chưa có detector chuyên biệt cho .NET và Go | 2, 10 |
| 2 | Dependency | Bản nháp tách source dùng chung, artifact, điều kiện chờ và liên lạc. Chặn artifact chưa có cơ chế bàn giao | 3 |
| 3 | Job độc lập | Đã liên kết nhóm với các deployment con và có bảng lịch sử job. Scheduler cấp job cho từng service | 4–5 |
| 4 | Build song song | [BuildQueue](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/persistence/BuildQueue.java#L119-L127) cho phép nhiều worker claim job. Đã có giới hạn chung và theo nhóm. Dockerfile có thể nhận image đầu vào theo digest | 5–6 |
| 5 | Shared library | Analyzer kiểm tra context và module Maven. [Build theo thay đổi](10-incremental-builds.md) so sánh đầu vào từng service và các image phụ thuộc | 2–3, 10 |
| 6 | Dockerfile | [DockerRecipe](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/DockerRecipe.java#L16) cho phép context riêng với Dockerfile sẵn. Mẫu tự sinh còn yêu cầu context trùng root ứng dụng | 3, 5 |
| 7 | Image version | [ContainerRunner](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/ContainerRunner.java#L44-L49) dùng repository riêng cho từng service trong nhóm và tag kèm commit, job. Mỗi lần build lưu digest và phiên bản manifest | 5 |
| 8 | Registry | Có local và ECR. Cần kiểm tra quyền, lưu giữ image để rollback và đối chiếu digest. Harbor là lựa chọn adapter khi cần | 5, 8, 10 |
| 9 | Triển khai theo nhóm | [Infrastructure](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/application/service/InfrastructureApplicationService.java#L35) tạo ARN mô phỏng. [Deploy](../../deploy-service/src/main/java/com/source2deploy/deployservice/application/service/DeployApplicationService.java#L65) ghi URL rồi kích hoạt release. Cần kiểm tra workload thực | 6, 8–9 |
| 10 | Giao tiếp | Chưa cấp DNS nội bộ, network, cổng, TLS và ingress cho service của người dùng | 8 |
| 11 | Database | Flyway của nền tảng quản lý schema nội bộ. Sandbox áp dụng [migration đã duyệt](08.2-sandbox-databases.md) trên database ứng dụng riêng | 8–9 |
| 12 | Cấu hình | [Adapter hiện tại](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/JpaEnvironmentVariablesAdapter.java#L27) đưa reference vào event, còn giá trị gốc lưu ở DB. Thiếu phạm vi service, môi trường và cơ chế cấp secret lúc chạy | 4, 8 |
| 13 | Lỗi một phần | Đã xử lý chặn theo phụ thuộc, tổng hợp lỗi, retry, hủy và rollback trên sandbox | 6, 9 |
| 14 | Giám sát | Đã có log theo nhóm, service và lần chạy, cùng số đếm trạng thái. Còn sức khỏe runtime | 6, 9 |
| 15 | Monorepo và polyrepo | Nhóm có bản duyệt riêng cho một snapshot. Nhiều repository thuộc bước mở rộng | 1, 4, 10 |
| 16 | An toàn khi build | Có kiểm tra archive, đường dẫn và workspace riêng. [Buildx đang tắt SBOM và provenance](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/ContainerRunner.java#L98-L99). Cần cô lập worker, giới hạn tài nguyên và kiểm tra image | 5, 7–8 |

## 3. Luồng đề xuất

```mermaid
flowchart TD
    U["Người dùng chọn chế độ nhiều service"] --> D["Deployment tạo ReleaseGroup"]
    D --> S["Source lấy một snapshot bất biến"]
    S --> A["Analyzer phân loại, tìm dependency và context"]
    A --> M["Người dùng chọn service và xác nhận manifest"]
    M --> Q["Deployment lập lịch theo phụ thuộc build"]
    Q --> B1["Deployment con A → job A"]
    Q --> B2["Deployment con B → job B"]
    B1 --> R["Tổng hợp kết quả và digest từng service"]
    B2 --> R
    R --> G{"Đủ điều kiện phát hành?"}
    G -->|Còn job đủ điều kiện| Q
    G -->|Bị chặn| F["Ghi nguyên nhân, cho phép retry hoặc hủy"]
    G -->|Đạt| I["Chuẩn bị hạ tầng chung và tài nguyên từng service"]
    I --> T["Rollout theo readiness và kiểm tra sức khỏe"]
    T --> H["Ghi trạng thái từng service và toàn nhóm"]
    T -->|Lỗi| X["Dừng hoặc rollback theo chính sách"]
    X --> H
```

- **Quyền quyết định** thuộc `deployment-service`. Analyzer đề xuất kèm bằng chứng. Người dùng duyệt danh sách và cấu hình. Worker thực thi đúng một job. Dùng Kafka, inbox và outbox hiện có.
- **Hai loại điều kiện chờ** · `buildDependsOn` chỉ chứa các job phải hoàn thành trước để cung cấp artifact. `readyAfter` chỉ chứa service phải sẵn sàng trước rollout. Một lời gọi HTTP hoặc cùng nghe Kafka là thông tin liên lạc, chưa đủ để ép thứ tự build hay khởi động.
- **Giới hạn bản đầu** · Một repository, một snapshot, Dockerfile có sẵn hoặc mẫu sinh đã hỗ trợ, chính sách `ALL_OR_NOTHING`. Chế độ một ứng dụng tiếp tục chạy như cũ. Việc mở rộng sang nhiều repository, nhiều stack và triển khai một phần có bước riêng.

## 4. Ba mốc nghiệm thu

| Mốc | Bằng chứng cần lưu |
| --- | --- |
| Phân tích đúng | 10 service, 3 thư viện, 0 job cho POM tổng hợp. Chọn 2 service chỉ sinh 2 plan đã duyệt |
| Build thật trên máy local | Cùng 1 snapshot, 10 job cho 10 service, 10 ánh xạ service → digest được registry xác nhận. Trường hợp 1 job lỗi phát 0 lệnh hạ tầng với chính sách mặc định |
| Phát hành trên môi trường thử | Kiểm tra endpoint thật, DNS nội bộ, readiness, giới hạn quyền và rollback về digest trước. URL mô phỏng không đủ để nghiệm thu mốc này |

Kết quả kiểm thử luồng một ứng dụng được ghi riêng tại [Build Service](../build-service/README.md).
