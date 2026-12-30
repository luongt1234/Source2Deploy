# Tổng quan Phần mềm & Luồng Hoạt động Source2Deploy

**Cập nhật** · 29/12/2026 (nhánh `master`)

Tài liệu này mô tả bức tranh tổng thể về **phần mềm Source2Deploy hiện có những gì**, **mỗi thành phần đang ở mức hoàn thiện nào** (chạy thật, chạy trên Docker sandbox, đang mô phỏng hay chưa xây dựng), và **toàn bộ các luồng đi chính của hệ thống**.

---

## 1. Phần mềm Source2Deploy hiện có những gì?

Source2Deploy hiện là một hệ thống **backend gồm 10 microservice Spring Boot (Java 21)** và **3 thư viện dùng chung**, đóng gói trong một Maven monorepo (`14 module`):

### A. Hạ tầng cổng vào & xác thực
| Thành phần | Cổng | Hiện có gì | Mức độ hiện tại |
|---|---|---|---|
| **API Gateway** (`gateway-service`) | `8080` | Định tuyến HTTP, CORS, xác thực OAuth2.1 JWT (`RS256` qua JWKS), gắn khóa chặng nội bộ (`X-S2D-Gateway-Key`) và `X-S2D-User-Subject`, fallback | **Chạy thật** *(chưa có Redis rate limiting, circuit breaker; route WS chưa có backend)* |
| **Auth Service** (`auth-service`) | `8089` | Authorization Server chuẩn OAuth2.1 / OIDC + PKCE, đăng ký, đăng nhập, khôi phục mật khẩu/xác minh email (SMTP), RBAC (`USER`/`ADMIN`, scopes, permissions), JWKS xoay vòng khóa, rate limit | **Hoàn thiện** |

### B. Quản lý dự án & lấy mã nguồn
| Thành phần | Cổng | Hiện có gì | Mức độ hiện tại |
|---|---|---|---|
| **Project Service** (`project-service`) | `8081` | Tạo/xem project cơ bản; danh mục nhiều repository theo `sourceKey` và cấp/thu hồi quyền theo từng repo (`/repositories`, `/grants`) | **Sơ khai** *(thiếu lọc theo owner, sửa/xóa, kết nối GitHub OAuth/App thật, chưa đồng bộ tự động grant sang `deployment-service`)* |
| **Source Service** (`source-service`) | `8090` | Clone Git thật, đóng gói snapshot `.tar.gz` bất biến lên MinIO/S3 (kèm SHA-256 checksum, kích thước, TTL `expiresAt`), outbox Kafka, nhận GitHub Webhook (xác thực HMAC-SHA256 + chống trùng `delivery_id`) | **Chạy thật** *(thiếu private Git credentials trong Vault, thiếu cleanup job dọn snapshot hết hạn)* |

### C. Phân tích, điều phối & build container
| Thành phần | Cổng | Hiện có gì | Mức độ hiện tại |
|---|---|---|---|
| **Analyzer Service** (`analyzer-service`) | `8083` | Phân tích tĩnh an toàn (không chạy code trong repo) cho **Java (Maven/Gradle), Node.js, Python, .NET, Go, Dockerfile, Docker Compose**; phân loại monorepo (ứng dụng, worker, thư viện, test, migration, tool, aggregator, unknown); giải quyết `buildContext`, `sourceModules`, `buildDependsOn`, `readyAfter`, fingerprint đầu vào cho incremental build; claim/lease trên DB | **Chạy thật** *(chưa có LLM enrichment/fallback)* |
| **Deployment Service** (`deployment-service`) | `8082` | **Bộ điều phối trung tâm**: (1) máy trạng thái luồng đơn `/api/v1/deployments`; (2) toàn bộ luồng nhiều service `/api/v1/release-groups` (monorepo & polyrepo, kiểm tra quyền theo project/repo, duyệt manifest, `Idempotency-Key`, scheduler giới hạn slot song song, build theo thay đổi `reuseFromGroupId`, chính sách `ALL_OR_NOTHING` & `PARTIAL`/`PARTIALLY_FAILED`, retry/cancel, rollout/rollback controls, inbox/outbox) | **Chạy thật** *(luồng đơn cũ vẫn lưu `deployment_env_vars` dạng plaintext)* |
| **Build Service** (`build-service`) | `8084` | Đã gộp `registry-service`; hàng đợi bền vững có lease/heartbeat/cancel; hỗ trợ 5 chế độ: `simulated` (mặc định), `local` (Docker Buildx), `isolated` (BuildKit rootless offline + quét **Trivy** + **SBOM CycloneDX** + **ký Ed25519**), `harbor` (robot auth + Bearer token refresh + kiểm tra immutability v2.0), `ecr` (luồng đơn); đối chiếu digest `@sha256:...` | **Chạy thật** *(thiếu template Dockerfile `.NET`/`Go`, `ecr` chưa nối cho release-group, chưa có registry GC)* |

### D. Cấp phát hạ tầng, rollout & giám sát
| Thành phần | Cổng | Hiện có gì | Mức độ hiện tại |
|---|---|---|---|
| **Infrastructure Service** (`infrastructure-service`) | `8086` | **(1) Luồng `release-groups` — Docker Sandbox thật**: xác minh chữ ký Ed25519 + digest trên registry + giữ image 7 ngày, cấp mạng bridge riêng & DNS nội bộ, HAProxy ingress (chỉ mở `PUBLIC`), đọc secret từ **Vault KV v2**, chạy migration **PostgreSQL** đã duyệt theo từng service, thu thập số liệu runtime. **(2) Luồng đơn `/api/v1/deployments`**: vẫn trả ARN AWS giả lập | **Docker Sandbox thật** *(chưa có Terraform / AWS ECS / Kubernetes thật)* |
| **Deploy Service** (`deploy-service`) | `8087` | **(1) Luồng `release-groups` — Sandbox Rollout thật**: khởi chạy theo thứ tự `readyAfter`, chờ readiness, nâng cấp chuyển HAProxy, rollback có xác minh về bản ổn định trước, hủy rollout, thử lại rollback. **(2) Luồng đơn `/api/v1/deployments`**: vẫn trả URL giả lập | **Docker Sandbox thật** *(chưa có AWS ECS Fargate / Kubernetes thật)* |
| **Monitoring Service** (`monitoring-service`) | `8088` | Ghi audit event vào bảng `deployment_logs`, ghi tiến độ `ReleaseBuildProgressEvent`, nhận cảnh báo `RolloutAlerts`, API `GET /api/v1/monitoring/logs/{deploymentId}` | **Sơ khai** *(thiếu chống trùng event, phân trang, phân quyền, lưu/stream raw build & runtime log, OpenTelemetry/Prometheus)* |

### E. Thư viện dùng chung & thành phần chưa có
- **3 thư viện dùng chung (`shared/`)**: `event-contracts` (hợp đồng sự kiện & manifest), `resource-security` (xác thực JWT, Gateway hop & quy tắc phân quyền API), `service-base` (`ApiResponse`, `MessageCode`, đa ngôn ngữ `vi`/`en`, exception handler, `CorrelationIdFilter`, `BaseJpaEntity`).
- **Chưa xây dựng**: **Frontend Web UI (React + TypeScript)**, triển khai **Cloud thật (Terraform / AWS ECS / Kubernetes)**, các tính năng mới ([Xuất gói triển khai tự chạy](features/deploy-bundle-export.md), [Khởi tạo Backing Services & Auto Config Binding](features/backing-services-provisioning.md)) và 8 hạng mục trong [Danh mục nợ kỹ thuật](tech-debt/README.md).

---

## 2. Sơ đồ kiến trúc tổng thể hệ thống

```mermaid
flowchart TB
    User["Người dùng / Client (Web / CLI)"] -->|"1. Đăng nhập OIDC + PKCE"| Auth["auth-service (8089)"]
    User -->|"2. Gọi API kèm Bearer JWT"| GW["gateway-service (8080)"]

    GW -->|"Hồ sơ & quyền (/users/me)"| Auth
    GW -->|"Quản lý dự án & repo"| Proj["project-service (8081)"]
    GW -->|"Tạo / duyệt / hủy / xem"| Dep["deployment-service (8082)"]
    GW -->|"Xem log"| Mon["monitoring-service (8088)"]

    Dep <-->|"Kafka (Inbox / Outbox)"| Kafka[["Apache Kafka"]]
    Kafka -->|"Audit, tiến độ & cảnh báo"| Mon

    Kafka <-->|"source.events"| Src["source-service (8090)"]
    Kafka <-->|"analysis / manifest.analysis"| Ana["analyzer-service (8083)"]
    Kafka <-->|"build / group.build / registry"| Bld["build-service (8084)"]
    Kafka <-->|"infrastructure / group.infrastructure"| Inf["infrastructure-service (8086)"]
    Kafka <-->|"deploy / group.rollout"| Dpl["deploy-service (8087)"]

    Src -->|"Git Clone / Webhook"| Git[("GitHub / Git Repo")]
    Src -->|"Lưu snapshot .tar.gz"| S3[("MinIO / S3")]
    S3 -->|"Đọc snapshot bất biến"| Ana
    S3 -->|"Đọc snapshot bất biến"| Bld

    Bld -->|"BuildKit / Trivy / SBOM / Ed25519"| Reg[("OCI Registry (Zot / Harbor / ECR)")]
    Inf -->|"Xác minh digest & hold"| Reg
    Inf -->|"Đọc secret KV v2"| Vault[("HashiCorp Vault")]
    Inf -->|"Cấp mạng, DNS, DB, HAProxy"| Docker[("Docker Sandbox Engine")]
    Dpl <-->|"Khởi chạy, readiness, chuyển ingress, rollback"| Inf
```

Mỗi service sở hữu một **PostgreSQL database riêng** (`auth_db`, `project_db`, `source_db`, `deployment_db`, `analyzer_db`, `build_db`, `infrastructure_db`, `deploy_db`, `monitoring_db`) và giao tiếp bất đồng bộ qua Kafka theo mẫu **Transactional Outbox / Idempotent Inbox**.

---

## 3. Các luồng đi chính của phần mềm

### Luồng 1 — Đăng nhập, cấp token & xác thực qua Gateway

```mermaid
sequenceDiagram
    actor U as Người dùng
    participant C as Client (Web / CLI)
    participant A as auth-service (8089)
    participant G as gateway-service (8080)
    participant B as Backend Service

    U->>C: Bấm Đăng nhập
    C->>A: GET /oauth2/authorize (PKCE S256, state, nonce)
    A->>U: Trang đăng nhập & xác nhận quyền (consent)
    U->>A: Xác thực tài khoản
    A-->>C: Callback kèm authorization code
    C->>A: POST /oauth2/token (code + PKCE verifier)
    A-->>C: Access JWT (RS256) + ID Token

    C->>G: Gọi API (/api/v1/...) kèm Authorization Bearer JWT
    G->>A: Tải public key (/oauth2/jwks nếu chưa có cache)
    G->>G: Kiểm tra chữ ký, issuer, audience, exp, scope & permission
    G->>B: Gỡ JWT gốc, gắn X-S2D-Gateway-Key và X-S2D-User-Subject
    B->>B: Xác minh Gateway key & quyền sở hữu / grant trong DB
    B-->>G: ApiResponse chuẩn (vi / en theo Accept-Language)
    G-->>C: Phản hồi JSON
```

---

### Luồng 2 — Quản lý dự án, nhiều repository & phân quyền

```mermaid
flowchart LR
    U["Người dùng"] -->|"POST /api/v1/projects"| P["project-service"]
    U -->|"POST /api/v1/projects/{id}/repositories"| Repo["Đăng ký 1..N repo (sourceKey, repositoryUrl)"]
    Repo -->|"POST /.../repositories/{sourceKey}/grants"| Grant["Cấp / thu hồi quyền theo (environment, principal)"]
    Grant -.->|"Hiện cần cấp tương ứng (xem tech-debt đồng bộ)"| DGrant[("release_project_grants trong deployment-service")]
```

---

### Luồng 3 — Luồng chính: Phát hành nhóm nhiều service (`/api/v1/release-groups`)

Đây là luồng hoàn chỉnh nhất của phần mềm hiện tại, hỗ trợ cả **Monorepo** (1 repo → nhiều service) lẫn **Polyrepo** (nhiều repo → 1 manifest thống nhất), với 4 chặng rõ ràng:

#### Tổng quan vòng đời trạng thái của một Release Group

```mermaid
stateDiagram-v2
    [*] --> FETCHING_SOURCE: POST /api/v1/release-groups
    FETCHING_SOURCE --> ANALYZING: Đủ SourceFetchedEvent (nguyên tử với polyrepo)
    FETCHING_SOURCE --> FAILED: Lỗi fetch / thiếu quyền / 1 repo lỗi

    ANALYZING --> AWAITING_APPROVAL: ManifestProposedEvent hợp lệ
    ANALYZING --> FAILED: Lỗi phân tích / trùng serviceKey / hết hạn snapshot

    AWAITING_APPROVAL --> APPROVED: POST /approve (chọn service, override, policy)
    AWAITING_APPROVAL --> BUILD_SUCCEEDED: Incremental reuse dùng lại 100% digest
    AWAITING_APPROVAL --> CANCELLED: POST /cancel

    APPROVED --> BUILDING: Scheduler cấp job theo slot & imageInputs
    BUILDING --> BUILD_SUCCEEDED: Tất cả service build xong
    BUILDING --> PARTIALLY_FAILED: Policy PARTIAL (có service lỗi, còn tập độc lập đạt)
    BUILDING --> BUILD_FAILED: Policy ALL_OR_NOTHING có lỗi hoặc không còn service đủ điều kiện
    BUILDING --> CANCEL_REQUESTED: POST /cancel
    CANCEL_REQUESTED --> CANCELLED: Worker dừng xong / hết hạn

    BUILD_FAILED --> APPROVED: POST /services/{key}/retry
    PARTIALLY_FAILED --> APPROVED: POST /services/{key}/retry

    note right of BUILD_SUCCEEDED
        Nếu bật rollout=true và máy chủ bật RELEASE_ROLLOUT_ENABLED:
        phát GroupInfrastructureRequestedEvent -> Sandbox Rollout
        (data.rollout.phase: PREPARING -> ROLLING_OUT -> ROLLED_OUT / ROLLED_BACK / ROLLBACK_FAILED)
    end note
```

#### Chi tiết từng chặng trong Luồng 3

```mermaid
sequenceDiagram
    actor U as Người dùng
    participant G as Gateway
    participant D as deployment-service
    participant S as source-service
    participant A as analyzer-service
    participant B as build-service
    participant I as infrastructure-service
    participant R as deploy-service
    participant M as monitoring-service

    rect rgba(59, 130, 246, 0.14)
    Note over U,A: Chặng A — Lấy mã nguồn & Phân tích đề xuất Manifest
    U->>G: POST /api/v1/release-groups (1 repo hoặc mảng sources polyrepo)
    G->>D: Kiểm tra grant trên toàn bộ repo, tạo nhóm + outbox
    D-->>U: 202 FETCHING_SOURCE (releaseGroupId)
    D->>S: SourceFetchRequestedEvent (1 lệnh/repo)
    S->>S: Git clone, nén .tar.gz lên MinIO, tính checksum & expiresAt
    S-->>D: SourceFetchedEvent
    D->>A: ManifestAnalysisRequestedEvent
    A->>A: Giải nén an toàn, phân loại Java/Node/Python/.NET/Go/Dockerfile/Compose, tính fingerprint
    A-->>D: ManifestProposedEvent (nếu polyrepo: ghép nguyên tử 1 manifest)
    U->>G: GET /api/v1/release-groups/{id}
    D-->>U: AWAITING_APPROVAL + bản nháp manifest, findings, cảnh báo
    end

    rect rgba(34, 197, 94, 0.14)
    Note over U,B: Chặng B — Duyệt, Lập lịch & Build từng service
    U->>G: POST /api/v1/release-groups/{id}/approve (selectedServices, overrides, ALL_OR_NOTHING hoặc PARTIAL, reuseFromGroupId, rollout)
    D->>D: Khóa nhóm, kiểm tra quyền/dependency/chu trình, tạo deployment con (và so sánh reuse nếu có)
    D-->>U: 202 APPROVED (hoặc BUILD_SUCCEEDED nếu tái sử dụng toàn bộ)
    loop Theo giới hạn slot chung & maxParallelBuilds & thứ tự imageInputs
        D->>B: BuildRequestedEvent (đúng snapshot, commit, imageInputs@sha256)
        B->>B: Build (local / isolated + Trivy + SBOM + Ed25519 / harbor) & đẩy Registry
        B-->>D: BuildCompletedEvent (digest) / BuildFailedEvent
        D->>M: ReleaseBuildProgressEvent
    end
    end

    rect rgba(245, 158, 11, 0.14)
    Note over D,R: Chặng C — Chuẩn bị Docker Sandbox & Rollout (khi bật rollout)
    D->>I: GroupInfrastructureRequestedEvent (workloads + digest + origin)
    I->>I: Xác minh chữ ký Ed25519 & digest trên Registry, giữ hold 7 ngày
    I->>I: Cấp mạng riêng, DNS, đọc Vault KV v2, chạy Postgres migration, chuẩn bị container
    I-->>R: GroupInfrastructureReadyEvent
    R->>I: Khởi chạy theo readyAfter, kiểm tra readiness, chuyển HAProxy ingress
    alt Thành công
        R-->>D: RolloutStatusEvent (ROLLED_OUT)
    else Lỗi readiness / timeout / bị hủy
        R->>I: Đưa HAProxy về bản ổn định cũ, dọn bản mới theo thứ tự ngược
        R-->>D: RolloutStatusEvent (ROLLED_BACK hoặc ROLLBACK_FAILED)
        R-->>M: Cảnh báo RolloutAlert (nếu timeout / rollback lỗi)
    end
    end

    rect rgba(168, 85, 247, 0.14)
    Note over U,M: Chặng D — Theo dõi vận hành & Điều khiển sau phát hành
    U->>G: GET /api/v1/release-groups/{id}/runtime (CPU, RAM, restart, latency, error rate, lịch sử digest)
    U->>G: POST /cancel · POST /services/{key}/retry · POST /rollout/retry-rollback
    end
```

---

### Luồng 4 — Luồng ứng dụng đơn (`/api/v1/deployments`)

Luồng cũ dành cho một ứng dụng duy nhất; hiện phần đầu chạy thật, còn hai bước cuối vẫn đang mô phỏng AWS (chi tiết từng sự kiện Kafka xem tại [docs/deployment-flow.md](deployment-flow.md)):

```mermaid
flowchart LR
    U["POST /api/v1/deployments"] --> D["deployment-service (State Machine)"]
    D -->|"Chạy thật"| S["1. source-service (Git -> MinIO)"]
    S -->|"Chạy thật"| A["2. analyzer-service (1 BuildPlan)"]
    A -->|"Chạy thật (local/ecr) hoặc simulated"| B["3. build-service (Docker Buildx -> Registry)"]
    B -->|"Đang mô phỏng (ARN giả)"| I["4. infrastructure-service"]
    I -->|"Đang mô phỏng (URL giả)"| R["5. deploy-service"]
    R --> Done["COMPLETED / FAILED"]
    D -.->|"Audit events"| M["monitoring-service"]
```

---

### Luồng 5 — GitHub Webhook (Tự động tải snapshot)

```mermaid
flowchart LR
    GH["GitHub Push Event"] -->|"POST /api/v1/sources/webhooks/github"| GW["gateway-service (public route)"]
    GW --> Src["source-service (GitHubWebhookService)"]
    Src -->|"1. Kiểm tra trùng X-GitHub-Delivery"| DB[("source_webhook_deliveries")]
    Src -->|"2. Xác thực chữ ký HMAC-SHA256"| Sig{"Hợp lệ?"}
    Sig -->|"Không"| Fail["Lưu FAILED"]
    Sig -->|"Có & bật auto-sync"| Fetch["Kích hoạt FetchSourceUseCase -> tải snapshot lên MinIO"]
```

*(Lưu ý: webhook hiện mới dùng 1 secret tĩnh toàn cục và dừng ở bước fetch snapshot, chưa tự tạo `release-group` — đã ghi nhận trong [nợ kỹ thuật kiến trúc](tech-debt/architecture-and-sync.md)).*

---

## 4. Bản đồ API chính qua API Gateway (`:8080`)

| Nhóm | Endpoint chính | Service đích |
|---|---|---|
| **Xác thực (gọi trực tiếp `:8089`)** | `POST /api/v1/auth/register`, `/oauth2/authorize`, `/oauth2/token`, `/oauth2/jwks` | `auth-service` |
| **Người dùng hiện tại** | `GET /api/v1/users/me`, `GET /api/v1/users/me/permissions` | `auth-service` |
| **Dự án & Repo** | `POST/GET /api/v1/projects`, `POST/GET /api/v1/projects/{id}/repositories`, `POST/GET/DELETE /.../grants` | `project-service` |
| **Release Groups (nhiều service)** | `POST /api/v1/release-groups`, `GET /{id}`, `POST /{id}/approve`, `POST /{id}/cancel`, `POST /{id}/services/{key}/retry`, `POST /{id}/rollout/retry-rollback`, `GET /{id}/runtime` | `deployment-service` |
| **Deployment đơn** | `POST/GET /api/v1/deployments`, `POST /{id}/cancel` | `deployment-service` |
| **Source & Webhook** | `POST/GET /api/v1/sources/**`, `POST /api/v1/sources/webhooks/github` | `source-service` |
| **Analyzer / Build / Infra / Deploy** | `/api/v1/analyzer/**`, `/api/v1/builds/**`, `/api/v1/registry/**`, `/api/v1/infra/**`, `/api/v1/deploy/**` | Từng service tương ứng |
| **Giám sát** | `GET /api/v1/monitoring/logs/{deploymentId}` | `monitoring-service` |

---

## 5. Tài liệu liên quan

- [Kiến trúc hệ thống & quy tắc Clean Architecture](architecture.md)
- [Chi tiết luồng triển khai đơn & bảng sự kiện Kafka](deployment-flow.md)
- [Tài liệu Auth Service (OAuth2.1, PKCE, JWT, RBAC, bảo mật)](auth-service/README.md)
- [Tổng quan & kết quả kiểm chứng hỗ trợ Microservices (Bước 0–10.5)](microservices-support/README.md)
- [Các chế độ Build Service & kiểm thử tích hợp](build-service/README.md)
- [Tính năng mới dự kiến: Xuất gói triển khai tự chạy](features/deploy-bundle-export.md)
- [Tính năng mới dự kiến: Khởi tạo Backing Services & Auto Config Binding](features/backing-services-provisioning.md)
- [Danh mục 8 nhóm nợ kỹ thuật nền tảng](tech-debt/README.md)
