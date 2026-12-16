# Kế hoạch triển khai analyzer-service

**Nhánh** `feat/analyzer-service` · **Baseline** `c7a403f` · **Service** cổng 8083, database `analyzer_db`.

Mục tiêu nghiệm thu là build worker nhận được hướng dẫn build đúng cho **một ứng dụng trong một snapshot bất biến**. Một kết quả nhận diện lưu trong analyzer DB mới chứng minh được một phần của luồng này.

## Phase 0 — Chốt đầu vào, đầu ra và tương thích

### Snapshot đầu vào

Ở baseline, [source-service](../../source-service/src/main/java/com/source2deploy/sourceservice/application/service/SourceApplicationService.java) tạo chuỗi `/workspaces/{projectId}/{snapshotId}` rồi đánh dấu snapshot sẵn sàng. Compose chưa có MinIO hay workspace dùng chung cho hai service. [AnalysisRequestedEvent](../../shared/event-contracts/src/main/java/com/source2deploy/event/analysis/AnalysisRequestedEvent.java) đã có `commandId`, `deploymentId`, `stageExecutionId`, `projectId`, `sourceSnapshotId`, `commitHash` và `storagePath`. Consumer hiện chưa truyền đủ các trường này xuống use case.

- Source chịu trách nhiệm tạo artifact từ commit đã resolve, lưu xong mới phát sự kiện sẵn sàng. Mỗi snapshot có một vị trí bất biến. Cấu trúc đề xuất cho object storage là `s3://<bucket>/<projectId>/<snapshotId>.tar.gz`, với nội dung repo nằm ngay tại gốc archive.
- Dev có thể dùng thư mục snapshot trên volume riêng: source ghi, analyzer mount chỉ đọc ở đường dẫn đã thống nhất. Cấu hình root/bucket, endpoint, region và quyền đọc theo môi trường khi triển khai adapter. Kiểm tra snapshot thuộc project và revision yêu cầu; kết quả phân tích ghi lại đúng cặp snapshot/commit.
- Có thể triển khai detector từ fixture thật trên đĩa ngay. Đầu việc sản xuất snapshot thuộc source-service và phải được tích hợp hoặc bàn giao rõ trước khi nghiệm thu liên service.

### Kết quả đầu ra và đường đi đến build

Bổ sung DTO có phiên bản `buildPlan` vào shared event contracts. Giữ domain model của analyzer trong module riêng. Cả hai dạng dưới đây mang `schemaVersion`, `sourceSnapshotId`, `appRoot`, `buildContext` và `targetPort`. Các đường dẫn đều tương đối so với gốc snapshot; `.` là gốc.

| Dạng | Nội dung và hành vi của build |
|---|---|
| `EXISTING_DOCKERFILE` | Yêu cầu `dockerfilePath` trỏ đến file thực trong snapshot và build context đã chọn. Ví dụ app ở `api/`, Dockerfile ở `api/docker/Dockerfile`, context là `api/`. |
| `GENERATED_CONFIG` | Yêu cầu `buildConfiguration` chứa base image, build command, run command, target port và build args. Build worker dựng Dockerfile trong workspace của job từ cấu hình này. Nếu thiếu thông tin thiết yếu để tạo cấu hình, trả lỗi có nguyên nhân. |

Chiều dữ liệu cần sửa là **analyzer → AnalysisCompletedEvent → deployment context → BuildRequestedEvent → build worker**. Lưu nguyên plan đã chọn cùng deployment để restart vẫn gửi lại đúng nội dung. Hiện [AnalysisCompletedEvent](../../shared/event-contracts/src/main/java/com/source2deploy/event/analysis/AnalysisCompletedEvent.java) và [BuildRequestedEvent](../../shared/event-contracts/src/main/java/com/source2deploy/event/build/BuildRequestedEvent.java) chỉ có các field build rời rạc; [Deployment](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/domain/model/Deployment.java) tự điền `Dockerfile` khi path trống. Loại bỏ fallback đó trên luồng có plan. Triển khai reader ở deployment và build trước khi bật writer mới; giữ đọc event cũ theo quy ước cũ. Thử deserialize cả hai phiên bản và kiểm tra payload tại consumer cuối.

### API thủ công

[Controller hiện tại](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/presentation/controller/AnalysisJobController.java) có GET theo job ID và POST trigger với repo URL, project và deployment ID. Luồng mới nhận `projectId`, `sourceSnapshotId` và `appRoot` tùy chọn. Backend lấy vị trí artifact từ metadata tin cậy của source sau khi kiểm tra quyền trên project. Job thủ công lưu kết quả để tra cứu và không phát event chuyển stage cho orchestrator; chỉ lệnh pipeline mang execution ID mới được phát kết quả workflow.

Giữ các route và hình dạng response v1 cho client hiện có. Với request cũ chỉ có repo URL, adapter yêu cầu source tạo snapshot rồi dùng luồng đọc chung; theo dõi dependency này cùng Phase 0. Nếu chuyển sang envelope `ApiResponse`, đưa vào phiên bản API mới hoặc thực hiện cutover đã thống nhất với caller. Có test riêng cho cả hai kiểu request, quyền truy cập chéo project và response GET v1.

## Phase 1 — Domain, schema và vòng đời job

Dependency `service-base` và việc kế thừa `BaseJpaEntity` đã có trên nhánh. Tái sử dụng validation, exception handling và cấu hình OpenAPI hiện hành. Tập trung migration Flyway `V2__extend_analysis_jobs.sql` vào dữ liệu cần lưu.

| Nhóm | Dữ liệu cần lưu và quy tắc |
|---|---|
| Danh tính | Dùng khóa chính job làm `commandId` của pipeline. Lưu nguồn yêu cầu, project, snapshot, commit, deployment, stage execution, storage path và appRoot được yêu cầu. Job thủ công được phép thiếu deployment/stage; cập nhật cả ràng buộc `deployment_id NOT NULL` của V1 và constructor domain tương ứng. |
| Trạng thái | Map enum theo tên, giữ đọc các giá trị V1. Job đang chạy lưu chủ sở hữu, thời hạn lease và token lần claim. Chỉ chủ sở hữu còn hiệu lực được commit kết quả. |
| Kết quả | Giữ các cột V1 phục vụ đọc cũ. Lưu thêm JSON có phiên bản cho buildPlan, appRoot đã chọn, confidenceScore, signals, warnings và danh sách candidate khi mơ hồ. Lưu mã lỗi, thông báo an toàn và thời điểm kết thúc. |
| Replay | Lưu ID và nội dung kết quả terminal đủ để dựng lại cùng event, gồm stage execution gốc. Field mới nullable cho dữ liệu V1 chưa từng có metadata; bản ghi lịch sử thiếu liên kết stage chỉ phục vụ tra cứu khi không xác định được workflow. |

**Khi nhận lệnh**, claim bằng thao tác DB nguyên tử theo command ID. Đối chiếu project, snapshot, execution và tham số yêu cầu trước khi dùng lại row. Cùng ID nhưng khác nội dung là lỗi contract. Transaction claim và transaction lưu kết quả ngắn; download, scan và gửi Kafka chạy bên ngoài.

1. **Lệnh mới:** lưu `ANALYZING` và lease, sau đó đọc artifact và phân tích.
2. **Đang chạy:** nếu lease còn hạn, trì hoãn giao lại có backoff. Nếu hết hạn, claim lại nguyên tử và tiếp tục trên cùng job ID. Gia hạn cho job dài và kiểm tra token khi ghi kết quả để worker cũ không ghi đè.
3. **Đã terminal:** phát lại đúng kết quả đã commit với event ID cũ; bỏ qua download và detector.
4. **Publish:** commit `COMPLETED` hoặc `FAILED` trước, đợi Kafka ack rồi mới xác nhận input offset. Nếu broker lỗi sau commit, retry bước giao kết quả; giữ nguyên trạng thái terminal. Lỗi storage tạm thời có retry giới hạn; archive sai định dạng hoặc stack không hỗ trợ tạo kết quả nghiệp vụ `FAILED`. Lệnh hỏng cấu trúc đi `analysis.events.DLT`; kiểm tra giao DLT thành công trước khi bỏ qua record. Bảo đảm command chưa hoàn tất còn đường xử lý lại sau khi lease hết hạn.

## Phase 2 — Đọc artifact và quản lý workspace

Định nghĩa `SourceArtifactReaderPort.open(snapshotRef)` trả về handle `AutoCloseable` có `root()`. Dùng try-with-resources. Adapter local trả workspace mượn, đóng handle giữ nguyên dữ liệu; adapter S3 tạo thư mục tạm riêng cho mỗi lần claim và dọn cả khi mở/giải nén thất bại.

- Với local, giới hạn đường dẫn thực trong root cấu hình, từ chối liên kết dẫn ra ngoài root và quét ở chế độ chỉ đọc. Với S3/MinIO, giới hạn bucket/prefix mà worker được phép đọc. Dùng AWS SDK S3 và Commons Compress, khai báo phiên bản dependency phù hợp với parent POM.
- Giải nén theo stream vào thư mục mới. Chỉ nhận file thường và thư mục, từ chối đường dẫn tuyệt đối, entry thoát root, symlink, hard link và special file. Giới hạn số entry, kích thước từng file và tổng byte thực đọc sau giải nén (điểm khởi đầu đề xuất 200 MiB). Áp dụng budget đọc cho scanner local.
- Chỉ phân tích tĩnh. Dùng parser dữ liệu với giới hạn kích thước và tắt phân giải external entity khi đọc XML. Giữ quyền thực thi build ở build worker.

## Phase 3 — Nhận diện ứng dụng và sinh cấu hình

`RepositoryScanner` duyệt cây một lần thành `RepositoryIndex`, bỏ qua `.git`, `node_modules`, `target`, `dist` và thư mục môi trường ảo. Tách các ứng dụng ứng viên theo root của manifest, Dockerfile hoặc entry point; detector chỉ dùng tín hiệu thuộc appRoot tương ứng. Module con có manifest riêng cần được xét riêng. Tách thư viện/module tổng hợp khỏi candidate deployable bằng dấu hiệu entry point, start command hoặc Dockerfile.

| Class Detector | Tín hiệu Cấu hình (Build/Config) | Tín hiệu Cấu trúc thư mục | Tín hiệu Mã nguồn / Entry Point | Port mặc định |
|---|---|---|---|---|
| **`JavaProjectDetector`** | `pom.xml`, `build.gradle`, `build.gradle.kts`, `mvnw`, `gradlew` | `src/main/java`, `src/main/resources/application.yml` | Đuôi `.java`/`.kt`, tìm `@SpringBootApplication`, `public static void main` | `8080` (hoặc `server.port`) |
| **`NodeProjectDetector`** | `package.json`, `tsconfig.json`, `pnpm-lock.yaml`, `yarn.lock`, `.nvmrc` | `src/`, `pages/`, `app/` | Đuôi `.ts`/`.tsx`/`.js`/`.jsx`, `next.config.*`, `vite.config.*`, `nest-cli.json` | `3000` (Vite: `5173`) |
| **`PythonProjectDetector`** | `pyproject.toml`, `requirements.txt`, `Pipfile`, `setup.py`, `poetry.lock` | `app/`, `src/` | Đuôi `.py`, `manage.py`, `wsgi.py`, `asgi.py`, import `FastAPI`/`Flask`/`Django` | `8000` (Flask: `5000`) |
| **`DockerfileInspector`** | `Dockerfile`, `docker/Dockerfile` | Bất kỳ vị trí cấu hình nào | Parse `EXPOSE <port>`, `FROM <baseImage>` | Ưu tiên port từ `EXPOSE` |

Điểm khởi đầu đề xuất cho mỗi cặp appRoot/stack: manifest phù hợp +40, entry point hoặc start command +40, cấu trúc/mã nguồn phù hợp +20 (mỗi nhóm tính một lần). Ngưỡng nhận diện là 60/100. Dockerfile có sẵn tạo candidate custom ngay cả khi chưa nhận diện được ngôn ngữ. Ghi đường dẫn làm chứng cứ cho mỗi tín hiệu. Phân biệt *nhận diện được ngôn ngữ* với *đủ dữ liệu để build và chạy*.

Nếu có `appRoot` trong lệnh, chỉ xét ứng dụng đã chọn; truyền field tùy chọn này từ request tạo deployment sang lệnh analyzer. Nếu chỉ một root đủ điều kiện, chọn root đó. Hai root deployable hoặc hai stack cùng điểm cao nhất trong một root thì trả `AMBIGUOUS_PROJECT` cùng candidate và tín hiệu; caller có thể gửi lệnh mới kèm lựa chọn. Với hòa stack trong cùng root, cần thêm lựa chọn stack hoặc Dockerfile rõ ràng. Dockerfile và stack đã nhận diện trong cùng root có thể dùng chung: Dockerfile quyết định build mode, detector cung cấp metadata.

Extractor đọc runtime, framework, build tool và port từ ứng dụng đã chọn. Ưu tiên port hợp lệ trong Dockerfile của runtime stage, sau đó đến cấu hình ứng dụng và mặc định framework. Ghi warning khi phải dùng mặc định hoặc có nhiều cổng khả dĩ. Repo rỗng trả `EMPTY_REPOSITORY`; thiếu stack hỗ trợ trả `UNSUPPORTED_STACK`. Với generated config, chỉ hoàn tất nếu xác định được cách build/chạy; tránh đưa dev server thành mặc định production.

## Phase 4 — Tích hợp và kiểm chứng

Đổi tên consumer theo lệnh `AnalysisRequestedEvent`; chuyển đủ snapshot, commit, storage path, execution và lựa chọn ứng dụng vào use case. Đưa reader, detector, persistence và publisher vào luồng Kafka và REST theo quy tắc ở trên.

| Bài kiểm tra | Bằng chứng nghiệm thu |
|---|---|
| Detector và monorepo | Fixture Maven/Spring Boot Java 21 port 9090; Gradle với `docker/Dockerfile` port 8085; Next.js với pnpm và Node 20; FastAPI; Dockerfile-only; repo rỗng. Repo Java + Node báo hai candidate, chọn appRoot trả đúng context. Thứ tự duyệt file khác nhau vẫn cho cùng kết quả. |
| Storage | Cùng snapshot từ local fixture và object storage cho cùng kết quả. Sau thành công hoặc lỗi, fixture local vẫn còn, temp riêng được dọn. Archive thoát root, chứa link hoặc vượt quota bị từ chối. |
| PostgreSQL | Dùng Testcontainers chạy V1 có dữ liệu rồi migrate V2, Hibernate validate; đọc lại job lịch sử và job mới. So sánh nguyên buildPlan, warnings, score, signals và execution ID sau restart. |
| Kafka và phục hồi | Broker thật. Dừng worker sau claim, chạy hai replica nhận cùng command ID, ngắt publish sau DB commit rồi phục hồi. Đối chiếu một kết quả nghiệp vụ, cùng terminal event ID khi phát lại và một lần chuyển stage ở orchestrator. |
| Contract và REST | Event cũ còn đọc được. POST thủ công phân tích đúng snapshot thuộc project, GET tương thích và không mở build. Pipeline event sai execution không làm deployment đi tiếp. |
| End-to-end | Cho **source tạo hai snapshot**: một có Dockerfile, một cần generated config. Qua analyzer và deployment tới build worker, đối chiếu snapshot/commit, appRoot, context, mode, port và path/config tại **đầu nhận build**. Lưu job ID, deployment ID và kết quả đối chiếu cho từng trường hợp. |

**Thứ tự giao PR:** PR 1 chốt Phase 0, domain/schema tối thiểu và contract test cho một fixture đi đến build. PR 2 hoàn thiện reader và các detector. PR 3 hoàn thiện claim/replay, tích hợp worker và chạy nghiệm thu xuyên service. Khi source thật còn thiếu, báo riêng kết quả fixture và dependency chưa hoàn tất.

Chạy các lệnh sau từ gốc repo và ghi lại test đã chạy, test bị skip cùng nguyên nhân. Compose config chỉ xác minh cấu hình.

```powershell
mvn -B -pl analyzer-service -am test
mvn -B -pl shared/event-contracts,source-service,analyzer-service,build-service,deployment-service -am verify
docker compose config -q
git diff --check
```
