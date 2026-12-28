# Tính năng đề xuất: Xuất gói dự án & script tự chạy server (Deploy Bundle Export)

**Trạng thái** · Ghi nhận ý tưởng / kế hoạch tính năng mới ngày 28/12/2026 (chưa triển khai).

## 1. Mục tiêu

Bổ sung tính năng cho phép người dùng Source2Deploy xuất và tải về một gói nén (`.zip` hoặc `.tar.gz`) cho dự án của họ (áp dụng được cho cả luồng ứng dụng đơn `/api/v1/deployments` lẫn nhóm nhiều service `/api/v1/release-groups`), để mang sang máy cá nhân hoặc VPS và chỉ cần chạy một script là dựng và khởi động được server.

## 2. API dự kiến

| API | Quyền | Hành vi |
|---|---|---|
| `GET /api/v1/release-groups/{id}/bundle?format=zip&mode=digest` | `deployment:read` + grant project/repo | Tải trực tiếp gói nén (`Content-Disposition: attachment`) cho các service hợp lệ của nhóm. |
| `GET /api/v1/deployments/{id}/bundle?format=zip&mode=digest` | `deployment:read` | Tải trực tiếp gói nén cho một ứng dụng đơn. |

Hai chế độ (`mode`):
- **`digest`** (mặc định khi đã build xong): sinh `docker-compose.yml` ghim cứng từng image theo `@sha256:...` kèm hướng dẫn đăng nhập registry (nếu dùng registry riêng).
- **`source`** (khi muốn tải về tự build trên máy đích): sinh `docker-compose.yml` dùng `build:` theo đúng `buildContext` và `dockerfilePath` đã phân tích, kèm script clone/checkout đúng `repositoryUrl` và `commitHash` (hoặc giải nén từ snapshot).

## 3. Nội dung gói tải về

```text
<project>-<env>-v<version>/
├── docker-compose.yml        # Định nghĩa service, network nội bộ, port (chỉ expose PUBLIC), depends_on và healthcheck
├── .env.example              # Danh sách tên biến cấu hình từ configRefs (KHÔNG chứa giá trị secret thật)
├── start.sh                  # Script Linux/macOS: kiểm tra Docker/Compose, kiểm tra .env, pull/build, khởi động & chờ healthy
├── start.ps1                 # Script Windows PowerShell tương đương start.sh
├── stop.sh                   # Dừng server an toàn (giữ nguyên dữ liệu volume)
├── stop.ps1                  # Script Windows PowerShell tương đương stop.sh
├── haproxy.cfg               # (Tùy chọn) Sinh khi có service PUBLIC cần định tuyến qua một cổng vào chung
├── manifest-lock.json        # Metadata bất biến: ID, phiên bản manifest, commitHash, digest từng service
└── README.md                 # Hướng dẫn ngắn 3 bước: cấu hình .env -> chạy ./start.sh (hoặc .\start.ps1) -> kiểm tra health/log
```

## 4. Ràng buộc an toàn

1. **Không bao giờ nhúng secret thô** vào gói tải về: `.env.example` chỉ liệt kê tên biến từ `configRefs`; script `start.sh`/`start.ps1` tự kiểm tra và dừng sớm nếu người dùng chưa điền giá trị bắt buộc.
2. **Phân quyền chặt chẽ**: Áp dụng đúng kiểm tra quyền đọc project/environment (và toàn bộ repository nếu là nhóm polyrepo).
3. **Cách ly mạng theo `visibility`**: Service `INTERNAL` chỉ gắn trong Docker network nội bộ, không mở cổng ra host.
4. **Chống injection & path traversal**: Kiểm tra và escape mọi giá trị động khi sinh YAML/script; đảm bảo mọi entry trong file nén không chứa `..` hoặc đường dẫn tuyệt đối.
5. **Tương thích các chế độ phát hành**: Hỗ trợ đơn ứng dụng, monorepo, polyrepo và nhóm phát hành một phần (`PARTIALLY_FAILED` — chỉ xuất các service đủ điều kiện và ghi rõ danh sách bị loại trừ).

## 5. Tiêu chí kiểm thử khi triển khai

- Kiểm thử sinh gói `.zip`/`.tar.gz`: đúng `docker-compose.yml`, không lọt secret thô vào `.env.example`, chặn `403` khi thiếu quyền và `409` khi chưa đủ dữ liệu (manifest/digest).
- Kiểm thử chạy thật trên Docker: tải gói từ API, giải nén ra thư mục tạm, chạy `start.sh`/`start.ps1`, xác nhận service `PUBLIC` phản hồi healthy, service `INTERNAL` không truy cập trực tiếp được từ host, sau đó chạy `stop.sh`/`stop.ps1` dọn sạch.
