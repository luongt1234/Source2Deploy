# Nợ kỹ thuật (Technical Debt) — Source2Deploy

Tài liệu này theo dõi các khoản nợ kỹ thuật lớn của nền tảng (nằm ngoài phạm vi từng tính năng riêng lẻ hoặc kế hoạch `microservices-support`) để ưu tiên xử lý ở các đợt cải tiến tiếp theo.

## Danh mục

| # | Hạng mục | Phạm vi module | Mức độ ưu tiên | Trạng thái | Tài liệu chi tiết |
|---|---|---|---|---|---|
| 1 | Luồng lưu trữ, truy vấn và stream log tập trung | `monitoring-service`, `build-service`, `infrastructure-service`, `deployment-service` | Cao | Đã ghi nhận (28/12/2026) | [logging-pipeline.md](logging-pipeline.md) |
| 2 | Kiến trúc, đồng bộ phân quyền, hợp nhất luồng & giới hạn 1 lượt chạy/project | `project-service`, `deployment-service`, `infrastructure-service`, `deploy-service`, `source-service` | Cao | Đã ghi nhận (30/12/2026) | [architecture-and-sync.md](architecture-and-sync.md) |
| 3 | Bảo mật bí mật, IAM/Policy riêng theo từng service, private Git & cô lập multi-tenant | Toàn bộ service nghiệp vụ | Cao | Đã ghi nhận (29/12/2026) | [security-and-secrets.md](security-and-secrets.md) |
| 4 | Hoàn thiện các service sơ khai, dọn snapshot & chuẩn hóa API | `project-service`, `source-service`, `infrastructure-service`, `deploy-service`, `monitoring-service` | Cao | Đã ghi nhận (29/12/2026) | [service-completeness-and-api.md](service-completeness-and-api.md) |
| 5 | Hạ tầng Cloud thật (Terraform / ECS / Kubernetes) & Multi-Node | `infrastructure-service`, `deploy-service`, `deployment-service` | Trung bình – Cao | Đã ghi nhận (29/12/2026) | [cloud-runtime-and-orchestration.md](cloud-runtime-and-orchestration.md) |
| 6 | Tích hợp LLM hỗ trợ phân tích dự án & nhận diện key cấu hình dị biệt trong `analyzer-service` | `analyzer-service`, `shared/event-contracts` | Trung bình – Cao | Đã ghi nhận (30/12/2026) | [llm-assisted-analysis.md](llm-assisted-analysis.md) |
| 7 | Build, Registry & bảo vệ tải trên API Gateway | `gateway-service`, `build-service`, `deployment-service` | Trung bình | Đã ghi nhận (28/12/2026) | [build-registry-gateway.md](build-registry-gateway.md) |
| 8 | CI/CD, Observability (Tracing/Metrics) & dọn hạ tầng dev | Toàn repo, `shared/service-base`, `docker-compose.yml` | Trung bình | Đã ghi nhận (28/12/2026) | [devops-and-observability.md](devops-and-observability.md) |
