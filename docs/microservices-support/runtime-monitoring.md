# Bước 9.3 — Giám sát runtime theo nhóm và service

[Kế hoạch](implementation-plan.md#step-9) · [Rollout lần đầu](rollout.md) · [Nâng cấp và phục hồi](rollout-upgrades.md)

Khi một nhóm bắt đầu rollout, worker trên Docker Engine lấy mẫu các container thuộc đúng lệnh. Việc lấy mẫu tiếp tục khi nhóm đang phục vụ. Sau khi thu hồi, API vẫn trả các mẫu đã lưu. Trạng thái build và quyết định rollout cuối cùng vẫn được đọc qua API chi tiết nhóm.

## Đọc báo cáo

Dùng token có quyền `deployment:read` qua gateway. [API](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/presentation/controller/ReleaseGroupController.java) kiểm tra người gọi là chủ nhóm và vẫn có quyền trên project, môi trường, repository. Không gửi trực tiếp các header danh tính nội bộ.

```powershell
$headers = @{Authorization = "Bearer $env:ACCESS_TOKEN"}
$url = "http://localhost:8080/api/v1/release-groups/$env:RELEASE_GROUP_ID/runtime"
$report = (Invoke-RestMethod -Uri $url -Headers $headers).data
$report.samples | Select-Object -First 5 from,until,cpuPercent,memoryBytes,restartCount,partial
$report.digestHistory
$report.alerts

$api = (Invoke-RestMethod -Uri "$($url)?serviceKey=api&limit=5" -Headers $headers).data
$api.samples[0].services.api
$api.samples[0].services.api.logs
```

| Tham số | Hành vi |
|---|---|
| `serviceKey` | Bỏ trống tham số để xem cả nhóm. Khi có giá trị, chỉ trả service đó trong các mẫu và lịch sử, tính lại số tổng theo bộ lọc. Cảnh báo vẫn ở cấp nhóm. Khóa ngoài nhóm trả 404. |
| `limit` | Từ 1 đến 60, mặc định 10. Áp dụng riêng cho số mẫu và số mục lịch sử. Giá trị ngoài khoảng trả 400. |

Các trường bên trong `data` gồm `samples`, `digestHistory` và `alerts`. Mảng rỗng cho biết chưa có dữ liệu tương ứng. Mẫu mới nhất đứng đầu. Kiểm tra `until` trước khi sử dụng vì Docker, Kafka hoặc worker có thể đang gián đoạn.

### Ý nghĩa số liệu

| Trường trong một mẫu | Cách đọc |
|---|---|
| `from`, `until` | Cửa sổ log và truy cập, lấy cả thời điểm đầu, loại thời điểm cuối. CPU, RAM và trạng thái đến từ lần đọc Docker ở cuối khoảng này. |
| `services.<key>.state`, `health`, `image` | Trạng thái container, Docker health và image theo digest. Khi không đối chiếu được nhãn hay digest, trạng thái là `UNAVAILABLE`. |
| `cpuPercent`, `memoryBytes` | Phần trăm CPU và RAM từ `docker stats`. CPU có thể trên 100% khi sử dụng nhiều lõi. RAM quy đổi từ đơn vị Docker hiển thị nên có sai số làm tròn. |
| `restartCount` | Bộ đếm restart do Docker ghi nhận của container hiện tại. Thay container có thể làm bộ đếm về 0. |
| `ingress` | Lưu lượng HAProxy có tên backend và IP phục vụ trùng với service. `requests` đếm các phản hồi nhận diện được, `errors` đếm HTTP 5xx, `totalLatencyMs` cộng thời gian xử lý HTTP từ HAProxy. Không tính request bị chặn trước backend, lỗi chưa xác định được IP hoặc traffic nội bộ. |
| `probes` | Thời lượng và mã thoát của các lần Docker health check đã hoàn tất. Lỗi khi mã thoát khác 0. Docker chỉ giữ một số lần kiểm tra gần nhất. |
| `averageLatencyMs`, `errorRate` | Trong `ingress` và `probes`, lần lượt là tổng thời gian và số lỗi chia cho tổng số lần. Tỷ lệ có miền 0–1. Khi số lần bằng 0, giá trị trung bình và tỷ lệ là `null`. |
| `services.<key>.logs` | Tối đa 50 dòng đã phân loại gồm thời điểm, mức độ, loại sự kiện và mã HTTP nếu nhận diện được. Không đưa thông điệp tự do, URL, header, IP, cấu hình hay output của probe lên Kafka. |
| `partial` | Có nguồn không đọc được hoặc có khả năng mất dòng do giới hạn thu thập. Kiểm tra từng service trước khi dùng tổng của nhóm. |

[RuntimeReport](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/domain/model/RuntimeReport.java) cộng các số đo hiện có, giữ `null` khi không có nguồn và tính tỷ lệ từ tổng số lần. Ví dụ, một service có 1 lỗi trong 3 request, service khác có 0 lỗi trong 1 request thì tỷ lệ lỗi của nhóm là 25%.

### Lịch sử và cảnh báo

- `digestHistory` lấy các lần rollout đã kết thúc của cùng chủ nhóm, project, môi trường và repository. `images` là bộ digest được thử, `previousImages` là bộ ổn định trước đó. Đọc `phase` để phân biệt `HEALTHY`, `ROLLED_BACK` và `ROLLBACK_FAILED`. Với dữ liệu ghi trước V10 có thể thiếu thời điểm quyết định.
- `alerts` chỉ thuộc nhóm đang xem. [RolloutAlerts](../../monitoring-service/src/main/java/com/source2deploy/monitoringservice/runtime/RolloutAlerts.java) phát `ROLLOUT_TIMEOUT` khi nhận quyết định quá hạn và `ROLLBACK_FAILED` khi không xác nhận được phục hồi. Một lệnh có thể nhận cả hai. Các cảnh báo có thể đến muộn hơn quyết định do dùng topic riêng.
- Có thể đăng ký consumer đọc `group.runtime.alerts` để tích hợp kênh trực ca. Chưa cấu hình gửi ra email hay chat. Bước này chưa tự rollback khi service đang phục vụ suy giảm sau khi đã được đánh dấu ổn định.

## Luồng dữ liệu và cấu hình

```mermaid
flowchart LR
    W[Docker Engine] --> I[infrastructure-service]
    P[HAProxy] --> I
    I -->|group.runtime.samples| G[deployment-service]
    D[deploy-service] -->|group.rollout.events| G
    D -->|group.rollout.events| M[monitoring-service]
    M -->|group.runtime.alerts| G
    U[Chủ nhóm] -->|GET runtime| A[Gateway]
    A -->|deployment:read| G
```

1. Chạy Flyway V8 ở infrastructure-service, V2 ở monitoring-service và V10 ở deployment-service. Nâng cả gateway để nhận [quy tắc quyền đọc](../../shared/resource-security/src/main/java/com/source2deploy/security/ApiPermissions.java). Giữ cấu hình [sandbox](sandbox-runtime.md) và [rollout](rollout.md).
2. Nếu Kafka tắt tự tạo topic, tạo `group.runtime.samples` và `group.runtime.alerts`. Chỉ cấp quyền ghi tương ứng cho infrastructure-service và monitoring-service. Cấp quyền đọc cả hai cho deployment-service và quyền đọc `group.rollout.events` cho monitoring-service.
3. Đặt `release.sandbox.sample-seconds` trên infrastructure-service. Mặc định 15 giây, giá trị không dương tắt lấy mẫu. Khoảng thực tế tùy số nhóm, tốc độ Docker và Kafka. [SandboxSampling](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxSampling.java) chỉ lấy mẫu lệnh có revision rollout và đang ở `PREPARED` trên đúng Engine. Giao dịch lấy mẫu khóa hàng riêng, tách khỏi quyết định khởi chạy và rollback.
4. [DockerTelemetry](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/DockerTelemetry.java) đọc theo container ID sau khi đối chiếu lệnh, phạm vi và image. Worker đọc tối đa 2.000 dòng proxy mỗi khoảng. Proxy cũ thiếu nhãn `s2d.access` chưa có định dạng log này, nên `ingress` có thể là `null`. Chỉ tạo lại proxy khi đã có kế hoạch bảo trì. Không tự thay proxy đang phục vụ.
5. Mẫu và cảnh báo được lưu trong PostgreSQL trước khi gửi. Khi gửi lỗi, worker thử lại cùng event ID. [ReleaseRuntimeStore](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/ReleaseRuntimeStore.java) kiểm tra ID lệnh, nhóm, project, môi trường, phiên bản manifest và toàn bộ digest của mẫu. Mỗi nhóm giữ tối đa 240 mẫu gần nhất. Mỗi loại cảnh báo chỉ ghi một lần trên một lệnh.

## Kiểm thử

Dùng Java 21, Maven, Docker Desktop và image thử theo [điều kiện sandbox](sandbox-runtime.md). Đóng gói các JAR trước khi chạy bài Docker riêng.

```powershell
mvn -B -ntp verify
if ($LASTEXITCODE -ne 0) { throw "verify failed" }
foreach ($mode in 'metrics','upgrade') {
    mvn -B -ntp -pl infrastructure-service -am test "-Dtest=SandboxDockerIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Drollout.mode=$mode"
    if ($LASTEXITCODE -ne 0) { throw "SandboxDockerIT failed for $mode" }
}
```

[RuntimeMonitoringFixture](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/RuntimeMonitoringFixture.java) đọc Kafka thật sau khi gửi HTTP 200 và 503 qua HAProxy. Fixture dùng hai ứng dụng mẫu, Docker, PostgreSQL và Vault thật. Registry được mô phỏng. Để kiểm tra hai cảnh báo và chống trùng, fixture phát hai lần một quyết định lỗi thử nghiệm tới JAR monitoring-service. [ReleaseGroupIntegrationTest](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/ReleaseGroupIntegrationTest.java) kiểm tra API với PostgreSQL thật và sự kiện đầu vào mô phỏng.

### Kết quả ngày 24/12/2026

| Bộ kiểm tra | Kết quả |
|---|---|
| `mvn verify` toàn dự án | 14 module, 256 test đạt, 0 lỗi, 0 bỏ qua. Có kiểm tra quyền qua gateway, thu hồi quyền project, chống trùng, loại mẫu sai digest và gửi lại sau restart. |
| `SandboxDockerIT` với `metrics` | Đạt. Kafka nhận số đo CPU, RAM, bộ đếm restart bằng 0, probe của worker, số request và 5xx của API. Log phân loại nhận diện 503. Chuỗi đánh dấu nhạy cảm trong query không xuất hiện trên hai topic. Nhận đúng hai loại cảnh báo từ quyết định lỗi thử nghiệm. |
| `SandboxDockerIT` với `upgrade` | Đạt. Giữ nguyên cổng qua ba bản, chuyển về bản cũ khi ingress lỗi, restart tiến trình điều phối và thực hiện lại giao dịch chuyển mạng bị ngắt. |

Hai bài Docker chạy riêng ngoài 256 test. Lần chạy `metrics` cuối đã kiểm tra thay đổi tách giao dịch đăng ký lấy mẫu khỏi quá trình đọc Docker. Bài `upgrade` chạy trước lần tách này. Chưa đo tải dài hạn trên cả 10 service của Source2Deploy.
