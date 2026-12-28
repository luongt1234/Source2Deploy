# Source2Deploy

**Automated Source Code Analysis, Containerization & Cloud Deployment Platform**

Source2Deploy is a cloud deployment automation platform that allows developers to deploy applications directly from their GitHub repositories without manually configuring Docker, container registries, or cloud infrastructure.

The platform analyzes source code, generates Docker build configurations, builds container images, provisions cloud infrastructure using Terraform, and deploys applications to AWS ECS Fargate.

The goal is to simplify the entire deployment lifecycle into a single workflow.

---

## 1. Project Overview

Traditionally, deploying an application requires developers to perform multiple manual tasks:

- Analyze the application structure and dependencies.
- Write and maintain Dockerfiles.
- Build and manage Docker images.
- Configure container registries.
- Provision cloud infrastructure.
- Configure load balancers and auto-scaling.
- Deploy applications and monitor their health.

Source2Deploy aims to automate these processes.

Developers simply connect a GitHub repository, configure deployment options, and trigger deployment.

```text
GitHub Repository
       |
       v
Source Code Analysis
       |
       v
Dockerfile Generation
       |
       v
Docker Image Build
       |
       v
Push Image to AWS ECR
       |
       v
Infrastructure Provisioning
       |
       v
AWS ECS Fargate Deployment
       |
       v
Application Running
```

## 2. Main Features

### Source Code Analysis
- Connect to GitHub repositories.
- Detect programming languages and frameworks.
- Identify runtime versions and build tools.
- Detect application ports and entry points.
- Generate Docker build configurations.

### Automated Containerization
- Automatically generate Dockerfiles.
- Build Docker images.
- Capture and manage build logs.
- Tag images based on deployment versions.

### Container Registry Management
- Integrate with AWS Elastic Container Registry (ECR).
- Create and manage image repositories.
- Push Docker images to ECR.
- Track image versions and digests.

### Infrastructure as Code
- Provision AWS infrastructure using Terraform.
- Create and manage ECS clusters and services.
- Configure Application Load Balancers (ALB).
- Configure Auto Scaling.
- Manage Terraform state and infrastructure lifecycle.

### Automated Deployment
- Deploy applications to AWS ECS Fargate.
- Configure task definitions and ECS services.
- Monitor deployment progress.
- Perform application health checks.
- Support deployment rollback.

### Monitoring
- Track deployment status.
- Collect build and deployment logs.
- Monitor ECS task health.
- Display deployment information through a dashboard.

## 3. System Architecture

Source2Deploy follows a microservices architecture using Spring Boot.

Each service is responsible for a specific part of the deployment lifecycle. Services communicate asynchronously through Apache Kafka to coordinate deployment tasks.

### Architecture Overview

```text
                  Developer
                      |
                      v
                React Frontend
                      |
                      v
                 API Gateway
                      |
          +-----------+-----------+
          |                       |
          v                       v
    Project Service       Deployment Service
                                  |
                                  v
                            Apache Kafka
                                  |
          +-------------+---------------+-------------+
          |             |               |             |
       Analyzer       Build      Infrastructure     Deploy
          |             |               |             |
      Source code    Image build     Terraform      AWS ECS
       analysis      and publish     provisioning   Fargate
                                                        |
                                                        v
                                                  Application
```

### Microservices Responsibilities

| Service | Port | Responsibility |
|---|---|---|
| API Gateway | `8080` | Request routing, CORS, OAuth2.1 JWT validation & Gateway hop headers |
| Project Service | `8081` | Project and GitHub repository management |
| Deployment Service | `8082` | Single-app & multi-service (`release-groups`) orchestration, scheduler, incremental build reuse, inbox/outbox & runtime reports |
| Analyzer Service | `8083` | Signal-based source code analysis, monorepo component classification, build context/dependency resolution & `BuildPlan` generation |
| Build Service | `8084` | Container builds (`simulated`, `local`, `isolated` rootless BuildKit, `ecr`), Trivy/SBOM/Ed25519 signing, registry publishing & metadata |
| Infrastructure Service | `8086` | Docker sandbox provisioning (network, DNS, HAProxy, Vault KV v2 secrets, PostgreSQL migrations, image policy holds) & simulated AWS single-app path |
| Deploy Service | `8087` | Sandbox rollout orchestration (readiness gates, upgrades, verified rollback, cancel/retry controls) & simulated ECS single-app path |
| Monitoring Service | `8088` | Deployment & release-group progress logs, runtime metrics/alerts aggregation |
| Auth Service | `8089` | OAuth2.1 / OIDC Authorization Server, users, roles & permissions |
| Source Service | `8090` | Git clone/snapshot archival to MinIO/S3, GitHub webhooks & outbox |

## 4. Deployment Workflow

Source2Deploy supports two workflows:

- **Single-application flow (`/api/v1/deployments`)**: See the [service flow diagrams and Kafka event reference (Vietnamese)](docs/deployment-flow.md) for the current implementation and simulated AWS steps.
- **Multi-service release-group flow (`/api/v1/release-groups`)**: Analyzes a single snapshot into a proposed manifest, lets the user approve a subset of services, builds images in parallel (with optional incremental reuse), provisions isolated Docker sandbox infrastructure/databases/secrets, and orchestrates rollout, upgrades, rollback, and runtime monitoring. See the [microservices support overview](docs/microservices-support/README.md) and [step-by-step implementation plan](docs/microservices-support/implementation-plan.md).

A typical deployment follows these stages:

**Step 1 – Project Registration**

The developer connects a GitHub repository and selects a branch.

**Step 2 – Source Code Analysis**

Analyzer Service examines the repository and identifies the programming language, framework, runtime version, build tool and application port.

**Step 3 – Dockerfile Generation**

Based on the analysis results, the system generates or validates an appropriate Dockerfile.

**Step 4 – Docker Image Build**

Build Service builds the application into a Docker image using an isolated build worker.

**Step 5 – Image Registry**

Build Service verifies the registry manifest digest before reporting a real build as successful. The default profile simulates publishing. See the [build modes, API and integration tests](docs/build-service/README.md) for local BuildKit and Amazon ECR configuration.

**Step 6 – Infrastructure Provisioning**

Infrastructure Service executes Terraform to provision the required AWS resources.

**Step 7 – Application Deployment**

Deploy Service creates or updates ECS Task Definitions and ECS Services.

**Step 8 – Health Check**

The system checks application health and deployment stability before marking the deployment as successful.

## 5. Technology Stack

| Category | Technology |
|---|---|
| Backend | Java, Spring Boot |
| Frontend | React, TypeScript |
| API Gateway | Spring Cloud Gateway |
| Communication | Apache Kafka |
| Database | PostgreSQL |
| Cache | Redis |
| Source Control | GitHub API |
| Containerization | Docker |
| Container Registry | AWS ECR |
| Container Orchestration | AWS ECS Fargate |
| Infrastructure as Code | Terraform |
| Cloud Platform | Amazon Web Services |
| Monitoring | AWS CloudWatch |

## 6. Infrastructure Architecture

Source2Deploy uses AWS services to host and operate deployed applications.

The target deployment architecture includes:

- **Amazon ECR:** Stores Docker images.
- **Amazon ECS:** Manages containerized applications.
- **AWS Fargate:** Runs containers without managing EC2 instances.
- **Application Load Balancer:** Distributes incoming traffic.
- **Auto Scaling:** Automatically adjusts the number of running tasks.
- **Amazon S3:** Stores Terraform state and deployment artifacts.
- **AWS CloudWatch:** Collects logs and metrics.
- **Terraform:** Automates infrastructure provisioning.

## 7. Project Structure

```text
Source2Deploy/
│
├── pom.xml                               # Root Maven parent & dependency management
├── docker-compose.yml                    # Local stack (Postgres, Kafka, Redis, MinIO, Services)
├── .env.example                          # Environment variables template
│
├── gateway-service/                      # Spring Cloud Gateway (8080)
├── auth-service/                         # OAuth2.1 / OIDC Auth Server (8089)
├── project-service/                      # Project Management (8081)
├── deployment-service/                   # Deployment Orchestration (8082)
├── analyzer-service/                     # Source Code Analysis (8083)
├── build-service/                        # Container Build & Registry (8084)
├── infrastructure-service/               # Infrastructure Provisioning (8086)
├── deploy-service/                       # Release & Deployment (8087)
├── monitoring-service/                   # Logs & Observability (8088)
├── source-service/                       # Git Fetch, Snapshots & Webhooks (8090)
│
├── shared/
│   ├── event-contracts/                  # DomainEvent envelope, KafkaTopics & BuildPlanDto
│   ├── resource-security/                # JWT validation, GatewayHop & ApiPermissions
│   └── service-base/                     # ApiResponse, MessageCode, i18n (vi/en), BaseJpaEntity, @CurrentUser
│
├── infrastructure/
│   └── docker/
│       └── init-db.sql                   # Initializes the 8 business databases in PostgreSQL
│
├── docs/
│   ├── architecture.md
│   ├── deployment-flow.md
│   ├── i18n-and-response-standard.md
│   ├── auth-service/
│   ├── source-service/
│   ├── deployment-service/
│   ├── analyzer-service/
│   ├── build-service/
│   ├── features/                         # Planned standalone product feature notes
│   ├── tech-debt/                        # Tracked platform technical debt notes
│   └── microservices-support/            # Steps 0–10.5 multi-service design, runbooks & verification results
│
└── README.md
```

## 8. Getting Started & Local Development

### Prerequisites
- **Java 21 (JDK 21 LTS)**
- **Apache Maven 3.9+**
- **Docker & Docker Compose**

### Build the Monorepo
Compile the reactor and run unit and PostgreSQL integration tests.
```bash
mvn clean test
```

### Run Infrastructure & Microservices Locally
1. Copy the environment template:
   ```bash
   cp .env.example .env
   ```
2. Start the core infrastructure (PostgreSQL multi-databases, Auth PostgreSQL, Kafka broker, Redis, MinIO) and all backend microservices:
   ```bash
   docker compose up -d
   ```
3. Verify that the services and health checks are up:
   - **API Gateway**: `http://localhost:8080/actuator/health`
   - **Auth Service**: `http://localhost:8089/actuator/health`
   - **Source Service**: `http://localhost:8090/actuator/health`
   - **MinIO Console**: `http://localhost:9001` (S3 API at `http://localhost:9000`, default bucket `source2deploy-artifacts`)
   - **Backend APIs** are routed through the Gateway. Service-to-service events use Kafka.

For in-depth details, see:
- [Architecture Documentation](docs/architecture.md)
- [Deployment Flow & Kafka Reference (Vietnamese)](docs/deployment-flow.md)
- [Multi-Service Release Groups & Sandbox Rollout (Vietnamese)](docs/microservices-support/README.md)
- [Planned Feature: Self-Hosted Deploy Bundle Export (Vietnamese)](docs/features/deploy-bundle-export.md)
- [Technical Debt Backlog (Vietnamese)](docs/tech-debt/README.md)
- [Build Service Modes & Integration Tests (Vietnamese)](docs/build-service/README.md)
- [i18n (`vi`/`en`) & Response Code Standard](docs/i18n-and-response-standard.md)
- [Shared Service Base](shared/service-base/README.md)
- [Auth Service Documentation](docs/auth-service/README.md)

---

## 9. Development Roadmap

The project is planned as a 16-week part-time MVP.

| Phase | Description |
|---|---|
| Phase 1 | Project foundation and GitHub integration |
| Phase 2 | Source code analyzer |
| Phase 3 | Docker image building and AWS ECR integration |
| Phase 4 | AWS ECS Fargate deployment |
| Phase 5 | Terraform infrastructure provisioning |
| Phase 6 | Application Load Balancer and Auto Scaling |
| Phase 7 | Monitoring, testing and documentation |

## 10. Future Improvements

Potential future capabilities include:

- **Self-hosted Deploy Bundle Export** ([feature note](docs/features/deploy-bundle-export.md)): Export a downloadable `.zip`/`.tar.gz` bundle containing `docker-compose.yml`, `.env.example`, and `start`/`stop` scripts (`.sh` & `.ps1`) so users can run their project server locally or on any VPS with one command.
- Kubernetes deployment.
- Google Cloud Run integration.
- Multi-cloud deployment support.
- Custom domain and HTTPS configuration.
- Deployment rollback and version management.
- Advanced monitoring and resource cost estimation.
- GitHub Actions and webhook integration.

## 11. Project Goals

Source2Deploy aims to provide a unified deployment experience where developers can move from source code to a running cloud application with minimal manual infrastructure configuration.

**One Repository. One Configuration. One Click to Deploy.**

---

*Note: Source2Deploy is currently under development. The architecture and features described above represent the intended system design and development roadmap, not a claim that every feature has already been implemented.*

## Authentication

Source2Deploy uses OpenID Connect Authorization Code with PKCE for login and bearer JWTs for protected service APIs. See the [Auth Service documentation](docs/auth-service/README.md) for local setup, client provisioning and API access.
