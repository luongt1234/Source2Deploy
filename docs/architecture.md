# Source2Deploy Architecture Guide

This document describes the architectural principles, microservice boundaries, domain-driven design, and event-driven communication patterns established for the **Source2Deploy** platform.

For the proposed support for deploying multiple user services from one repository, see the [gap analysis](microservices-support/README.md) and [implementation and test plan](microservices-support/implementation-plan.md).

---

## 1. System Overview & Monorepo Structure

Source2Deploy is an automated cloud deployment platform built with **Java 21**, **Spring Boot 3.3.5**, and **Spring Cloud**. The codebase follows an industry-standard monorepo layout managed by a centralized root Maven parent POM:

```text
Source2Deploy/
├── pom.xml                               # Root Maven Parent & Dependency Management
├── docker-compose.yml                    # Local orchestration (Postgres, Auth DB, Kafka, Redis, MinIO, Services)
├── .env.example                          # Environment configuration template
│
├── shared/
│   ├── event-contracts/                  # DomainEvent envelope, KafkaTopics & versioned BuildPlanDto
│   ├── resource-security/                # OAuth2.1 JWT validation, GatewayHop & API permissions
│   └── service-base/                     # ApiResponse, MessageCode, i18n (vi/en), BaseJpaEntity, @CurrentUser
│
├── gateway-service/                      # Spring Cloud Gateway (Port 8080)
├── project-service/                      # Project & GitHub Repository Management (Port 8081)
├── deployment-service/                   # Deployment Orchestration & Workflow (Port 8082)
├── analyzer-service/                     # Source Code Analysis & BuildPlan Generation (Port 8083)
├── build-service/                        # Docker Image Build, Publishing & Logs (Port 8084)
├── infrastructure-service/               # Terraform & AWS Cloud Provisioning (Port 8086)
├── deploy-service/                       # ECS Fargate Deployment & Health Checks (Port 8087)
├── monitoring-service/                   # Deployment Logs & System Observability (Port 8088)
├── auth-service/                         # OAuth2.1 / OIDC Authorization Server (Port 8089)
├── source-service/                       # Git Fetch, MinIO Snapshots & Webhooks (Port 8090)
│
├── infrastructure/
│   └── docker/
│       └── init-db.sql                   # Multi-database initializer for PostgreSQL (8 business DBs)
└── docs/
    ├── architecture.md                   # Architecture & DDD documentation
    ├── i18n-and-response-standard.md     # vi/en localization & MessageCode standard
    ├── auth-service/                     # OAuth2.1 / RBAC / API docs
    ├── source-service/                   # Source service implementation plan
    ├── deployment-service/               # Deployment state machine implementation plan
    └── analyzer-service/                 # Analyzer multi-detector implementation plan
```

---

## 2. Clean Architecture & Layering Rules

Every business microservice strictly enforces Clean Architecture and the Dependency Inversion Principle. Dependencies only point inward:

```text
Presentation Layer (HTTP / REST)
       ↓
Infrastructure Layer (JPA Adapters, Kafka Adapters, Security)
       ↓
Application Layer (Use Cases, Ports, Commands, DTOs)
       ↓
Domain Layer (Pure Java Entities, Value Objects, Repository Interfaces)
```

### Layer Responsibilities:

1. **Domain Layer (`domain/`)**:
   - **Pure Java**: Zero dependencies on Spring Framework, Jakarta Persistence (JPA), or messaging libraries.
   - **Entities & Aggregates**: Encapsulate core business rules, validations, and invariants (e.g., `Deployment`, `Project`, `AnalysisJob`).
   - **Repository Interfaces**: Defined as pure domain interfaces (e.g., `ProjectRepository`), completely decoupled from SQL or JPA.

2. **Application Layer (`application/`)**:
   - **Use Cases & Application Services**: Coordinate domain objects to execute specific user operations (e.g., `CreateProjectUseCase`, `DeployApplicationService`).
   - **Input & Output Ports**: Define contract interfaces for incoming commands and outgoing operations (such as event publishing).
   - **Data Transfer Objects (DTOs)**: Immutable records for cross-layer data transport without leaking domain or entity internals.

3. **Infrastructure Layer (`infrastructure/`)**:
   - **Persistence Adapters**: Implement domain repository interfaces using Spring Data JPA (`ProjectPersistenceAdapter`).
   - **Messaging Producers/Consumers**: Kafka producers and consumers for event-driven coordination.
   - **Configuration**: Spring beans wiring dependencies using constructor injection.
   - **Database Migrations**: Versioned Flyway scripts (`V1__init_*.sql`, `V2__*.sql`, ...) ensuring reproducible schemas with `ddl-auto: validate`.

4. **Presentation Layer (`presentation/`)**:
   - **Controllers**: Thin REST endpoints (`@RestController`) that validate incoming DTOs (`@Valid`) and delegate to use cases, returning standardized `ApiResponse<T>` with `MessageCode` (never hardcoded text).
   - **Global Exception Handling & Localization (i18n)**: Centralized `BaseGlobalExceptionHandler` + `ServiceBaseI18nAutoConfiguration` from `shared/service-base` translating `MessageCode` and `{validation.key}` into `en` / `vi` based on `Accept-Language`. See [i18n-and-response-standard.md](i18n-and-response-standard.md).
   - **OpenAPI / Swagger**: Auto-generated interactive API documentation at `/swagger-ui.html`.

---

## 3. Kafka Event-Driven Architecture (EDA)

Services communicate asynchronously through Apache Kafka topics following an event-choreography pattern.

### Standard Event Envelope (`DomainEvent<T>`)

All Kafka messages use a standardized, immutable envelope:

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

### End-to-End Choreography Flow

```text
[Developer / API Gateway]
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

### Centralized Kafka Topics

- `deployment.events`: Lifecycle state transitions (`DeploymentStartedEvent`, `DeploymentCompletedEvent`, `DeploymentFailedEvent`).
- `source.events`: Source code fetch requests & snapshot results (`SourceFetchRequestedEvent`, `SourceFetchedEvent`, `SourceFetchFailedEvent`).
- `analysis.events`: Code analysis requests & findings (`AnalysisRequestedEvent`, `AnalysisCompletedEvent`, `AnalysisFailedEvent`).
- `build.events`: Container image build progress (`BuildRequestedEvent`, `BuildCompletedEvent`, `BuildFailedEvent`).
- `registry.events`: Image push status (`ImagePushRequestedEvent`, `ImagePushedEvent`).
- `infrastructure.events`: Terraform state & AWS resources (`InfrastructureRequestedEvent`, `InfrastructureReadyEvent`, `InfrastructureFailedEvent`).
- `deploy.events`: ECS deployments and release outcomes (`ApplicationDeployRequestedEvent`, `ReleaseCompletedEvent`, `ReleaseFailedEvent`).
- `monitoring.logs`: Centralized build/deployment log streaming topic.
- Corresponding `.DLT` (Dead Letter Topics) for resilient error handling and reprocessing.

---

## 4. Database-per-Service Architecture

To eliminate distributed coupling and avoid shared-state deadlocks, each microservice owns an isolated PostgreSQL database:

| Service | Database | Description |
|---|---|---|
| `auth-service` | `auth_db` | Users, roles, permissions, OAuth2.1 clients & tokens |
| `project-service` | `project_db` | Projects, GitHub connections, branches |
| `source-service` | `source_db` | Source repositories, snapshots, fetch steps, webhooks & outbox |
| `deployment-service` | `deployment_db` | Deployments, execution stages, inbox/outbox, idempotency keys & env refs |
| `analyzer-service` | `analyzer_db` | Analysis jobs, language/framework detection results & build configs |
| `build-service` | `build_db` | Build jobs, tags, digests and container image metadata |
| `infrastructure-service` | `infrastructure_db` | Terraform state references, cluster & ALB ARNs |
| `deploy-service` | `deploy_db` | Application releases, live URLs, rollback states |
| `monitoring-service` | `monitoring_db` | Centralized deployment progress and audit logs |

**Local Setup**:
During local development, the main PostgreSQL 16 container initializes the 8 business databases automatically via `infrastructure/docker/init-db.sql`, while `auth-service` runs its own dedicated `auth-postgres` container (`auth_db`). Source snapshots are stored in MinIO (bucket `source2deploy-artifacts`).

---

## 5. Shared Libraries, Security & Observability

- **Shared Service Base (`shared/service-base`)**: Provides common `ApiResponse<T>`, `PageResponse<T>`, `ErrorResponse`, `PageQuery`, `BaseDomainException` hierarchy + `BaseGlobalExceptionHandler`, `BaseJpaEntity` / `BaseAuditableEntity`, `TransactionPort`, `CorrelationIdFilter`, `UserPrincipal` + `@CurrentUser`, and default OpenAPI auto-configuration (see `shared/service-base/README.md`).
- **API Gateway & Resource Security (`shared/resource-security`)**: Spring Cloud Gateway acts as the secure entry point handling CORS, route filtering, and OAuth2.1 JWT token authentication; backend services validate Gateway hop keys (`X-S2D-Gateway-Key`) and API permissions.
- **Traceability (`X-Correlation-ID`)**: Every incoming HTTP request is assigned a unique Correlation ID at the gateway. This ID is passed to downstream HTTP headers and serialized within the `DomainEvent` envelope across Kafka topics.
- **Health Checks & Actuator**: Spring Boot Actuator is exposed on all services at `/actuator/health` with Kubernetes/Docker liveness and readiness probe compatibility.
- **Virtual Threads**: Java 21 Virtual Threads (`spring.threads.virtual.enabled: true`) are enabled across all services for high-throughput, non-blocking thread scheduling.

### Migrating existing image metadata

The build database now owns `container_images`. For an existing installation, stop the old registry writer, apply build Flyway migration V2, and copy the image rows before directing traffic to the new build worker. Run these commands using PostgreSQL connection settings for the respective databases. Keep the export in a private directory.

```sh
pg_dump --dbname=registry_db --data-only --table=public.container_images --column-inserts --on-conflict-do-nothing --file=container-images.sql
psql --dbname=build_db --single-transaction --set=ON_ERROR_STOP=1 --file=container-images.sql
```

This preserves image IDs for existing API clients. Historical build jobs can have a null image digest. New simulated builds return a digest prefixed with `simulated:`. The build worker also consumes legacy push requests using the original registry consumer group.
