# Kế hoạch triển khai `source-service` (Source Code Fetching & Snapshot Management)

Tài liệu này mô tả kiến trúc, các luồng xử lý chi tiết và lộ trình triển khai hoàn chỉnh cho **`source-service`** — microservice mở đầu của nền tảng **Source2Deploy**, chịu trách nhiệm tiếp nhận mã nguồn từ Git repository, đóng gói artifact/workspace và phát sự kiện cho `analyzer-service` & `build-service`.

---

## 1. Phạm vi & Trách nhiệm

| Thành phần | Trách nhiệm |
|---|---|
| **Quản lý Repository (`source_repositories`)** | Lưu cấu hình tĩnh của repo theo `project_id`, quản lý bare git mirror cache và chính sách `auto_sync_enabled`. |
| **Tiếp nhận & Snapshot mã nguồn (`sources`)** | Thực thi clone/fetch theo branch hoặc commit, ghi nhận `commit_hash`, `storage_type`, `storage_path`, `archive_checksum`, `size_bytes` và vòng đời `PENDING -> FETCHING -> READY / FAILED / EXPIRED`. |
| **Theo dõi từng bước (`source_fetch_steps`)** | Ghi nhận tiến độ và thời gian từng bước (`VALIDATE_URL` $\rightarrow$ `RESOLVE_CREDENTIAL` $\rightarrow$ `GIT_CLONE` $\rightarrow$ `CHECKOUT_COMMIT` $\rightarrow$ `PACK_ARCHIVE` $\rightarrow$ `UPLOAD_ARTIFACT`). |
| **Nhận Webhook (`source_webhook_deliveries`)** | Tiếp nhận webhook GitHub/GitLab, xác thực chữ ký HMAC, chống xử lý trùng (`delivery_id`) và tự động kích hoạt fetch khi có `git push`. |
| **Đảm bảo Event-Driven (`outbox_events`)** | Lưu sự kiện `SourceFetchedEvent` / `SourceFetchFailedEvent` cùng transaction DB (Transactional Outbox) trước khi đẩy lên Kafka topic `source.events`. |

---

## 2. Sơ đồ quan hệ Entity (`source_db`)

```mermaid
erDiagram
    source_repositories ||--o{ sources : "1..N snapshots"
    sources ||--o{ source_fetch_steps : "1..N steps"
    source_repositories ||--o{ source_webhook_deliveries : "1..N webhooks"
    source_webhook_deliveries }o--o| sources : "0..1 triggers"
    sources ||--o{ outbox_events : "aggregate_id (logic)"

    source_repositories {
        UUID id PK
        UUID project_id "Tham chiếu project-service"
        VARCHAR provider "GITHUB | GITLAB | BITBUCKET | ARCHIVE"
        VARCHAR repository_url
        VARCHAR default_branch
        UUID github_connection_id "Tham chiếu credential"
        VARCHAR mirror_path
        VARCHAR last_synced_commit
        TIMESTAMPTZ last_synced_at
        BOOLEAN auto_sync_enabled
        VARCHAR status "ACTIVE | DISCONNECTED | ARCHIVED"
    }

    sources {
        UUID id PK
        UUID source_repository_id FK
        UUID project_id "Tham chiếu project-service"
        UUID deployment_id "Tham chiếu deployment-service"
        UUID correlation_id
        VARCHAR provider
        VARCHAR repository_url
        VARCHAR branch
        VARCHAR commit_hash
        VARCHAR status "PENDING | FETCHING | READY | FAILED | EXPIRED"
        VARCHAR storage_type "LOCAL | SHARED_VOLUME | S3"
        VARCHAR storage_path
        VARCHAR archive_checksum
        BIGINT size_bytes
        TEXT error_message
        TIMESTAMPTZ fetched_at
        TIMESTAMPTZ expires_at
    }

    source_fetch_steps {
        UUID id PK
        UUID source_id FK
        VARCHAR step_name
        VARCHAR status "PENDING | RUNNING | SUCCEEDED | FAILED | SKIPPED"
        TIMESTAMPTZ started_at
        TIMESTAMPTZ completed_at
        BIGINT duration_ms
        TEXT message
    }

    source_webhook_deliveries {
        UUID id PK
        UUID source_repository_id FK
        VARCHAR delivery_id UK
        VARCHAR provider
        VARCHAR event_type
        VARCHAR ref_branch
        VARCHAR commit_hash
        BOOLEAN signature_valid
        VARCHAR processing_status "RECEIVED | PROCESSED | IGNORED | FAILED"
        UUID snapshot_id FK
        TEXT payload_summary
        TEXT error_message
        TIMESTAMPTZ received_at
    }

    outbox_events {
        UUID id PK
        VARCHAR aggregate_type
        UUID aggregate_id
        VARCHAR event_type
        VARCHAR topic
        TEXT payload
        VARCHAR status "PENDING | PUBLISHED | FAILED"
        INT retry_count
        TIMESTAMPTZ created_at
        TIMESTAMPTZ published_at
    }
```

---

## 3. Các luồng xử lý chi tiết

### 3.1. Luồng End-to-End Choreography trong hệ thống

Khi chuyển từ mô hình hiện tại (`deployment-service` $\rightarrow$ `analyzer-service` trực tiếp) sang mô hình có `source-service` đứng đầu:

```mermaid
sequenceDiagram
    autonumber
    participant Client as "Client / API Gateway"
    participant DeploySvc as "deployment-service"
    participant Kafka as "Apache Kafka"
    participant SourceSvc as "source-service"
    participant ProjectSvc as "project-service"
    participant Storage as "Shared Volume / S3"
    participant AnalyzerSvc as "analyzer-service"
    participant BuildSvc as "build-service"

    Client->>DeploySvc: "POST /api/v1/deployments"
    DeploySvc->>Kafka: "Publish DeploymentStartedEvent (deployment.events)"

    Kafka->>SourceSvc: "Consume DeploymentStartedEvent"
    SourceSvc->>SourceSvc: "Tạo SourceSnapshot (PENDING -> FETCHING)"

    opt "Private Repository (có githubConnectionId)"
        SourceSvc->>ProjectSvc: "Internal API lấy short-lived access token"
        ProjectSvc-->>SourceSvc: "Trả token"
    end

    SourceSvc->>SourceSvc: "git clone / fetch + checkout commit"
    SourceSvc->>Storage: "Đóng gói .tar.gz & upload artifact"
    SourceSvc->>SourceSvc: "Lưu READY + OutboxEvent (cùng Transaction)"
    SourceSvc->>Kafka: "Outbox Relay phát SourceFetchedEvent (source.events)"

    alt "Fetch thất bại"
        SourceSvc->>Kafka: "Phát SourceFetchFailedEvent (source.events)"
        Kafka->>DeploySvc: "Cập nhật Deployment -> FAILED"
    end

    Kafka->>AnalyzerSvc: "Consume SourceFetchedEvent"
    AnalyzerSvc->>Storage: "Đọc/giải nén code từ storagePath"
    AnalyzerSvc->>Kafka: "Phát AnalysisCompletedEvent (analysis.events)"

    Kafka->>DeploySvc: "Consume AnalysisCompletedEvent"
    DeploySvc->>Kafka: "Phát BuildRequestedEvent (kèm storagePath/commitHash)"
    Kafka->>BuildSvc: "Consume BuildRequestedEvent & build Docker image"
```

---

### 3.2. Luồng bên trong `source-service`: Thực thi nhận mã nguồn (6 bước)

Tương ứng với `FetchStepName` và `SourceSnapshot`:

```mermaid
flowchart TD
    Start(["Nhận lệnh FetchSourceCommand / Kafka Event"]) --> CreateSnap["Tạo SourceSnapshot (PENDING) & lưu DB"]
    CreateSnap --> ReturnAccepted["Nếu HTTP: trả 202 Accepted + snapshotId"]
    CreateSnap --> AsyncWorker["Virtual Thread Worker: startFetching() -> FETCHING"]

    AsyncWorker --> Step1["Bước 1: VALIDATE_URL<br/>Kiểm tra URL hợp lệ, chống SSRF"]
    Step1 -->|Lỗi| Fail["markFailed(error) + Outbox SourceFetchFailedEvent"]
    Step1 -->|OK| Step2{"Bước 2: RESOLVE_CREDENTIAL<br/>Có githubConnectionId?"}

    Step2 -->|Không| SkipCred["StepStatus = SKIPPED"]
    Step2 -->|Có| GetToken["Gọi project-service lấy token"]
    GetToken -->|Lỗi 401/403| Fail
    GetToken -->|OK| Step3
    SkipCred --> Step3

    Step3["Bước 3: GIT_CLONE<br/>Shallow clone (--depth 1) hoặc fetch từ mirror_path"] -->|Lỗi mạng/timeout/404| Fail
    Step3 -->|OK| Step4["Bước 4: CHECKOUT_COMMIT<br/>Checkout branch/commit & lấy commitHash thực"]
    Step4 -->|Sai branch/commit| Fail
    Step4 -->|OK| Step5["Bước 5: PACK_ARCHIVE<br/>Nén .tar.gz (bỏ .git), tính SHA-256 & sizeBytes"]
    Step5 -->|OK| Step6["Bước 6: UPLOAD_ARTIFACT<br/>Đẩy lên S3 hoặc Shared Volume"]
    Step6 -->|Lỗi storage| Fail

    Step6 -->|OK| Ready["markReady(commitHash, storageType, storagePath, checksum, sizeBytes, expiresAt)"]
    Ready --> SaveTx["Lưu DB (SourceSnapshot + Steps + OutboxEvent) trong 1 Transaction"]
    SaveTx --> End(["Hoàn tất"])
```

---

### 3.3. Luồng Webhook Auto-Deploy (`GitHub` $\rightarrow$ `source-service`)

```mermaid
sequenceDiagram
    autonumber
    participant GH as "GitHub Webhook"
    participant GW as "gateway-service"
    participant SourceSvc as "source-service"
    participant DB as "source_db"
    participant Kafka as "Apache Kafka"

    GH->>GW: "POST /api/v1/sources/webhooks/github (X-GitHub-Delivery, X-Hub-Signature-256)"
    GW->>SourceSvc: "Forward request (public webhook endpoint)"
    SourceSvc->>DB: "Kiểm tra delivery_id đã tồn tại chưa"

    alt "Trùng delivery_id"
        SourceSvc-->>GH: "200 OK (Already processed - idempotent)"
    else "Delivery mới"
        SourceSvc->>SourceSvc: "Verify HMAC-SHA256 signature"
        alt "Chữ ký sai"
            SourceSvc->>DB: "Lưu SourceWebhookDelivery (FAILED, signature_valid=false)"
            SourceSvc-->>GH: "401 Unauthorized"
        else "Chữ ký hợp lệ"
            SourceSvc->>DB: "Tìm SourceRepo theo repository_url"
            alt "event=ping hoặc auto_sync_enabled=false hoặc khác branch"
                SourceSvc->>DB: "Lưu SourceWebhookDelivery (IGNORED)"
                SourceSvc-->>GH: "202 Accepted (Ignored)"
            else "event=push hợp lệ"
                SourceSvc->>SourceSvc: "Tạo SourceSnapshot (PENDING) + lưu SourceWebhookDelivery (PROCESSED)"
                SourceSvc->>Kafka: "Kích hoạt worker fetch code & phát SourceFetchedEvent"
                SourceSvc-->>GH: "202 Accepted"
            end
        end
    end
```

---

### 3.4. Luồng Transactional Outbox & Dọn dẹp Workspace hết hạn

```mermaid
flowchart LR
    subgraph OutboxRelay["Outbox Relay Worker (@Scheduled)"]
        O1["Query outbox_events WHERE status = 'PENDING' ORDER BY created_at"] --> O2["Gửi message lên Kafka topic"]
        O2 -->|Thành công| O3["Cập nhật status = 'PUBLISHED', published_at = now()"]
        O2 -->|Lỗi| O4["Tăng retry_count; nếu vượt ngưỡng -> status = 'FAILED'"]
    end

    subgraph CleanupJob["Workspace Cleanup Worker (@Scheduled)"]
        C1["Query sources WHERE status = 'READY' AND expires_at < now()"] --> C2["Xóa file/thư mục tại storage_path"]
        C2 --> C3["Gọi snapshot.markExpired() -> status = 'EXPIRED'"]
    end
```

---

## 4. Kế hoạch triển khai chi tiết theo Phase

### Phase 1: Hoàn thiện tầng Persistence & Hợp nhất với `feat/oauth2.1`
**Mục tiêu:** Đồng bộ `source-service` vào kiến trúc chung và hoàn thiện repository/adapter cho các bảng mới.

- [ ] **Hợp nhất nhánh & xử lý xung đột cấu hình:**
  - Đổi cổng `source-service` từ `8089` sang `8090` (vì `8089` đang dùng bởi `auth-service` trên nhánh `feat/oauth2.1`).
  - Cập nhật `source-service/src/main/java/.../SecurityConfig.java` dùng `BackendResourceSecurity` từ `shared/resource-security` (bảo vệ `/api/v1/sources/**`, mở riêng `/api/v1/sources/webhooks/**` nếu nhận webhook từ GitHub).
  - Thêm route `/api/v1/sources/**` trong `gateway-service/src/main/resources/application.yml`, thêm `gateway-key-source-service` trong `docker-compose.yml` và khai báo rule `source:clone` / `source:read` cho `/api/v1/sources/**` trong `ApiPermissions.java`.
- [ ] **Hoàn thiện Repository & Adapter cho các entity đã tạo:**
  - Tạo Domain Repository interfaces: `SourceRepoRepository`, `SourceWebhookDeliveryRepository`.
  - Tạo Spring Data JPA repositories: `SpringDataSourceRepoRepository`, `SpringDataWebhookDeliveryRepository`, `SpringDataOutboxEventRepository`.
  - Tạo Persistence Adapters tương ứng.
- [ ] **Kiểm thử Phase 1:** Viết Testcontainers PostgreSQL test xác nhận Flyway `V1__init_sources.sql` + `V2__extend_sources_schema.sql` chạy sạch và `hibernate.ddl-auto: validate` pass 100%.

---

### Phase 2: Chuẩn hóa Event Contracts & Nối Kafka Choreography
**Mục tiêu:** Đưa `source-service` vào đúng vị trí mắt xích đầu tiên của pipeline deploy.

- [ ] **Mở rộng `shared/event-contracts`:**
  - Thêm `SOURCE_EVENTS = "source.events"` và `SOURCE_EVENTS_DLT = "source.events.DLT"` vào `KafkaTopics.java`.
  - Tạo typed event records:
    - `SourceFetchedEvent(UUID sourceId, UUID deploymentId, UUID projectId, String repositoryUrl, String branch, String commitHash, String storageType, String storagePath, String archiveChecksum, Long sizeBytes, Instant fetchedAt)`
    - `SourceFetchFailedEvent(UUID sourceId, UUID deploymentId, UUID projectId, String repositoryUrl, String branch, String errorMessage, Instant failedAt)`
- [ ] **Kafka Consumer & Outbox Relay trong `source-service`:**
  - Tạo `DeploymentStartedConsumer` lắng nghe `KafkaTopics.DEPLOYMENT_EVENTS` (`DeploymentStartedEvent`) để kích hoạt `FetchSourceUseCase`.
  - Tạo `OutboxEventPublisher` + `OutboxRelayScheduler` thay thế việc gọi `kafkaTemplate.send(...)` trực tiếp trong `KafkaSourceEventPublisher`.
- [ ] **Cập nhật downstream (`analyzer-service` & `deployment-service`):**
  - `analyzer-service`: chuyển consumer sang lắng nghe `SourceFetchedEvent` trên `source.events` thay vì `DeploymentStartedEvent`.
  - `deployment-service` (`DeploymentChoreographyConsumer`): lắng nghe `SourceFetchFailedEvent` để đánh dấu deployment `FAILED` khi lấy code lỗi; truyền `storagePath` vào `BuildRequestedEvent` (nếu cần `build-service` đọc trực tiếp artifact).

---

### Phase 3: Lõi Clone/Fetch Git thật & Lưu trữ Artifact
**Mục tiêu:** Thay thế logic stub hiện tại bằng quy trình nhận mã nguồn thực tế, an toàn và bất đồng bộ.

- [ ] **Tạo Output Ports ở tầng Application:**
  - `GitFetchPort` (clone/fetch repo, resolve `HEAD` commit hash, hỗ trợ shallow clone & mirror cache).
  - `GitCredentialPort` (gọi internal API sang `project-service` theo `githubConnectionId` để lấy short-lived token cho private repo).
  - `ArtifactStoragePort` (nén `.tar.gz`, tính SHA-256, lưu ra Shared Volume hoặc S3/MinIO, trả về `StorageResult(storageType, storagePath, checksum, sizeBytes)`).
- [ ] **Implement `GitCliAdapter` an toàn (Java 21):**
  - Dùng `ProcessBuilder` truyền tham số dạng mảng (tuyệt đối không qua `sh -c` để tránh Command Injection).
  - Bắt buộc các cờ an toàn: `-c core.symlinks=false`, `-c protocol.file.allow=never`, `--depth 1`, `--single-branch`, kèm timeout (VD: 120s) và giới hạn kích thước repo.
  - Không ghi access token vào `repositoryUrl` lưu DB hoặc log (dùng `GIT_ASKPASS` hoặc header tạm trong memory).
- [ ] **Chuyển API sang bất đồng bộ (Async):**
  - `POST /api/v1/sources/fetch` lưu `SourceSnapshot` trạng thái `PENDING`, đẩy việc fetch sang Virtual Thread worker (`CompletableFuture` / `ExecutorService`), trả về `202 Accepted`.
  - Cập nhật `SourceFetchStep` (`start` $\rightarrow$ `succeed`/`fail`/`skip`) sau mỗi bước để API `GET /api/v1/sources/{id}` trả được tiến độ chi tiết.

---

### Phase 4: GitHub Webhook & Auto-Sync
**Mục tiêu:** Cho phép hệ thống tự động nhận code mới khi developer `git push`.

- [ ] **API Webhook:**
  - Tạo `WebhookController` với endpoint `POST /api/v1/sources/webhooks/github`.
  - Đọc raw body để verify `X-Hub-Signature-256` bằng HMAC-SHA256.
  - Kiểm tra `X-GitHub-Delivery` trong `source_webhook_deliveries` để đảm bảo idempotency.
- [ ] **Điều phối Auto-Sync:**
  - Khi nhận sự kiện `push` khớp `default_branch` và `SourceRepo.isAutoSyncEnabled() == true`: tạo `SourceSnapshot`, cập nhật `SourceRepo.recordSync(...)` và phát event kích hoạt pipeline.

---

### Phase 5: Dọn dẹp tài nguyên, Observability & Testing toàn diện
**Mục tiêu:** Đảm bảo service vận hành ổn định trên môi trường container/cloud.

- [ ] **Cleanup Scheduler:** Job định kỳ quét `sources` có `status = READY` và `expires_at < now()`, xóa file/object trên storage và gọi `markExpired()`.
- [ ] **Metrics & Logging:** Gắn `X-Correlation-ID` vào MDC log, thêm metric thời gian clone/kích thước repo cho Actuator/Prometheus.
- [ ] **Bộ test hoàn chỉnh:**
  - Unit test: `SourceSnapshotTest`, `SourceRepoTest`, `SourceApplicationServiceTest` (mock `GitFetchPort`, `ArtifactStoragePort`).
  - Integration test: Testcontainers (PostgreSQL + Kafka) kiểm tra full flow từ `DeploymentStartedEvent` $\rightarrow$ `SourceFetchedEvent` / `SourceFetchFailedEvent`.
  - Security test: kiểm tra reject URL độc hại (`file://`, internal IP/SSRF), sai HMAC webhook, và bảo vệ endpoint qua Gateway.
