# Hướng dẫn Kiến trúc Source2Deploy

Tài liệu này mô tả các nguyên tắc kiến trúc, ranh giới giữa các microservice, thiết kế hướng miền (Domain-Driven Design - DDD) và mô hình giao tiếp hướng sự kiện (Event-Driven Architecture) được áp dụng cho nền tảng **Source2Deploy**.

Đối với thiết kế hỗ trợ triển khai nhiều service người dùng từ một hoặc nhiều repository, xem [tổng quan & phân tích khoảng trống](microservices-support/README.md) và [kế hoạch triển khai & kiểm thử](microservices-support/implementation-plan.md).

---

## 1. Tổng quan hệ thống & cấu trúc Monorepo

Source2Deploy là nền tảng tự động hóa triển khai ứng dụng được xây dựng trên **Java 21**, **Spring Boot 3.3.5** và **Spring Cloud**. Toàn bộ mã nguồn được tổ chức theo mô hình monorepo, quản lý tập trung qua Maven parent POM gốc:

```text
Source2Deploy/
├── pom.xml                               # Maven parent gốc & quản lý phụ thuộc
├── docker-compose.yml                    # Hạ tầng local (Postgres, Auth DB, Kafka, Redis, MinIO, các service)
├── .env.example                          # Mẫu cấu hình biến môi trường
│
├── shared/
│   ├── event-contracts/                  # DomainEvent envelope, KafkaTopics & BuildPlanDto có phiên bản
│   ├── resource-security/                # Xác thực OAuth2.1 JWT, GatewayHop & phân quyền API
│   └── service-base/                     # ApiResponse, MessageCode, i18n (vi/en), BaseJpaEntity, @CurrentUser
│
├── gateway-service/                      # Spring Cloud Gateway (cổng 8080)
├── project-service/                      # Quản lý dự án & kho GitHub (cổng 8081)
├── deployment-service/                   # Điều phối triển khai & máy trạng thái (cổng 8082)
├── analyzer-service/                     # Phân tích mã nguồn & tạo BuildPlan (cổng 8083)
├── build-service/                        # Build Docker image, xuất bản registry & log (cổng 8084)
├── infrastructure-service/               # Cấp phát Docker sandbox & hướng tới Terraform/AWS (cổng 8086)
├── deploy-service/                       # Rollout, kiểm tra sức khỏe & rollback (cổng 8087)
├── monitoring-service/                   # Log triển khai & giám sát hệ thống (cổng 8088)
├── auth-service/                         # OAuth2.1 / OIDC Authorization Server (cổng 8089)
├── source-service/                       # Lấy mã nguồn Git, lưu snapshot MinIO & webhook (cổng 8090)
│
├── infrastructure/
│   └── docker/
│       └── init-db.sql                   # Script khởi tạo 8 database nghiệp vụ trên PostgreSQL
└── docs/
    ├── architecture.md                   # Tài liệu kiến trúc & DDD
    ├── deployment-flow.md                # Luồng triển khai & danh mục sự kiện Kafka
    ├── i18n-and-response-standard.md     # Chuẩn đa ngôn ngữ vi/en & MessageCode
    ├── auth-service/                     # Tài liệu OAuth2.1 / RBAC / API
    ├── project-service/                  # Kế hoạch triển khai project-service & đồng bộ grant
    ├── source-service/                   # Kế hoạch triển khai source-service
    ├── deployment-service/               # Kế hoạch máy trạng thái deployment-service
    ├── analyzer-service/                 # Kế hoạch bộ phân tích đa stack analyzer-service
    ├── build-service/                    # Chế độ build & kiểm thử build-service
    ├── features/                         # Ghi chú tính năng mới dự kiến
    ├── tech-debt/                        # Danh mục nợ kỹ thuật của nền tảng
    └── microservices-support/            # Thiết kế & kiểm chứng hỗ trợ microservices
```

---

## 2. Clean Architecture & Quy tắc phân tầng

Mỗi microservice nghiệp vụ tuân thủ nghiêm ngặt Clean Architecture và nguyên lý đảo ngược phụ thuộc (Dependency Inversion). Mọi phụ thuộc chỉ được hướng vào bên trong:

```text
Tầng Presentation (HTTP / REST)
       ↓
Tầng Infrastructure (JPA Adapters, Kafka Adapters, Security)
       ↓
Tầng Application (Use Cases, Ports, Commands, DTOs)
       ↓
Tầng Domain (Pure Java Entities, Value Objects, Repository Interfaces)
```

### Trách nhiệm của từng tầng

1. **Tầng Domain (`domain/`)**:
   - **Thuần Java (Pure Java)**: Không phụ thuộc Spring Framework, Jakarta Persistence (JPA) hay thư viện messaging.
   - **Entities & Aggregates**: Chứa quy tắc nghiệp vụ cốt lõi, điều kiện hợp lệ và bất biến (ví dụ: `Deployment`, `Project`, `AnalysisJob`).
   - **Repository Interfaces**: Định nghĩa các interface kho lưu trữ thuần domain (ví dụ: `ProjectRepository`), tách rời hoàn toàn khỏi SQL hay JPA.

2. **Tầng Application (`application/`)**:
   - **Use Cases & Application Services**: Điều phối các đối tượng domain để thực thi nghiệp vụ cụ thể (ví dụ: `CreateProjectUseCase`, `DeployApplicationService`).
   - **Input & Output Ports**: Định nghĩa các hợp đồng cho lệnh đầu vào và thao tác đầu ra (như phát sự kiện).
   - **Data Transfer Objects (DTOs)**: Các record bất biến truyền dữ liệu giữa các tầng mà không làm lộ chi tiết nội bộ của domain hay entity.

3. **Tầng Infrastructure (`infrastructure/`)**:
   - **Persistence Adapters**: Triển khai các repository interface của domain bằng Spring Data JPA (ví dụ: `ProjectPersistenceAdapter`).
   - **Messaging Producers/Consumers**: Producer và consumer Kafka cho giao tiếp hướng sự kiện.
   - **Configuration**: Cấu hình Spring bean liên kết phụ thuộc qua constructor injection.
   - **Database Migrations**: Các script Flyway đánh phiên bản (`V1__init_*.sql`, `V2__*.sql`, ...) đảm bảo schema tái lập nhất quán với `ddl-auto: validate`.

4. **Tầng Presentation (`presentation/`)**:
   - **Controllers**: Endpoint REST mỏng (`@RestController`), chỉ kiểm tra hợp lệ DTO đầu vào (`@Valid`), ủy quyền cho use case và trả về chuẩn `ApiResponse<T>` kèm `MessageCode` (không hardcode thông báo dạng chuỗi tĩnh).
   - **Xử lý ngoại lệ & đa ngôn ngữ (i18n)**: Tập trung tại `BaseGlobalExceptionHandler` + `ServiceBaseI18nAutoConfiguration` trong `shared/service-base`, tự dịch `MessageCode` và `{validation.key}` sang `en` / `vi` theo header `Accept-Language`. Xem [i18n-and-response-standard.md](i18n-and-response-standard.md).
   - **OpenAPI / Swagger**: Tự động sinh tài liệu API tương tác tại `/swagger-ui.html`.

---

## 3. Kiến trúc hướng sự kiện với Kafka (EDA)

Các service giao tiếp bất đồng bộ qua các Kafka topic theo mô hình event-driven.

### Phong bì sự kiện chuẩn (`DomainEvent<T>`)

Mọi bản tin Kafka đều dùng chung một envelope bất biến:

```java
public record DomainEvent<T>(
    UUID eventId,
    String eventType,
    UUID aggregateId,
    UUID correlationId,
    Instant occurredAt,
    int version,
    T payload
) {}
```

### Luồng tương tác đầu cuối (luồng ứng dụng đơn)

```text
[Lập trình viên / API Gateway]
            │
            ▼
    [deployment-service]  ──(SourceFetchRequestedEvent)───────► [source-service]
            ▲                                                   │
            │◄──────────(SourceFetchedEvent)────────────────────┘
            │
            ├──(AnalysisRequestedEvent)───────────────────────► [analyzer-service]
            ▲                                                   │
            │◄──────────(AnalysisCompletedEvent)────────────────┘
            │
            ├──(BuildRequestedEvent)──────────────────────────► [build-service]
            ▲                                                   │
            │◄──────────(BuildCompletedEvent)───────────────────┘
            │
            ├──(InfrastructureRequestedEvent)─────────────────► [infrastructure-service]
            ▲                                                   │
            │◄──────────(InfrastructureReadyEvent)──────────────┘
            │
            ├──(ApplicationDeployRequestedEvent)──────────────► [deploy-service]
            ▲                                                   │
            │◄──────────(ReleaseCompletedEvent)─────────────────┘
            │
            └──(DeploymentCompletedEvent / DeploymentFailedEvent)──► [monitoring-service] (Audit)
```

### Danh mục Kafka Topic tập trung

- `deployment.events`: Chuyển trạng thái vòng đời deployment (`DeploymentStartedEvent`, `DeploymentCompletedEvent`, `DeploymentFailedEvent`).
- `source.events`: Yêu cầu lấy mã nguồn và kết quả snapshot (`SourceFetchRequestedEvent`, `SourceFetchedEvent`, `SourceFetchFailedEvent`).
- `analysis.events`: Yêu cầu phân tích mã nguồn và kết quả (`AnalysisRequestedEvent`, `AnalysisCompletedEvent`, `AnalysisFailedEvent`).
- `build.events`: Tiến độ và kết quả build container image (`BuildRequestedEvent`, `BuildCompletedEvent`, `BuildFailedEvent`).
- `registry.events`: Trạng thái đẩy image (`ImagePushRequestedEvent`, `ImagePushedEvent`).
- `infrastructure.events`: Cấp phát tài nguyên hạ tầng (`InfrastructureRequestedEvent`, `InfrastructureReadyEvent`, `InfrastructureFailedEvent`).
- `deploy.events`: Triển khai và kết quả phát hành (`ApplicationDeployRequestedEvent`, `ReleaseCompletedEvent`, `ReleaseFailedEvent`).
- `monitoring.logs`: Topic gom log build/triển khai.
- Các topic `.DLT` (Dead Letter Topic) tương ứng để xử lý lỗi bền bỉ và phát lại khi cần.

---

## 4. Kiến trúc mỗi Service một Database (Database-per-Service)

Để tránh phụ thuộc chặt và deadlock trên dữ liệu dùng chung, mỗi microservice sở hữu một PostgreSQL database riêng biệt:

| Service | Database | Mô tả |
|---|---|---|
| `auth-service` | `auth_db` | Người dùng, vai trò, quyền hạn, OAuth2.1 client và token |
| `project-service` | `project_db` | Dự án, danh sách repository GitHub, nhánh và phân quyền theo repo |
| `source-service` | `source_db` | Kho mã nguồn, snapshot, bước tải source, webhook và outbox |
| `deployment-service` | `deployment_db` | Deployment, release groups, manifest, execution stages, inbox/outbox, idempotency key và tham chiếu cấu hình |
| `analyzer-service` | `analyzer_db` | Job phân tích, kết quả nhận diện ngôn ngữ/framework và cấu hình build |
| `build-service` | `build_db` | Job build, tag, digest và metadata của container image |
| `infrastructure-service` | `infrastructure_db` | Trạng thái hạ tầng sandbox/Terraform, cluster, mạng, database và giữ image |
| `deploy-service` | `deploy_db` | Bản phát hành ứng dụng, URL vận hành, trạng thái rollout và rollback |
| `monitoring-service` | `monitoring_db` | Log tiến độ deployment, log audit và cảnh báo rollout |

**Thiết lập cục bộ**:
Ở môi trường phát triển local, container PostgreSQL 16 chính tự động khởi tạo 8 database nghiệp vụ thông qua `infrastructure/docker/init-db.sql`, trong khi `auth-service` chạy container `auth-postgres` riêng (`auth_db`). Các snapshot mã nguồn được lưu trên MinIO (bucket `source2deploy-artifacts`).

---

## 5. Thư viện dùng chung, Bảo mật & Quan sát hệ thống

- **Thư viện dùng chung (`shared/service-base`)**: Cung cấp `ApiResponse<T>`, `PageResponse<T>`, `ErrorResponse`, `PageQuery`, hệ thống ngoại lệ `BaseDomainException` + `BaseGlobalExceptionHandler`, `BaseJpaEntity` / `BaseAuditableEntity`, `TransactionPort`, `CorrelationIdFilter`, `UserPrincipal` + `@CurrentUser` và cấu hình OpenAPI mặc định (xem [shared/service-base/README.md](../shared/service-base/README.md)).
- **API Gateway & Bảo mật tài nguyên (`shared/resource-security`)**: Spring Cloud Gateway là cổng vào duy nhất xử lý CORS, lọc route và xác thực OAuth2.1 JWT; các service phía sau kiểm tra Gateway hop key (`X-S2D-Gateway-Key`) và quyền API.
- **Truy vết (`X-Correlation-ID`)**: Mỗi HTTP request đi vào Gateway được gán một Correlation ID duy nhất, chuyển tiếp qua HTTP header xuống downstream và mang theo trong `DomainEvent` trên Kafka.
- **Kiểm tra sức khỏe & Actuator**: Spring Boot Actuator mở endpoint `/actuator/health` trên mọi service, tương thích với liveness/readiness probe của Docker và Kubernetes.
- **Virtual Threads**: Java 21 Virtual Threads (`spring.threads.virtual.enabled: true`) được bật trên toàn bộ service để tối ưu xử lý đồng thời.

### Di chuyển dữ liệu metadata image từ `registry_db` cũ

Hiện tại `build_db` đã sở hữu bảng `container_images`. Với hệ thống cài đặt từ phiên bản cũ, cần dừng bộ ghi `registry-service` cũ, áp dụng migration Flyway V2 của `build-service`, sau đó sao chép dữ liệu bảng `container_images` trước khi chuyển lưu lượng sang `build-service` mới. Chạy các lệnh dưới đây với cấu hình kết nối PostgreSQL tương ứng và giữ file xuất trong thư mục riêng tư:

```sh
pg_dump --dbname=registry_db --data-only --table=public.container_images --column-inserts --on-conflict-do-nothing --file=container-images.sql
psql --dbname=build_db --single-transaction --set=ON_ERROR_STOP=1 --file=container-images.sql
```

Cách này giữ nguyên ID image cho các client API cũ. Các job build lịch sử có thể có `image_digest = null`; các build `simulated` mới trả về digest có tiền tố `simulated:`. Build worker cũng tiếp tục tiêu thụ các yêu cầu push cũ bằng consumer group gốc của registry.
