# Triển khai nhiều service (Monorepo & Polyrepo)

**Trạng thái** · Đã hoàn thành các bước 0–7.1 trên môi trường local, 8–9.4 trên sandbox Docker và toàn bộ các mở rộng 10.1–10.5 (đã merge vào `master`). Phân tích ban đầu dựa trên commit `6e4b4f8` ngày 22/12/2026. Xem [kế hoạch triển khai và kiểm thử](implementation-plan.md), [luồng đang chạy](../deployment-flow.md) và [danh mục nợ kỹ thuật nền tảng](../tech-debt/README.md).

Source2Deploy có hai luồng. `/api/v1/deployments` chạy pipeline của một ứng dụng. `/api/v1/release-groups` lấy một snapshot (monorepo) hoặc nhiều snapshot theo từng repository (polyrepo), phân tích các ứng dụng và dừng để người dùng chọn service. Sau khi duyệt, mỗi service đã chọn có một deployment con. Khi bật cho nguồn tin cậy đã cấu hình, scheduler phát job theo giới hạn, lưu digest của từng service và (nếu bật rollout) điều phối hạ tầng cùng kiểm tra sức khỏe trên Docker sandbox.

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
| [10](implementation-plan.md#step-10) | **Mở rộng sau nghiệm thu** | Theo từng mục | Hoàn thành | Đã hoàn thành 10.1–10.5 với bộ kiểm thử riêng từng tính năng |
| [10.1](implementation-plan.md#step-10-1) | [Build theo thay đổi](10-incremental-builds.md) | 7 | Hoàn thành cho nhóm chỉ build | Chỉ build lại service bị ảnh hưởng, build toàn bộ khi thiếu bằng chứng |
| [10.2](implementation-plan.md#step-10-2) | [Nhận diện dự án .NET và Go](10.2-dotnet-go-discovery.md) | 3 | Hoàn thành | Phân biệt ứng dụng, worker, thư viện, solution/workspace và test |
| [10.3](implementation-plan.md#step-10-3) | [Nhiều repository trong một nhóm](10.3-polyrepo.md) | 7 | Hoàn thành | Chốt nhiều snapshot theo từng commit vào một manifest, quản lý quyền theo repo và không trộn snapshot cũ khi một repo lỗi |
| [10.4](implementation-plan.md#step-10-4) | [Tích hợp Harbor](10.4-harbor-registry.md) | 7 | Hoàn thành (kiểm thử mô phỏng giao thức) | Xác minh robot auth, Bearer token refresh, digest và quy tắc giữ tag phục vụ rollback |
| [10.5](implementation-plan.md#step-10-5) | [Phát hành một phần](10.5-partial-releases.md) | 9 | Hoàn thành | Chỉ phát hành service độc lập đủ điều kiện, chặn các service phụ thuộc bị lỗi và hiển thị `PARTIALLY_FAILED` |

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

**Cập nhật ngày 29/12/2026** · Source2Deploy đã [build và xác minh digest của 10/10 service](07-self-build-results.md) từ cùng một snapshot, xác minh [luồng E2E 8 service từ Gateway đến Docker](09.4-rollout-controls.md#kiểm-thử-xuyên-suốt-từ-gateway-đến-docker), và hoàn thành toàn bộ các mở rộng Bước 10.1–10.5 (.NET/Go, polyrepo, Harbor, phát hành một phần `PARTIAL`). Chưa triển khai đồng thời cả 10 service cùng hệ thống phụ trợ trên môi trường cloud thật.

Bảng giữ thứ tự của mục 14 trong *Source2Deploy Microservices Technical Problem Analysis* ngày 22/12/2026. Cột cuối dẫn đến từng bước trong [kế hoạch](implementation-plan.md). Kết quả áp dụng cho luồng `/api/v1/release-groups` với mã nguồn thử nghiệm đã kiểm soát.

| # | Vấn đề | Kết quả và bằng chứng | Giới hạn hiện tại | Bước |
|---|---|---|---|---|
| 1 | Nhận diện service | [Analyzer](02-discovery.md) hỗ trợ Java, Node.js, Python, [.NET, Go](10.2-dotnet-go-discovery.md) và Dockerfile. Trên Source2Deploy, analyzer đề xuất đúng 10 ứng dụng, loại 3 thư viện và 1 POM tổng hợp. | `DockerRecipe` chưa có template tự sinh cho .NET và Go khi build thật không có Dockerfile. | [2](implementation-plan.md#step-2), [10.2](implementation-plan.md#step-10-2) |
| 2 | Dependency | [Manifest](03-build-context.md) tách module nguồn, phụ thuộc image và điều kiện khởi động. Đã truyền image bằng digest qua `imageInputs` và kiểm tra chu trình. | Chưa hỗ trợ chuyển artifact khác giữa các job. Một lời gọi HTTP hoặc việc dùng chung broker không tự tạo thứ tự khởi động. | [3](implementation-plan.md#step-3), [6](implementation-plan.md#step-6) |
| 3 | Job độc lập | Mỗi service được duyệt có một [deployment con](04-release-groups.md). Retry tạo job và stage mới, giữ lịch sử cũ. Service dùng lại image tham chiếu job gốc và có `attempt=0`. | Retry chỉ áp dụng cho service lỗi đủ điều kiện khi snapshot còn hạn. | [4](implementation-plan.md#step-4), [5](implementation-plan.md#step-5), [6](implementation-plan.md#step-6), [10.1](implementation-plan.md#step-10-1) |
| 4 | Build song song | Scheduler áp dụng giới hạn chung và `maxParallelBuilds`. [BuildQueue](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/persistence/BuildQueue.java#L119-L127) cho phép nhiều worker nhận job. [Lần build 10 service](07-self-build-results.md) chạy với hai slot. | Job cần image đầu vào phải chờ producer thành công. Scheduler và worker chỉ nhận project và commit đã cho phép. | [5](implementation-plan.md#step-5), [7](implementation-plan.md#step-7), [7.1](implementation-plan.md#step-7-1) |
| 5 | Shared library | Maven biên dịch module chung trong từng job. [Pipeline bốn service](10-incremental-builds.md) tạo **4 → 3 → 0 job**. Khi sửa thư viện, hai service dùng nó và một service nhận image đầu vào được build lại. | Hai commit trong bài thử được mô phỏng. Dùng lại image cần `reuseFromGroupId`. Thiếu bằng chứng hoặc bật rollout thì build lại toàn bộ tập đã chọn. | [3](implementation-plan.md#step-3), [10.1](implementation-plan.md#step-10-1) |
| 6 | Dockerfile | [DockerRecipe](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/DockerRecipe.java#L16) tách context khỏi thư mục ứng dụng. Đã [build lại 10/10 Dockerfile](10-incremental-builds.md) với quy tắc `Dockerfile.dockerignore` riêng cho từng service. | Công thức tự sinh yêu cầu context trùng thư mục ứng dụng. Lượt thử file ignore chỉ lưu cache Buildx, không push image. | [3](implementation-plan.md#step-3), [5](implementation-plan.md#step-5), [10.1](implementation-plan.md#step-10-1) |
| 7 | Image version | [ContainerRunner](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/ContainerRunner.java#L84-L87) tách repository theo project và service, tạo tag từ commit và job. [Bài build Source2Deploy](07-self-build-results.md) đối chiếu 10 digest với registry. | Registry của bài thử đã được thu hồi. Các digest đã ghi là bằng chứng của lần chạy đó. | [5](implementation-plan.md#step-5), [7](implementation-plan.md#step-7) |
| 8 | Registry | Đã kiểm tra push và đọc lại image trên registry local. [Thử nghiệm Zot](08.3-image-policy.md) kiểm tra quyền đọc, ghi và cách ly project. [Adapter Harbor](10.4-harbor-registry.md) hỗ trợ robot auth, đổi/làm mới Bearer token cùng nguồn gốc và kiểm tra quy tắc immutability qua API v2.0. Sandbox đánh dấu bảo vệ digest khi sử dụng và trong 7 ngày sau thu hồi. | [Chế độ ECR](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/RunnerConfiguration.java) chưa áp dụng cho job nhóm. Harbor mới kiểm thử trên máy chủ mô phỏng giao thức. Công cụ dọn registry phải tự kiểm tra thời hạn giữ image. | [7](implementation-plan.md#step-7), [8.3](implementation-plan.md#step-8-3), [10.4](implementation-plan.md#step-10-4) |
| 9 | Triển khai theo nhóm | Khi bật rollout và đủ digest, nhóm phát một lệnh hạ tầng chung. Đã [khởi chạy theo readiness](09.1-rollout.md), [chuyển HAProxy và phục hồi bản cũ](09.2-rollout-upgrades.md) với hai ứng dụng trên một Docker Engine thật, và xác minh [luồng xuyên suốt 8 service từ Gateway JWT đến Docker & Runtime API](09.4-rollout-controls.md#kiểm-thử-xuyên-suốt-từ-gateway-đến-docker) với Zot + Trivy + Ed25519 + Vault thật. | Chưa rollout cả 10 service của Source2Deploy cùng hệ thống phụ trợ. Hai node chỉ được mô phỏng. | [6](implementation-plan.md#step-6), [8.4](implementation-plan.md#step-8-4), [9.1](implementation-plan.md#step-9-1), [9.2](implementation-plan.md#step-9-2) |
| 10 | Giao tiếp | [Sandbox Docker](08.1-sandbox.md) cấp mạng bridge riêng và DNS theo service. API gọi được worker qua DNS. HAProxy trả 200 cho API công khai và 403 cho host nội bộ. | Chỉ mở HTTP trên loopback. Chưa kiểm chứng TLS công khai hoặc kết nối giữa các node thật. | [8.1](implementation-plan.md#step-8-1), [8.4](implementation-plan.md#step-8-4) |
| 11 | Database | [PostgreSQL](08.2-sandbox-databases.md) tách quyền theo service. Worker kiểm tra digest đã duyệt, khóa migration và ghi lịch sử. Đã thử tranh khóa, chạy lại sau lỗi và giữ dữ liệu khi thêm cột. | Chỉ hỗ trợ tạo bảng và thêm cột cho phép `NULL`. Rollback workload giữ nguyên migration đã commit. Lỗi ở database thứ hai không hoàn tác database thứ nhất. | [8.2](implementation-plan.md#step-8-2), [9.2](implementation-plan.md#step-9-2) |
| 12 | Cấu hình | `configRefs` tham chiếu [Vault KV v2](08.4-sandbox-runtime.md) theo project, môi trường, service và phiên bản. Đã kiểm tra quyền đọc, kết nối PostgreSQL và dọn volume chứa secret sau thu hồi. | Công cụ nhập chỉ được thử với dữ liệu giả. Chưa chuyển secret thật hoặc xóa giá trị cũ trong `deployment_env_vars`. | [4](implementation-plan.md#step-4), [8.4](implementation-plan.md#step-8-4) |
| 13 | Lỗi một phần | [Build nhóm](06-group-results.md) giữ digest đã thành công, chặn service phụ thuộc và cho retry riêng. Hỗ trợ cả `ALL_OR_NOTHING` lẫn [`PARTIAL` (`PARTIALLY_FAILED`)](10.5-partial-releases.md) để chỉ phát hành tập độc lập đủ điều kiện. Đã thử [hủy khi chuyển ingress và thử lại rollback](09.4-rollout-controls.md) sau khi xử lý xung đột. | `ROLLBACK_FAILED` giữ chỗ môi trường cho tới khi xử lý. Khi rollout một phần đang chạy, retry service lỗi chờ rollout kết thúc; sau khi retry bổ sung thành công, lần chuyển hạ tầng tiếp theo cần đợt phát hành mới. | [6](implementation-plan.md#step-6), [9.4](implementation-plan.md#step-9-4), [10.5](implementation-plan.md#step-10-5) |
| 14 | Giám sát | Có log build theo nhóm, service và lần chạy. [API runtime](09.3-runtime-monitoring.md) trả CPU, RAM, số lần restart, độ trễ, tỷ lệ lỗi và sức khỏe. Kafka nhận cảnh báo rollout quá hạn và rollback thất bại. | Đo trên hai ứng dụng mẫu. Hai cảnh báo dùng quyết định lỗi thử nghiệm. Chưa đo tải dài hạn trên cả 10 service. | [6](implementation-plan.md#step-6), [9.3](implementation-plan.md#step-9-3) |
| 15 | Monorepo và polyrepo | [Bản duyệt](04-release-groups.md) chốt một manifest trên một snapshot (monorepo) hoặc [nhiều snapshot theo từng commit](10.3-polyrepo.md) (polyrepo) kèm phân quyền riêng từng repository trong `project-service` và `deployment-service`. Đã build 10 service của Source2Deploy từ cùng một commit và kiểm thử nguyên tử khi một repository lỗi. | Build theo thay đổi (10.1) mới áp dụng cho nhóm monorepo; nhóm polyrepo chạy build đầy đủ khi duyệt. | [1](implementation-plan.md#step-1), [4](implementation-plan.md#step-4), [7](implementation-plan.md#step-7), [10.3](implementation-plan.md#step-10-3) |
| 16 | An toàn khi build | [BuildKit rootless](07.1-build-hardening.md) ở chế độ `isolated` chạy offline, giới hạn 2 CPU, 3 GiB RAM và 512 PID mỗi job. Đã [thử Trivy, SBOM, chữ ký và xác minh nguồn image](08.3-image-policy.md) trên mẫu `FROM scratch`. | Build 10 service dùng `local`, chưa qua luồng ký offline. Builder thử nghiệm dùng seccomp và AppArmor `unconfined`, chưa đủ để nhận mã không tin cậy từ nhiều khách hàng. | [7.1](implementation-plan.md#step-7-1), [8.3](implementation-plan.md#step-8-3) |

**Khi nào nhóm chạy?** Với cấu hình mặc định, `RELEASE_BUILD_TRUSTED_SOURCE` rỗng nên nhóm đã duyệt chờ ở `APPROVED`. Biến này chấp nhận một cặp `<projectId>@<commit>` hoặc danh sách nhiều cặp ngăn cách bởi dấu phẩy cho nhóm [polyrepo](10.3-polyrepo.md). [Worker build nhóm](../../build-service/src/main/java/com/source2deploy/buildservice/application/service/BuildWorker.java) chấp nhận chế độ `local`, `isolated` hoặc `harbor` với đúng nguồn tin cậy đã cho phép. Chế độ mặc định của build-service là `simulated`.

**Khi nào nhóm phát hành?** Sau khi build thành công (hoặc `PARTIALLY_FAILED` với tập service độc lập đủ điều kiện khi dùng chính sách `PARTIAL`), nhóm chỉ phát lệnh hạ tầng nếu [máy chủ và bản duyệt cùng bật rollout](09.1-rollout.md). Sandbox và worker rollout phải được bật cho môi trường thử. `BUILD_SUCCEEDED` chỉ xác nhận kết quả build. Đọc `data.rollout.phase` để biết kết quả phát hành.

**Phân biệt các luồng** · Trong luồng một ứng dụng, [ARN hạ tầng](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/application/service/InfrastructureApplicationService.java#L35) và [URL triển khai](../../deploy-service/src/main/java/com/source2deploy/deployservice/application/service/DeployApplicationService.java#L65) vẫn được mô phỏng. [Adapter cấu hình cũ](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/JpaEnvironmentVariablesAdapter.java#L27) lưu giá trị gốc trong DB. Khi build bằng [Buildx](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/runner/ContainerRunner.java#L136-L137), hai cờ tạo SBOM và provenance bị tắt. [Luồng ký image riêng](08.3-image-policy.md) yêu cầu chế độ `isolated`. Các tồn đọng hạ tầng/vận hành dài hạn được theo dõi riêng tại [danh mục nợ kỹ thuật](../tech-debt/README.md).

## 3. Luồng đề xuất

```mermaid
flowchart TD
    U["Người dùng chọn chế độ nhiều service"] --> D["Deployment tạo ReleaseGroup"]
    D --> S["Source lấy một hoặc nhiều snapshot bất biến"]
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
- **Từ bản đầu đến mở rộng hiện tại** · Bản đầu (Bước 1–9) tập trung vào một repository, một snapshot, Dockerfile có sẵn hoặc mẫu sinh đã hỗ trợ và chính sách `ALL_OR_NOTHING`. Đến Bước 10 (`10.1`–`10.5`), hệ thống đã mở rộng thêm [build theo thay đổi](10-incremental-builds.md), [nhận diện .NET/Go](10.2-dotnet-go-discovery.md), [nhiều repository trong một nhóm (polyrepo)](10.3-polyrepo.md), [Harbor registry](10.4-harbor-registry.md) và [phát hành một phần (`PARTIAL`)](10.5-partial-releases.md). Chế độ một ứng dụng tiếp tục chạy độc lập như cũ.

## 4. Ba mốc nghiệm thu

| Mốc | Bằng chứng cần lưu |
| --- | --- |
| Phân tích đúng | 10 service, 3 thư viện, 0 job cho POM tổng hợp. Chọn 2 service chỉ sinh 2 plan đã duyệt |
| Build thật trên máy local | Cùng 1 snapshot, 10 job cho 10 service, 10 ánh xạ service → digest được registry xác nhận. Trường hợp 1 job lỗi phát 0 lệnh hạ tầng với chính sách mặc định |
| Phát hành trên môi trường thử | Kiểm tra endpoint thật, DNS nội bộ, readiness, giới hạn quyền và rollback về digest trước. URL mô phỏng không đủ để nghiệm thu mốc này |

Kết quả kiểm thử luồng một ứng dụng được ghi riêng tại [Build Service](../build-service/README.md).
