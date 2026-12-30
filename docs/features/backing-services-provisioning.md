# Tính năng đề xuất: Cấu hình & Khởi tạo Backing Services trước khi Deploy (Pre-Deploy Provisioning & Auto Config Binding)

**Trạng thái** · Đã chốt thiết kế ngày 30/12/2026 (chưa triển khai).  
**Module liên quan** · `analyzer-service`, `deployment-service`, `infrastructure-service`, `deploy-service`, `shared/event-contracts`.

---

## 1. Mục tiêu

Giải quyết bài toán khi ứng dụng trong repository cần các **dịch vụ phụ trợ stateful không có mã nguồn để build** (như **PostgreSQL, MySQL, MongoDB, Redis, Kafka, RabbitMQ, MinIO/S3**):

- Cho phép người dùng **ngay tại bước Pre-Deploy (`AWAITING_APPROVAL`)** chọn hoặc thêm các Backing Services cần thiết: **loại service là gì**, **phiên bản bao nhiêu** (từ Catalog an toàn của nền tảng), **chạy ở đâu** (Docker Sandbox / Shared Cluster / Cloud Managed + Region / External BYO) và **gắn vào những ứng dụng nào**.
- Tự động giải quyết bài toán **lệch cấu hình kết nối** trong các file như `appsettings.json` (.NET), `application.yml` (Spring Boot), `.env` (Node/Python/Go) mà **không cần sửa mã nguồn Git, không cần rebuild image và không cần phải tự dựng DB/Redis/Kafka trước khi bấm Deploy**.

---

## 2. Nguyên tắc kiến trúc: Tách Backing Service (Stateful) khỏi App Service (Stateless)

| Khía cạnh | App / Worker Service (`ServiceDefinition`) | Backing Service (`BackingResource`) |
|---|---|---|
| Trạng thái | Stateless — thay thế mỗi lần deploy/rollback | **Stateful** — giữ nguyên dữ liệu qua mọi lần nâng cấp/rollback |
| Vòng đời | Gắn với từng `release-group` | Gắn với **`(projectId, environment)`** (bảng `environment_resources` độc lập) |
| Lần deploy sau | Build / rollout bản mới | Mặc định **tái sử dụng (`REUSE`)**, không tạo lại hay xóa dữ liệu cũ |
| Nguồn chạy | Build từ mã nguồn trong Git | Chỉ lấy từ **Catalog Allowlist** đã kiểm chứng (digest cố định / Terraform module) hoặc `EXTERNAL` |
| Mạng & Quyền | `PUBLIC` hoặc `INTERNAL` | Luôn **`INTERNAL`**, sinh credential riêng theo service lưu trong **Vault KV v2** |

> **An toàn bắt buộc**: Tuyệt đối không thực thi nguyên văn block `image:` / `volumes:` trong `docker-compose.yml` của người dùng. Analyzer chỉ trích xuất **ý định (intent)** và đối chiếu với Catalog Allowlist của nền tảng.

---

## 3. Ba chế độ cấp phát (Placement Modes)

1. **`EXTERNAL` (Bring Your Own — BYO)**: Dùng DB/Redis/Kafka có sẵn bên ngoài (AWS RDS, Neon, Upstash, Confluent, server riêng); chỉ cần gắn tham chiếu secret trong Vault.
2. **`SHARED_LOGICAL`** *(phù hợp Dev/Sandbox, tiết kiệm tài nguyên)*: Dùng cụm nền tảng dựng sẵn và tự tạo tài nguyên logic cô lập (PostgreSQL database + role riêng, Redis ACL + prefix, Kafka topic prefix + ACL, MinIO bucket + IAM policy).
3. **`DEDICATED_MANAGED`**:
   - Trên **Docker Sandbox**: chạy container riêng theo Catalog (`postgres:16`, `redis:7.2`, `kafka-kraft:3.8`…) có persistent volume, giới hạn CPU/RAM/Disk, không mở cổng ra ngoài.
   - Trên **Cloud Production**: chạy Terraform module tạo dịch vụ managed (AWS RDS, ElastiCache, MSK, S3) hoặc Kubernetes Operator (CloudNativePG, Strimzi) theo region/tier người dùng chọn.

---

## 4. Liên kết trễ (Late Binding) — 1 cú bấm Deploy, không cần dựng DB trước

Ở màn hình Pre-Deploy, người dùng **không điền IP/host/password thật**, mà chỉ gán **tham chiếu logic** từ tên key của app sang `resourceKey` của Backing Service (ví dụ `ConnectionStrings__OrderDb` ⟵ `{{resource:main-db.npgsqlConnStr}}`).

```mermaid
flowchart LR
    P["1. Pre-Deploy (chưa chạy gì)<br/>- Chọn tạo main-db (Postgres 16)<br/>- Gắn ConnectionStrings__OrderDb<br/>  -> {{main-db.npgsqlConnStr}}"] -->|"Bấm Deploy 1 lần"| B1["2. infrastructure-service<br/>Tạo main-db (hoặc REUSE nếu đã có)<br/>-> Chờ READY -> Lưu host/port/user/pass vào Vault"]
    B1 --> B2["3. Resolve trễ (Late Binding)<br/>Đọc Vault, ghép đúng định dạng Npgsql/JDBC/URI<br/>-> Bơm vào container order-api"]
    B2 --> B3["4. deploy-service<br/>Khởi chạy order-api (DB đã sẵn sàng)"]
```

**Lợi ích vận hành**: Nếu sau này `main-db` đổi IP, chuyển node/cloud hoặc xoay vòng mật khẩu, cấu hình binding của app vẫn giữ nguyên và tự nhận giá trị mới từ Vault ở lần rollout/restart kế tiếp.

---

## 5. Giải quyết lệch file cấu hình: 4 tầng Config Binding & 5 bước phát hiện Key

### A. 4 tầng Config Binding (không sửa Git, không rebuild image)
1. **Tầng 1 — Ghi đè bằng Biến môi trường chuẩn của Framework (Ưu tiên số 1)**:
   - Mỗi Backing Service xuất ra bộ thuộc tính chuẩn trong Vault: `host`, `port`, `database`, `username`, `password`, `uri`, `jdbcUri`, `npgsqlConnStr`.
   - **.NET (`appsettings.json`)**: dùng dấu `__` để ghi đè key lồng nhau (vd `ConnectionStrings__OrderDb`, `Redis__Host`, `Kafka__BootstrapServers`).
   - **Spring Boot (`application.yml` / `.properties`)**: `SPRING_DATASOURCE_URL` (`jdbc:...`), `SPRING_DATA_REDIS_HOST`, `SPRING_KAFKA_BOOTSTRAP_SERVERS`.
   - **Node / Python / Go**: đúng tên env mà app đọc (`DATABASE_URL`, `REDIS_URL`, `KAFKA_BOOTSTRAP_SERVERS`…).
2. **Tầng 2 — Bảng Binding Mapping tùy biến theo từng file config**: cho phép ánh xạ vào bất kỳ key tùy chỉnh nào kèm format/template (`Host={{host}};Port={{port}};...`).
3. **Tầng 3 — Mount file cấu hình bổ sung động (Fallback khi app không đọc env)**: sinh file override trong tmpfs / Secret volume từ Vault (vd `appsettings.Production.json` với `ASPNETCORE_ENVIRONMENT=Production`, hoặc `application-s2d.yml` với `SPRING_CONFIG_ADDITIONAL_LOCATION`), tự xóa khi container dừng.
4. **Tầng 4 — DNS Alias nội bộ + Cảnh báo sớm Hardcode**: hỗ trợ gắn network alias khớp tên host trong Compose (`postgres`, `redis`, `kafka`) khi cần; phát cảnh báo `finding` ở bước phân tích nếu phát hiện hardcode `localhost:5432` trong code nguồn.

### B. 5 bước phát hiện chính xác tên Key kết nối của người dùng
1. **Quét theo giá trị (Value-based)**: duyệt cây JSON/YAML/Properties (`appsettings.json`, `application.yml`, `.env.example`) tìm các mẫu `jdbc:`, `postgresql://`, `Host=...;Database=...`, `redis://`, `...:6379`, `...:9092`, `amqp://` để rút ra đúng đường dẫn key dù đặt tên tùy ý.
2. **Quét theo cấu trúc Key & Quy ước Framework**: bắt các key để trống `""` hoặc `${PLACEHOLDER}` dưới `ConnectionStrings.*`, `spring.datasource.*`, `spring.data.redis.*`, `spring.kafka.*`, hoặc object có cụm `host` + `port` + `password`/`database`/`bucket`.
3. **Quét tĩnh tham chiếu trong mã nguồn (không chạy code)**: bắt `GetConnectionString("OrderDb")`, `GetSection("RedisSettings")` (.NET); `@Value("${...}")`, `@ConfigurationProperties(prefix=...)` (Spring); `process.env.X`, `os.getenv("X")`, `os.Getenv("X")` (Node/Python/Go).
4. **LLM bổ trợ cho cấu trúc dị biệt** *(gắn với [llm-assisted-analysis.md](../tech-debt/llm-assisted-analysis.md))*: chỉ gửi khung file config (đã xóa giá trị nhạy cảm) + file khởi tạo DI/Startup để gợi ý key kèm bằng chứng và đặt `requiresConfirmation = true`.
5. **Dropdown xác nhận & lưu cố định ở Pre-Deploy**: Analyzer xuất sẵn danh sách toàn bộ leaf key trong file config để người dùng xác nhận hoặc chọn lại từ dropdown (hoặc nhập tay); lưu mapping ở cấp `(projectId, environment, serviceKey)` để từ lần deploy thứ 2 trở đi tự áp dụng lại.

---

## 6. Ví dụ payload tại bước Approve / Pre-Deploy

```json
{
  "manifestVersion": 1,
  "selectedServices": ["order-api", "worker"],
  "backingServices": [
    {
      "resourceKey": "main-db",
      "type": "POSTGRES",
      "version": "16",
      "placement": { "mode": "DEDICATED_SANDBOX", "target": "docker-node-1", "storageGb": 10 },
      "bindings": [
        { "serviceKey": "order-api", "targetKey": "ConnectionStrings__OrderDb", "format": "NPGSQL" },
        { "serviceKey": "worker", "targetKey": "SPRING_DATASOURCE_URL", "format": "JDBC" }
      ]
    },
    {
      "resourceKey": "cache",
      "type": "REDIS",
      "version": "7.2",
      "placement": { "mode": "SHARED_LOGICAL" },
      "bindings": [
        { "serviceKey": "order-api", "targetKey": "MyCache__Endpoint", "template": "{{host}}:{{port}}" }
      ]
    }
  ]
}
```

## 7. Liên kết với các tính năng & nợ kỹ thuật khác

- **Xuất gói triển khai tự chạy** ([deploy-bundle-export.md](deploy-bundle-export.md)): tái sử dụng danh sách `backingServices` đã cấu hình để tự sinh kèm service `postgres`/`redis`/`kafka` (có volume & healthcheck) trong `docker-compose.yml` tải về.
- **IAM & Policy theo từng service** ([security-and-secrets.md](../tech-debt/security-and-secrets.md)): mỗi app chỉ được đọc secret và kết nối đúng Backing Service đã khai báo trong `bindings`.

## 8. Tiêu chí kiểm thử khi triển khai

- Analyzer phát hiện đúng key kết nối tùy biến từ `appsettings.json` (`.NET`), `application.yml` (`Spring Boot`) và `.env.example` (Node/Python/Go) mà không lưu bất kỳ giá trị bí mật thô nào.
- Chặn `400`/`403` nếu chọn loại/phiên bản ngoài Catalog Allowlist hoặc vượt quota môi trường.
- Integration test trên Docker thật: bấm Deploy 1 lần với 1 app `.NET` (có `appsettings.json` trỏ `localhost:5432`) + chọn tạo `POSTGRES 16` + binding `ConnectionStrings__OrderDb` → nền tảng tự dựng Postgres trước, bơm env qua Vault, app khởi động kết nối thành công; deploy lần 2 tự `REUSE` không mất dữ liệu; rollback app giữ nguyên dữ liệu DB.
