# Kế hoạch triển khai `analyzer-service` (Source Code Analysis & Build Configuration Generator)

Tài liệu này mô tả kiến trúc, các luồng xử lý, quy tắc nhận diện tech stack và lộ trình triển khai hoàn chỉnh cho **`analyzer-service`** (cổng `8083`, DB `analyzer_db`) trong nền tảng **Source2Deploy**.

---

## 1. Mục tiêu & Vai trò trong Pipeline

`analyzer-service` là worker bước 2 (`SOURCE_ANALYSIS`) sau `source-service` và trước `build-service`:

- Nhận lệnh `AnalysisRequestedEvent` từ `deployment-service` trên topic `analysis.events` (chứa `commandId`, `deploymentId`, `stageExecutionId`, `sourceSnapshotId`, `storagePath`).
- Tải và giải nén gói mã nguồn `.tar.gz` từ **MinIO / AWS S3** (hoặc thư mục local khi dev/test).
- Phân tích cây thư mục thật để phát hiện: **ngôn ngữ**, **framework**, **runtime version**, **build tool**, **cổng ứng dụng (`port`)**, **đường dẫn `Dockerfile`** (nếu có sẵn) hoặc sinh **`BuildConfiguration`** để `build-service` tự tạo Dockerfile.
- Lưu kết quả vào `analyzer_db` (idempotent theo `commandId`) và trả `AnalysisCompletedEvent` hoặc `AnalysisFailedEvent` kèm `stageExecutionId` về cho `deployment-service`.

---

## 2. Sơ đồ luồng xử lý

### 2.1. Luồng giao tiếp với Orchestrator & Storage

```mermaid
sequenceDiagram
    autonumber
    participant DeployOrch as "deployment-service"
    participant Kafka as "Apache Kafka (analysis.events)"
    participant Analyzer as "analyzer-service"
    participant Storage as "MinIO / AWS S3"
    participant DB as "PostgreSQL (analyzer_db)"

    DeployOrch->>Kafka: "Publish AnalysisRequestedEvent (commandId, deploymentId, stageExecutionId, storagePath)"
    Kafka->>Analyzer: "Consume AnalysisRequestedEvent"
    Analyzer->>DB: "Kiểm tra AnalysisJob theo commandId (Idempotency)"

    alt "Đã xử lý trước đó"
        Analyzer->>Kafka: "Phát lại kết quả đã commit (Completed / Failed)"
    else "Lệnh mới"
        Analyzer->>DB: "Lưu AnalysisJob (status = ANALYZING)"
        Analyzer->>Storage: "Tải archive .tar.gz theo storagePath"
        Analyzer->>Analyzer: "Giải nén an toàn (chống Tar Slip) & chạy StackDetectors"

        alt "Phân tích thành công"
            Analyzer->>DB: "Lưu AnalysisResult + BuildConfiguration (COMPLETED)"
            Analyzer->>Kafka: "Publish AnalysisCompletedEvent (join ack)"
        else "Lỗi tải / giải nén / không hỗ trợ"
            Analyzer->>DB: "Lưu errorCode + errorMessage (FAILED)"
            Analyzer->>Kafka: "Publish AnalysisFailedEvent (join ack)"
        end

        Analyzer->>Analyzer: "Dọn dẹp thư mục tạm (finally)"
    end
```

### 2.2. Luồng nhận diện Project & Tech Stack bên trong `analyzer-service`

Thay vì kiểm tra cứng từng file cấu hình (`if (pom.xml) ... else if (package.json) ...`), hệ thống tách thành **3 lớp độc lập**:
1. **`RepositoryScanner`** quét cây thư mục **1 lần duy nhất** ra `RepositoryIndex` (danh sách file, thống kê đuôi mở rộng `.java`/`.ts`/`.py`..., cấu trúc thư mục, file cấu hình, Dockerfile).
2. **Các class `ProjectTypeDetector` độc lập** (`JavaProjectDetector`, `NodeProjectDetector`, `PythonProjectDetector`,...) tự chấm điểm tin cậy (`confidenceScore` 0–100) dựa trên **nhiều nhóm tín hiệu** (file cấu hình + cấu trúc thư mục + mã nguồn/entry point).
3. **`StackMetadataExtractor` & `BuildConfigurationGenerator`** đào sâu chi tiết (framework, runtime version, build tool, port, `BuildConfiguration`) cho loại project thắng cuộc.

```mermaid
flowchart TD
    Start(["Thư mục mã nguồn đã giải nén"]) --> Scan["1. RepositoryScanner<br/>Quét 1 lần ra RepositoryIndex (file list, extension counts, cấu trúc)"]
    Scan --> CheckEmpty{"Thư mục rỗng?"}
    CheckEmpty -->|Có| FailEmpty["FAILED: EMPTY_REPOSITORY"]
    CheckEmpty -->|Không| Docker["2. DockerfileInspector<br/>Tìm Dockerfile & parse EXPOSE port"]

    Docker --> Detectors["3. Chạy song song/tuần tự các ProjectTypeDetector độc lập"]
    Detectors --> JavaD["JavaProjectDetector<br/>(pom/gradle + src/main/java + *.java + @SpringBootApplication)"]
    Detectors --> NodeD["NodeProjectDetector<br/>(package.json/tsconfig + *.ts/*.js + entry/config)"]
    Detectors --> PyD["PythonProjectDetector<br/>(pyproject/requirements + *.py + manage.py/FastAPI/Flask)"]
    Detectors --> CustomD["CustomDockerDetector<br/>(chỉ có Dockerfile)"]

    JavaD --> Resolver["4. ProjectTypeResolver<br/>Chọn candidate có confidenceScore cao nhất & ghi nhận cảnh báo monorepo"]
    NodeD --> Resolver
    PyD --> Resolver
    CustomD --> Resolver

    Resolver -->|Không đạt ngưỡng| FailUnsupported["FAILED: UNSUPPORTED_STACK"]
    Resolver -->|Đã xác định loại project| Extractor["5. StackMetadataExtractor theo ngôn ngữ<br/>Trích xuất framework, runtime version, buildTool, port"]
    Extractor --> GenConfig["6. BuildConfigurationGenerator<br/>Ưu tiên port: EXPOSE -> app config -> framework default"]
    GenConfig --> Output(["Trả AnalysisResult + BuildConfiguration + confidenceScore + signals"])
```

---

## 3. Thiết kế Schema (`V2__extend_analysis_jobs.sql`) & Domain Model

### 3.1. Migration Flyway `V2__extend_analysis_jobs.sql`

Bổ sung vào bảng `analysis_jobs` (giữ tương thích dữ liệu V1):

```sql
ALTER TABLE analysis_jobs
    ADD COLUMN IF NOT EXISTS source_snapshot_id UUID,
    ADD COLUMN IF NOT EXISTS stage_execution_id UUID,
    ADD COLUMN IF NOT EXISTS storage_path VARCHAR(512),
    ADD COLUMN IF NOT EXISTS has_existing_dockerfile BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS build_configuration TEXT,
    ADD COLUMN IF NOT EXISTS error_code VARCHAR(100),
    ADD COLUMN IF NOT EXISTS error_message TEXT;

CREATE INDEX IF NOT EXISTS idx_analysis_jobs_project_id ON analysis_jobs(project_id);
CREATE INDEX IF NOT EXISTS idx_analysis_jobs_snapshot_id ON analysis_jobs(source_snapshot_id)
    WHERE source_snapshot_id IS NOT NULL;
```

### 3.2. Domain Model cập nhật (`domain/model/`)
- **`AnalysisStatus` (Enum):** `PENDING`, `ANALYZING`, `COMPLETED`, `FAILED` (thay thế `String status`).
- **`AnalysisJob` (Aggregate Root):**
  - Bổ sung `sourceSnapshotId`, `stageExecutionId`, `storagePath`, `hasExistingDockerfile`, `buildConfiguration` (`BuildConfiguration`), `errorCode`, `errorMessage`.
  - Cập nhật `complete(AnalysisResult result, BuildConfiguration buildConfig, boolean hasExistingDockerfile)` và `fail(String errorCode, String errorMessage)` để lưu đầy đủ nguyên nhân lỗi.
- **`BuildConfiguration` (đã có sẵn, đưa vào sử dụng thật):**
  - `baseImage`, `buildCommand`, `runCommand`, `targetPort`, `buildArgs` (serialize dạng JSON vào cột `build_configuration`).

---

## 4. Thiết kế đa tín hiệu cho từng `ProjectTypeDetector`

Mỗi class nhận diện cài đặt interface:

```java
public interface ProjectTypeDetector {
    String language();
    Optional<DetectionCandidate> detect(RepositoryIndex index);
}
```

### Ma trận chấm điểm đa tín hiệu (không phụ thuộc duy nhất vào file cấu hình)

| Class Detector | Tín hiệu Cấu hình (Build/Config) | Tín hiệu Cấu trúc thư mục | Tín hiệu Mã nguồn / Entry Point | Port mặc định |
|---|---|---|---|---|
| **`JavaProjectDetector`** | `pom.xml`, `build.gradle`, `build.gradle.kts`, `mvnw`, `gradlew` | `src/main/java`, `src/main/resources/application.yml` | Đuôi `.java`/`.kt`, tìm `@SpringBootApplication`, `public static void main` | `8080` (hoặc `server.port`) |
| **`NodeProjectDetector`** | `package.json`, `tsconfig.json`, `pnpm-lock.yaml`, `yarn.lock`, `.nvmrc` | `src/`, `pages/`, `app/` | Đuôi `.ts`/`.tsx`/`.js`/`.jsx`, `next.config.*`, `vite.config.*`, `nest-cli.json` | `3000` (Vite: `5173`) |
| **`PythonProjectDetector`** | `pyproject.toml`, `requirements.txt`, `Pipfile`, `setup.py`, `poetry.lock` | `app/`, `src/` | Đuôi `.py`, `manage.py`, `wsgi.py`, `asgi.py`, import `FastAPI`/`Flask`/`Django` | `8000` (Flask: `5000`) |
| **`DockerfileInspector`** | `Dockerfile`, `docker/Dockerfile` | Bất kỳ vị trí cấu hình nào | Parse `EXPOSE <port>`, `FROM <baseImage>` | Ưu tiên port từ `EXPOSE` |

> **Lợi ích:**
> - **Mở rộng dễ (Open/Closed Principle):** Sau này thêm Go, .NET hay Rust chỉ cần viết thêm 1 class `GoProjectDetector` / `DotNetProjectDetector` mà không sửa code cũ.
> - **Xử lý được repo thiếu file cấu hình hoặc monorepo:** Repo chỉ có file `.java`/`.py` vẫn nhận diện được (với `confidenceScore` thấp hơn và ghi cảnh báo); repo có cả backend Java + frontend Node sẽ ghi nhận cả 2 tín hiệu và chọn chính xác theo điểm số.

### Quy tắc an toàn khi đọc & giải nén mã nguồn
- **Chống Tar Slip / Path Traversal:** Mọi entry trong `.tar.gz` phải kiểm tra `entryPath.normalize().startsWith(extractRoot.normalize())`, bỏ qua symlink (`entry.isSymbolicLink()`).
- **Giới hạn tài nguyên:** Chặn giải nén vượt quá giới hạn dung lượng (VD: `maxExtractBytes = 200 MB`) và số lượng file tối đa (chống decompression bomb).
- **Không thực thi mã người dùng:** `analyzer-service` chỉ **đọc tĩnh** (static file inspection — parse XML/JSON/text), tuyệt đối không chạy `mvn`, `npm` hay `python` trong quá trình phân tích.

---

## 5. Kế hoạch triển khai chi tiết theo Phase

### Phase 1: Tích hợp `shared/service-base`, Domain, Schema V2 & DTO
- [ ] Thêm dependency `com.source2deploy:service-base` vào `analyzer-service/pom.xml` để tái sử dụng `ApiResponse`, `ErrorResponse`, `BaseGlobalExceptionHandler`, `BaseJpaEntity`, `ResourceNotFoundException`, `TransactionPort`, `@CurrentUser` và default `OpenAPI` (xóa `OpenApiConfig` lặp).
- [ ] Thêm enum `AnalysisStatus`, mở rộng `AnalysisJob` (`sourceSnapshotId`, `stageExecutionId`, `storagePath`, `hasExistingDockerfile`, `buildConfiguration`, `confidenceScore`, `errorCode`, `errorMessage`).
- [ ] Tạo `V2__extend_analysis_jobs.sql`, cập nhật `AnalysisJobJpaEntity` (kế thừa `BaseJpaEntity`) và `AnalysisJobPersistenceAdapter` (serialize/deserialize `BuildConfiguration` bằng `ObjectMapper`).
- [ ] Chuẩn hóa tầng Presentation: tạo `TriggerAnalysisRequest` (`@Valid`), `AnalysisJobResponse` trả về bọc trong `ApiResponse` dùng chung từ `service-base`.

### Phase 2: Đọc Artifact từ MinIO / AWS S3 (`SourceArtifactReaderPort`)
- [ ] Thêm `software.amazon.awssdk:s3` và `org.apache.commons:commons-compress` vào `analyzer-service/pom.xml`.
- [ ] Tạo output port `SourceArtifactReaderPort` (`Path extractSource(String storagePath)`).
- [ ] Implement `S3SourceArtifactReader` hỗ trợ:
  - `s3://<bucket>/<key>` $\rightarrow$ tải `.tar.gz` từ MinIO/AWS S3 bằng `S3Client` (dùng chung cấu hình `storage.s3.*` như `source-service`) và giải nén an toàn chống Tar Slip.
  - Đường dẫn local (cho dev/unit test hoặc workspace mount).
- [ ] Cập nhật `analyzer-service/src/main/resources/application.yml` và `docker-compose.yml` với biến `STORAGE_S3_*`.

### Phase 3: Bộ Detector đa tín hiệu & Metadata Extractor
- [ ] Tạo `RepositoryScanner` và `RepositoryIndex` (quét cây thư mục 1 lần, bỏ qua `.git`/`node_modules`/`target`/`dist`, thống kê extension & file cấu hình).
- [ ] Tạo interface `ProjectTypeDetector` (`Optional<DetectionCandidate> detect(RepositoryIndex index)`) và `ProjectTypeResolver` (chọn candidate điểm cao nhất, phát hiện cảnh báo monorepo).
- [ ] Implement các class nhận diện độc lập:
  - `JavaProjectDetector` + `JavaMetadataExtractor` (Maven/Gradle, Java version, Spring Boot, `server.port`).
  - `NodeProjectDetector` + `NodeMetadataExtractor` (`package.json`, `tsconfig.json`, lockfile, Next/Nest/Express/Vite).
  - `PythonProjectDetector` + `PythonMetadataExtractor` (`pyproject.toml`/`requirements.txt`, `manage.py`, FastAPI/Django/Flask).
  - `DockerfileInspector` (`Dockerfile`, `EXPOSE <port>`).
  - `BuildConfigurationGenerator` + `CompositeCodeAnalyzer`.
- [ ] Cập nhật `AnalysisApplicationService`: thay toàn bộ logic hardcode bằng gọi `SourceArtifactReaderPort` $\rightarrow$ `CompositeCodeAnalyzer`, bọc `try/catch/finally` để dọn thư mục tạm và gọi `fail(...)` + `publishAnalysisFailed(...)` khi lỗi.

### Phase 4: Chuẩn hóa Kafka Consumer / Producer
- [ ] Đổi tên `DeploymentStartedConsumer` $\rightarrow$ `AnalysisRequestedConsumer`, truyền đầy đủ `payload.storagePath()` vào `AnalysisApplicationService`.
- [ ] Trong `KafkaAnalysisEventPublisher`, dùng `.join()` khi gửi `AnalysisCompletedEvent` / `AnalysisFailedEvent` để đảm bảo broker xác nhận trước khi commit offset.
- [ ] Bổ sung `KafkaErrorHandlingConfig` (`DefaultErrorHandler` + `DeadLetterPublishingRecoverer` sang `analysis.events.DLT`).

### Phase 5: Kiểm thử (Unit & Integration Tests)
- [ ] **Unit test các Detector** (dùng `@TempDir` tạo fixture thật trên disk):
  - Maven + Spring Boot (`java.version = 21`, `server.port = 9090`).
  - Gradle + Spring Boot + custom `docker/Dockerfile` (`EXPOSE 8085`).
  - Node.js + Next.js (`pnpm-lock.yaml`, `engines.node = 20`).
  - Python + FastAPI (`requirements.txt`).
  - Repo rỗng / không nhận diện được stack $\rightarrow$ `FAILED` + `AnalysisFailedEvent`.
  - Archive chứa đường dẫn độc hại `../../etc/passwd` $\rightarrow$ chặn Tar Slip.
- [ ] **Integration Test PostgreSQL:** Thêm `analyzer-service/src/test/resources/docker-java.properties` (`api.version=1.44`) + `AnalysisPersistenceIntegrationTest` kiểm tra Flyway `V1 + V2`, Hibernate `validate`, idempotency theo `commandId` và đọc/ghi `BuildConfiguration`.

---

## 6. Lệnh kiểm chứng sau khi triển khai

```powershell
mvn -B -pl analyzer-service -am test
mvn -B -pl shared/event-contracts,source-service,analyzer-service,build-service,deployment-service -am test
docker compose config -q
```
