# Source2Deploy

**Nền tảng Phân tích Mã nguồn, Đóng gói Container & Triển khai Đám mây Tự động**

Source2Deploy là nền tảng tự động hóa triển khai ứng dụng, cho phép lập trình viên triển khai trực tiếp từ kho mã nguồn GitHub mà không cần cấu hình thủ công Docker, container registry hay hạ tầng đám mây.

Nền tảng thực hiện phân tích mã nguồn, sinh hoặc xác minh cấu hình Docker build, build container image, cấp phát hạ tầng (Docker sandbox / Terraform) và triển khai ứng dụng (sandbox rollout / AWS ECS Fargate).

Mục tiêu của hệ thống là đơn giản hóa toàn bộ vòng đời triển khai thành một quy trình thống nhất.

---

## 1. Tổng quan dự án

Theo cách truyền thống, để triển khai một ứng dụng, lập trình viên phải thực hiện nhiều thao tác thủ công:

- Phân tích cấu trúc ứng dụng và các thành phần phụ thuộc.
- Viết và duy trì các file Dockerfile.
- Build và quản lý Docker image.
- Cấu hình container registry.
- Cấp phát hạ tầng đám mây.
- Cấu hình cân bằng tải (load balancer) và tự động mở rộng (auto-scaling).
- Triển khai ứng dụng và giám sát sức khỏe hệ thống.

Source2Deploy hướng tới việc tự động hóa các bước này. Lập trình viên chỉ cần kết nối kho GitHub, cấu hình tùy chọn triển khai và kích hoạt phát hành.

```text
GitHub Repository
       |
       v
Phân tích mã nguồn (Analyzer)
       |
       v
Sinh / Xác minh Dockerfile
       |
       v
Build Docker Image
       |
       v
Đẩy Image lên Registry (Zot / Harbor / AWS ECR)
       |
       v
Cấp phát hạ tầng (Docker Sandbox / Terraform)
       |
       v
Triển khai & Rollout (Sandbox / AWS ECS Fargate)
       |
       v
Ứng dụng vận hành & Giám sát
```

## 2. Tính năng chính

### Phân tích mã nguồn
- Kết nối kho mã nguồn GitHub.
- Nhận diện ngôn ngữ lập trình và framework (Java, Node.js, Python, .NET, Go, Dockerfile).
- Xác định phiên bản runtime và công cụ build.
- Phát hiện cổng ứng dụng, entry point, phân loại ứng dụng/worker/thư viện trong monorepo.
- Tạo kế hoạch build (`BuildPlan`) và đề xuất manifest.

### Đóng gói container tự động
- Tự động sinh hoặc xác minh Dockerfile sẵn có.
- Build Docker image độc lập bằng worker (`simulated`, `local`, `isolated` rootless BuildKit, `harbor`, `ecr`).
- Quét lỗ hổng Trivy, tạo SBOM và ký chứng thực Ed25519 ở chế độ `isolated`.
- Ghi nhận lịch sử build và gắn tag/digest theo phiên bản phát hành.

### Quản lý Container Registry
- Hỗ trợ registry cục bộ (Zot), Harbor (robot account + Bearer token + kiểm tra immutability) và AWS ECR.
- Tách repository theo project và service.
- Xác minh và lưu digest bất biến (`@sha256:...`).

### Hạ tầng dưới dạng mã (Infrastructure as Code) & Sandbox
- Cấp phát hạ tầng Docker sandbox cô lập (mạng riêng, DNS nội bộ, HAProxy, Vault KV v2, migration PostgreSQL, chính sách giữ image).
- Hướng tới cấp phát hạ tầng AWS bằng Terraform (ECS, ALB, Auto Scaling, S3 state).

### Triển khai tự động
- Điều phối rollout nhiều service theo thứ tự `readyAfter` và kiểm tra readiness.
- Hỗ trợ nâng cấp phiên bản, chuyển lưu lượng, rollback có xác minh, hủy rollout và phát hành một phần (`PARTIAL`).
- Hỗ trợ luồng ứng dụng đơn hướng tới AWS ECS Fargate.

### Giám sát
- Theo dõi trạng thái triển khai và tiến độ từng service trong nhóm phát hành.
- Thu thập log, số liệu runtime (CPU, RAM, restart, độ trễ, tỷ lệ lỗi) và phát cảnh báo qua Kafka.

## 3. Kiến trúc hệ thống

Source2Deploy được xây dựng theo kiến trúc microservices với **Java 21** và **Spring Boot**.

Mỗi microservice đảm nhiệm một công đoạn độc lập trong vòng đời triển khai và giao tiếp bất đồng bộ qua **Apache Kafka**.

### Sơ đồ tổng quan

```text
                  Lập trình viên
                        |
                        v
                 React Frontend
                        |
                        v
                   API Gateway
                        |
          +-------------+-------------+
          |                           |
          v                           v
    Project Service          Deployment Service
                                      |
                                      v
                                Apache Kafka
                                      |
          +-------------+-------------+-------------+
          |             |             |             |
       Analyzer       Build    Infrastructure     Deploy
          |             |             |             |
      Phân tích    Build & đẩy   Cấp phát       Triển khai &
      mã nguồn     image         hạ tầng        rollout
                                                    |
                                                    v
                                                 Ứng dụng
```

### Trách nhiệm của từng Microservice

| Service | Cổng | Trách nhiệm |
|---|---|---|
| API Gateway | `8080` | Định tuyến request, CORS, xác thực OAuth2.1 JWT và thêm Gateway hop header |
| Project Service | `8081` | Quản lý dự án, danh mục nhiều repository và phân quyền theo từng repo |
| Deployment Service | `8082` | Điều phối luồng ứng dụng đơn & nhiều service (`release-groups`), lập lịch build, tái sử dụng build theo thay đổi, inbox/outbox và báo cáo runtime |
| Analyzer Service | `8083` | Phân tích mã nguồn dựa trên tín hiệu, phân loại thành phần monorepo, giải quyết build context/phụ thuộc và tạo `BuildPlan` |
| Build Service | `8084` | Build container (`simulated`, `local`, `isolated` rootless BuildKit, `harbor`, `ecr`), ký chứng thực Trivy/SBOM/Ed25519 và xuất bản registry |
| Infrastructure Service | `8086` | Cấp phát Docker sandbox (mạng, DNS, HAProxy, Vault KV v2, migration PostgreSQL, giữ image) và luồng mô phỏng AWS cho ứng dụng đơn |
| Deploy Service | `8087` | Điều phối rollout sandbox (readiness gate, nâng cấp, rollback có xác minh, hủy/thử lại) và luồng mô phỏng ECS cho ứng dụng đơn |
| Monitoring Service | `8088` | Thu thập log tiến độ deployment/release-group, tổng hợp chỉ số runtime và cảnh báo |
| Auth Service | `8089` | Authorization Server chuẩn OAuth2.1 / OIDC, quản lý tài khoản, vai trò và quyền hạn |
| Source Service | `8090` | Clone Git, đóng gói snapshot lên MinIO/S3, xử lý GitHub webhook và outbox |

## 4. Luồng triển khai

Source2Deploy hỗ trợ hai luồng làm việc:

- **Luồng ứng dụng đơn (`/api/v1/deployments`)**: Xem [sơ đồ luồng xử lý và danh mục sự kiện Kafka](docs/deployment-flow.md) để nắm chi tiết cách hoạt động hiện tại và các bước mô phỏng AWS.
- **Luồng nhóm nhiều service (`/api/v1/release-groups`)**: Phân tích một hoặc nhiều snapshot (monorepo/polyrepo) thành manifest đề xuất, cho phép người dùng chọn tập service và duyệt, build song song (có thể tái sử dụng image khi không đổi), cấp phát hạ tầng/database/secret trên Docker sandbox và điều phối rollout, nâng cấp, rollback, giám sát runtime. Xem [tổng quan hỗ trợ microservices](docs/microservices-support/README.md) và [kế hoạch triển khai từng bước](docs/microservices-support/implementation-plan.md).

Một quy trình triển khai điển hình gồm các bước sau:

**Bước 1 – Đăng ký dự án**

Lập trình viên kết nối kho GitHub và chọn nhánh cần triển khai.

**Bước 2 – Phân tích mã nguồn**

`analyzer-service` kiểm tra snapshot mã nguồn để nhận diện ngôn ngữ lập trình, framework, phiên bản runtime, công cụ build, cổng ứng dụng và phụ thuộc.

**Bước 3 – Sinh hoặc xác minh Dockerfile**

Dựa trên kết quả phân tích, hệ thống xác minh Dockerfile sẵn có hoặc tạo công thức build phù hợp.

**Bước 4 – Build Docker Image**

`build-service` build ứng dụng thành container image trên build worker cô lập.

**Bước 5 – Xuất bản lên Image Registry**

`build-service` xác minh digest trên registry trước khi báo build thật thành công. Cấu hình mặc định chạy ở chế độ `simulated`. Xem [các chế độ build, API và kiểm thử tích hợp](docs/build-service/README.md) để cấu hình BuildKit cục bộ, Harbor hoặc Amazon ECR.

**Bước 6 – Cấp phát hạ tầng**

`infrastructure-service` chuẩn bị tài nguyên chạy ứng dụng (Docker sandbox hoặc Terraform cho AWS).

**Bước 7 – Triển khai ứng dụng**

`deploy-service` thực hiện rollout container theo thứ tự phụ thuộc hoặc cập nhật ECS Task Definition / Service.

**Bước 8 – Kiểm tra sức khỏe (Health Check)**

Hệ thống kiểm tra trạng thái sẵn sàng và độ ổn định của ứng dụng trước khi xác nhận phát hành thành công.

## 5. Công nghệ sử dụng

| Nhóm | Công nghệ |
|---|---|
| Backend | Java 21, Spring Boot |
| Frontend (dự kiến) | React, TypeScript |
| API Gateway | Spring Cloud Gateway |
| Giao tiếp bất đồng bộ | Apache Kafka |
| Cơ sở dữ liệu | PostgreSQL |
| Bộ nhớ đệm | Redis |
| Quản lý mã nguồn | GitHub API / Git |
| Đóng gói container | Docker / BuildKit |
| Container Registry | Zot, Harbor, AWS ECR |
| Điều phối container | Docker Sandbox, AWS ECS Fargate (mục tiêu) |
| Hạ tầng dạng mã | Terraform (mục tiêu) |
| Nền tảng đám mây | Amazon Web Services (mục tiêu) |
| Quản lý bí mật & Giám sát | HashiCorp Vault, Actuator, AWS CloudWatch (mục tiêu) |

## 6. Kiến trúc hạ tầng mục tiêu trên AWS

Source2Deploy hướng tới sử dụng các dịch vụ AWS để vận hành ứng dụng người dùng ở môi trường production:

- **Amazon ECR:** Lưu trữ Docker image.
- **Amazon ECS:** Quản lý các ứng dụng chạy bằng container.
- **AWS Fargate:** Chạy container không cần quản trị máy chủ EC2.
- **Application Load Balancer (ALB):** Phân phối lưu lượng truy cập.
- **Auto Scaling:** Tự động điều chỉnh số lượng task đang chạy.
- **Amazon S3:** Lưu trữ Terraform state và artifact triển khai.
- **AWS CloudWatch:** Thu thập log và chỉ số giám sát.
- **Terraform:** Tự động hóa cấp phát hạ tầng.

## 7. Cấu trúc dự án

```text
Source2Deploy/
│
├── pom.xml                               # Maven parent gốc & quản lý phiên bản phụ thuộc
├── docker-compose.yml                    # Stack local (Postgres, Kafka, Redis, MinIO, các service)
├── .env.example                          # Mẫu biến môi trường
│
├── gateway-service/                      # Spring Cloud Gateway (8080)
├── auth-service/                         # OAuth2.1 / OIDC Auth Server (8089)
├── project-service/                      # Quản lý dự án & kho mã nguồn (8081)
├── deployment-service/                   # Điều phối triển khai & release-groups (8082)
├── analyzer-service/                     # Phân tích mã nguồn (8083)
├── build-service/                        # Build container & xuất bản registry (8084)
├── infrastructure-service/               # Cấp phát hạ tầng (8086)
├── deploy-service/                       # Rollout & triển khai (8087)
├── monitoring-service/                   # Log & giám sát (8088)
├── source-service/                       # Lấy mã nguồn Git, snapshot & webhook (8090)
│
├── shared/
│   ├── event-contracts/                  # DomainEvent envelope, KafkaTopics & BuildPlanDto
│   ├── resource-security/                # Xác thực JWT, GatewayHop & ApiPermissions
│   └── service-base/                     # ApiResponse, MessageCode, i18n (vi/en), BaseJpaEntity, @CurrentUser
│
├── infrastructure/
│   └── docker/
│       └── init-db.sql                   # Khởi tạo 8 database nghiệp vụ trong PostgreSQL
│
├── docs/
│   ├── software-overview.md              # Tổng quan phần mềm, danh mục tính năng & sơ đồ luồng hoạt động
│   ├── architecture.md                   # Kiến trúc hệ thống & quy tắc DDD
│   ├── deployment-flow.md                # Luồng triển khai & danh mục sự kiện Kafka
│   ├── i18n-and-response-standard.md     # Chuẩn đa ngôn ngữ (vi/en) & mã phản hồi
│   ├── auth-service/                     # Tài liệu Auth Service (OAuth2.1, JWT, RBAC, bảo mật)
│   ├── project-service/                  # Kế hoạch triển khai project-service & đồng bộ phân quyền
│   ├── source-service/                   # Kế hoạch triển khai source-service
│   ├── deployment-service/               # Kế hoạch máy trạng thái deployment-service
│   ├── analyzer-service/                 # Kế hoạch bộ phân tích analyzer-service
│   ├── build-service/                    # Chế độ build & kiểm thử build-service
│   ├── features/                         # Ghi chú các tính năng mới dự kiến
│   ├── tech-debt/                        # Danh mục nợ kỹ thuật của nền tảng
│   └── microservices-support/            # Thiết kế, hướng dẫn & kết quả kiểm chứng Bước 0–10.5
│
└── README.md
```

## 8. Cài đặt & Phát triển cục bộ

### Yêu cầu môi trường
- **Java 21 (JDK 21 LTS)**
- **Apache Maven 3.9+**
- **Docker & Docker Compose**

### Build toàn bộ Monorepo
Biên dịch reactor và chạy kiểm thử đơn vị cùng kiểm thử tích hợp PostgreSQL:
```bash
mvn clean test
```

### Chạy hạ tầng và các Microservice ở môi trường local
1. Sao chép file mẫu biến môi trường:
   ```bash
   cp .env.example .env
   ```
2. Khởi chạy hạ tầng lõi (PostgreSQL đa database, Auth PostgreSQL, Kafka broker, Redis, MinIO) và toàn bộ backend microservices:
   ```bash
   docker compose up -d
   ```
3. Kiểm tra trạng thái hoạt động của các service:
   - **API Gateway**: `http://localhost:8080/actuator/health`
   - **Auth Service**: `http://localhost:8089/actuator/health`
   - **Source Service**: `http://localhost:8090/actuator/health`
   - **MinIO Console**: `http://localhost:9001` (S3 API tại `http://localhost:9000`, bucket mặc định `source2deploy-artifacts`)
   - Mọi **API nghiệp vụ** đi qua API Gateway; giao tiếp sự kiện giữa các service đi qua Kafka.

### Tài liệu chuyên sâu
- [Tổng quan phần mềm & sơ đồ luồng hoạt động](docs/software-overview.md)
- [Tài liệu kiến trúc hệ thống](docs/architecture.md)
- [Luồng triển khai & tham chiếu sự kiện Kafka](docs/deployment-flow.md)
- [Nhóm phát hành nhiều service & Sandbox Rollout](docs/microservices-support/README.md)
- [Tính năng đề xuất: Xuất gói dự án tự chạy server](docs/features/deploy-bundle-export.md)
- [Tính năng đề xuất: Khởi tạo Backing Services & Auto Config Binding](docs/features/backing-services-provisioning.md)
- [Danh mục nợ kỹ thuật nền tảng](docs/tech-debt/README.md)
- [Các chế độ Build Service & kiểm thử tích hợp](docs/build-service/README.md)
- [Chuẩn đa ngôn ngữ (`vi`/`en`) & mã phản hồi API](docs/i18n-and-response-standard.md)
- [Thư viện dùng chung `shared/service-base`](shared/service-base/README.md)
- [Tài liệu Auth Service](docs/auth-service/README.md)

---

## 9. Lộ trình phát triển (MVP)

Dự án được hoạch định theo lộ trình MVP bán thời gian 16 tuần:

| Giai đoạn | Mô tả |
|---|---|
| Giai đoạn 1 | Nền tảng dự án và tích hợp GitHub |
| Giai đoạn 2 | Bộ phân tích mã nguồn (`analyzer-service`) |
| Giai đoạn 3 | Build Docker image và tích hợp container registry (Zot / Harbor / AWS ECR) |
| Giai đoạn 4 | Triển khai ứng dụng (Docker sandbox / AWS ECS Fargate) |
| Giai đoạn 5 | Cấp phát hạ tầng với Terraform |
| Giai đoạn 6 | Cân bằng tải (ALB) và tự động mở rộng (Auto Scaling) |
| Giai đoạn 7 | Giám sát, kiểm thử và hoàn thiện tài liệu |

## 10. Hướng mở rộng trong tương lai

Các khả năng dự kiến phát triển tiếp theo:

- **Xuất gói triển khai tự chạy (Deploy Bundle Export)** ([tài liệu tính năng](docs/features/deploy-bundle-export.md)): Cho phép tải về gói `.zip`/`.tar.gz` gồm `docker-compose.yml`, `.env.example` và script `start`/`stop` (`.sh` & `.ps1`) để người dùng tự chạy server trên máy cá nhân hoặc VPS bằng một lệnh.
- **Khởi tạo Backing Services & Auto Config Binding** ([tài liệu tính năng](docs/features/backing-services-provisioning.md)): Cho phép chọn khởi tạo DB/Redis/Kafka/MinIO (loại, phiên bản từ Catalog, nơi chạy) ngay trước khi deploy và tự động ánh xạ vào file cấu hình (`appsettings.json`, `application.yml`, env) qua Vault bằng Late Binding.
- Triển khai trên Kubernetes.
- Tích hợp Google Cloud Run và hỗ trợ đa đám mây (multi-cloud).
- Cấu hình tên miền riêng và HTTPS/TLS tự động.
- Giám sát nâng cao và ước tính chi phí tài nguyên.
- Tích hợp sâu GitHub Actions và webhook tự kích hoạt phát hành.

## 11. Mục tiêu sản phẩm

Source2Deploy hướng tới trải nghiệm triển khai thống nhất, giúp lập trình viên đưa ứng dụng từ mã nguồn lên môi trường vận hành với ít cấu hình hạ tầng thủ công nhất.

**Một kho mã nguồn. Một cấu hình. Một cú nhấp để triển khai.**

---

*Lưu ý: Source2Deploy hiện vẫn đang trong quá trình phát triển. Kiến trúc và danh sách tính năng nêu trên phản ánh định hướng thiết kế tổng thể của hệ thống, không đồng nghĩa mọi thành phần cloud (như Terraform/AWS ECS production) đều đã hoàn thiện đầy đủ.*

## Xác thực & Phân quyền

Source2Deploy sử dụng chuẩn **OpenID Connect Authorization Code với PKCE** để đăng nhập và **Bearer JWT** cho các API được bảo vệ. Xem [tài liệu Auth Service](docs/auth-service/README.md) để biết cách thiết lập cục bộ, đăng ký OAuth client và truy cập API.
