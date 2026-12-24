# Bước 9.1 — Rollout lần đầu trên Docker

[Kế hoạch](implementation-plan.md#step-9) · [Build nhóm](group-results.md) · [Cấp phát sandbox](sandbox-runtime.md)

Một nhóm đã build thành công có thể tiếp tục sang rollout nếu được duyệt và môi trường thử chưa có bản ổn định. Nếu phiên bản đầu lỗi, hệ thống thu hồi workload của lần thử đó. Khi môi trường đã có bản ổn định, xem [nâng cấp và phục hồi ở bước 9.2](rollout-upgrades.md).

## Luồng điều phối

```mermaid
sequenceDiagram
    participant G as deployment-service
    participant I as infrastructure-service
    participant D as deploy-service
    participant E as Docker Engine
    G->>I: group.infrastructure.events (digest, workload, requires)
    I->>E: Tạo các container ở trạng thái created
    I->>D: group.infrastructure.results (PREPARED, targets)
    D->>D: Kiểm tra project, môi trường và lưu quyết định
    loop Mỗi lần khởi chạy hoặc kiểm tra
        D->>I: group.rollout.events (revision, STARTING, startKey)
        D->>G: Cùng event cập nhật tiến độ
        I->>E: Kiểm tra nhãn, digest và giới hạn, start theo ID
        E-->>I: Trạng thái từng container và Docker health
        I->>D: group.runtime.results (revision, OBSERVED hoặc ERROR)
    end
    alt Đủ điều kiện
        D->>G: HEALTHY
    else Lỗi hoặc hết hạn
        D->>I: ROLLING_BACK, thứ tự đã yêu cầu chạy
        I->>E: Xóa theo thứ tự ngược, kiểm tra lại
        I->>D: REMOVED hoặc ERROR
        D->>G: ROLLED_BACK hoặc ROLLBACK_FAILED
    end
```

[Rollout](../../deploy-service/src/main/java/com/source2deploy/deployservice/rollout/Rollout.java) chỉ chọn một service mỗi lượt, theo thứ tự tên khi có nhiều lựa chọn. Sau mỗi lượt, bộ điều phối xem lại cả nhóm. `startKey=null` trong `STARTING` yêu cầu quan sát sau một giây. `buildDependsOn` chỉ chi phối build. Các liên kết runtime mang tính gợi ý không chặn khởi chạy.

| Điều kiện đã duyệt | Khi nào mở service phụ thuộc |
|---|---|
| `service_started` | Tiến trình đã chạy, kể cả khi Docker đang kiểm tra sức khỏe |
| `readyAfter` | Đích có probe và đã báo `healthy`. Thiếu probe sẽ dừng nhóm với `INVALID_REQUIREMENTS` |
| `service_completed_successfully` | Tác vụ một lần đã thoát với mã 0. Service chạy liên tục mà thoát với mã 0 vẫn được coi là lỗi |

Thời hạn tính từ lúc ghi quyết định khởi chạy, gồm cả thời gian chuyển lệnh, chờ Kafka và phục hồi worker. Dùng `readiness.timeoutSeconds` nếu có, mặc định 60 giây nếu không khai báo. Docker kiểm tra mỗi 5 giây bằng `wget` trong image. Chọn deadline đủ dài cho thời gian khởi động và ít nhất một lần kiểm tra. Một service không có probe có thể đạt `RUNNING` với `NO_PROBE`. Pha nhóm `HEALTHY` chỉ xác nhận các điều kiện đã khai báo tại thời điểm kết thúc rollout.

## Bật thử và theo dõi

1. Chạy Flyway cho cả ba service. Tạo topic `group.rollout.events` và `group.runtime.results` nếu broker tắt tự tạo. Chỉ cấp quyền ghi quyết định cho deploy-service và ghi kết quả cho infrastructure-service.
2. Chuẩn bị [sandbox, Vault, PostgreSQL và image đã kiểm tra](sandbox-runtime.md). Bật `RELEASE_SANDBOX_ENABLED=true` cho infrastructure-service. Trên deploy-service, đặt `--release.rollout.worker-enabled=true` khi khởi động. Mặc định worker tắt.
3. Trước khi gửi nhóm thử, cấp quyền trên database của deploy-service bằng câu lệnh dưới đây. Thay hai tham số bằng project và môi trường đã đăng ký.
4. Bật `RELEASE_ROLLOUT_ENABLED=true` ở deployment-service, duyệt `rollout=true` và `ALL_OR_NOTHING`. Kiểm tra `GET /api/v1/release-groups/{id}` với quyền đọc nhóm.

```sql
insert into rollout_projects(project_id, environment, enabled)
values (:project_id, :environment, true)
on conflict (project_id, environment) do update set enabled=true;
```

Để tạm ngừng nhận nhóm mới, đặt `enabled=false` trên dòng tương ứng và giữ worker chạy. Các nhóm đã lưu tiếp tục được xử lý. Kết quả chuẩn bị bị bỏ qua khi project chưa bật sẽ không tự phát lại khi bật cờ. Các lệnh cũ thiếu `requires` hoặc kết quả cũ thiếu `targets` không tự khởi động container.

| Trường trong `data` | Ý nghĩa |
|---|---|
| `status`, `children[].status` | Kết quả build độc lập với rollout |
| `rollout.phase`, `rollout.revision`, `rollout.errorCode` | Quyết định mới nhất và nguyên nhân lỗi ban đầu. Chưa nhận quyết định thì chưa có trường `rollout` |
| `rollout.startOrder` | Thứ tự yêu cầu chạy, kể cả lệnh có thể chưa tới Engine |
| `rollout.services.<key>` | Image theo digest, trạng thái triển khai, health và deadline khi đang chờ |

## Phục hồi và giới hạn

- [RolloutWorker](../../deploy-service/src/main/java/com/source2deploy/deployservice/rollout/RolloutWorker.java) lưu kế hoạch và quyết định trong PostgreSQL. Lần gửi Kafka chưa được xác nhận dùng lại cùng event. Chỉ kết quả đúng nhóm, lệnh và revision đang chờ mới chuyển bước. [API nhóm](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/ReleaseStore.java) đối chiếu cả phiên bản manifest, project, môi trường và tập digest trước khi cập nhật.
- [SandboxRollout](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxRollout.java) khóa dòng lệnh trên đúng Engine. Chỉ start container ở trạng thái `created`. Worker chết sau khi start sẽ đọc lại trạng thái, tránh chạy lại tác vụ đã thoát. Khi đã có quyết định rollout, gửi lại lệnh cấp phát không tạo lại container.
- Khi lỗi, dừng cấp lệnh mới, xóa workload theo thứ tự ngược rồi xóa phần còn chờ và tài nguyên secret riêng. Giữ mạng, proxy, dữ liệu PostgreSQL và migration. Sau khi thu hồi thành công, bảo vệ digest thêm 7 ngày. Lỗi thu hồi hoặc thiếu xác nhận sau 180 giây dẫn tới `ROLLBACK_FAILED`. Khi đó kiểm tra trực tiếp Engine, dòng `sandbox_commands`, nhãn sở hữu và volume trước khi xử lý. Không gỡ khóa môi trường chỉ dựa trên tên container.
- [Giám sát runtime](runtime-monitoring.md) tiếp tục sau khi rollout thành công. Xem [cách hủy giữa rollout hoặc thử lại sau khi thu hồi lỗi](rollout-controls.md). Lịch sử trong bước này lưu quyết định cuối của từng nhóm. Việc thu hồi thủ công sandbox đã ổn định không xóa bản ghi thành công trong deploy-service.

## Kiểm thử

Từ gốc repository, dùng Java 21, Maven và Docker Desktop theo [điều kiện thử sandbox](sandbox-runtime.md). Test chạy JAR deploy-service với schema riêng trong PostgreSQL thử nghiệm. Fixture dùng Kafka, Docker, Vault, HAProxy và PostgreSQL thật. Registry và bằng chứng image do fixture cung cấp. Bài thử bắt đầu từ lệnh chuẩn bị hạ tầng của hai service mẫu.

```powershell
mvn -B -ntp verify
if ($LASTEXITCODE -ne 0) { throw "verify failed" }
foreach ($mode in 'healthy','unhealthy','timeout','rollback-failed','manual') {
    mvn -B -ntp -pl infrastructure-service -am test "-Dtest=SandboxDockerIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Drollout.mode=$mode"
    if ($LASTEXITCODE -ne 0) { throw "SandboxDockerIT failed for $mode" }
}
```

[RolloutTest](../../deploy-service/src/test/java/com/source2deploy/deployservice/rollout/RolloutTest.java) kiểm tra các điều kiện với thời gian giả lập. [RolloutWorkerTest](../../deploy-service/src/test/java/com/source2deploy/deployservice/rollout/RolloutWorkerTest.java) dùng PostgreSQL thật và Kafka mô phỏng để thử trùng lệnh, mất ACK và hết hạn. [SandboxDockerIT](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxDockerIT.java) chạy riêng từng kịch bản.

### Kết quả ngày 24/12/2026

`mvn verify` chạy đủ 14 module với 247 test, không lỗi, không bỏ qua. Sau khi điều chỉnh việc tiếp tục dọn các service khác nếu gặp một container không thể xóa, đã chạy lại `mvn -B -ntp -pl infrastructure-service -am verify` với 75 test. Các bài chạy Docker dưới đây tách khỏi số test mặc định.

| Kịch bản | Kết quả quan sát trên sandbox |
|---|---|
| `healthy` | Worker chạy trước, API vẫn ở `created`. Tắt nhận nhóm mới và restart JAR deploy-service. Cả hai đạt `HEALTHY`, HAProxy trả 200 cho API và 403 cho worker nội bộ. |
| `unhealthy` | Worker chạy nhưng probe `/missing` lỗi. API chưa được lệnh chạy. Kết thúc `ROLLED_BACK` với nguyên nhân `UNHEALTHY`, không còn hai container hay volume secret. Dòng dữ liệu mẫu vẫn đọc được. |
| `timeout` | Deadline 2 giây ngắn hơn chu kỳ probe. Kết thúc `ROLLED_BACK` với `TIMEOUT`. Dữ liệu PostgreSQL còn nguyên. |
| `rollback-failed` | Thay API đang chờ bằng container không có nhãn sở hữu. Worker phát hiện sai lệch, thu hồi service đã chạy, giữ nguyên ID container lạ và giữ chỗ môi trường. Nhóm báo `ROLLBACK_FAILED` với nguyên nhân `RUNTIME_ERROR`. |
| `manual` | Luồng cũ vẫn chuẩn bị container dừng, tạo lại container bị thiếu khi nhận lại lệnh, phát hiện CPU sai cấu hình và chạy được qua ingress khi khởi động thủ công. |

Lần thử restart đầu tiên dùng deadline 45 giây. Kafka chưa giao lại partition kịp nên nhóm bị thu hồi với `TIMEOUT`. Ca `healthy` sau đó dành 90 giây cho worker và đặt thời gian hết phiên Kafka của tiến trình thử ở 12 giây. Cấu hình mặc định của ứng dụng giữ nguyên. Đây là bằng chứng với hai ứng dụng mẫu trên một Engine. Kết quả build 10 service của Source2Deploy được ghi [riêng](self-build-results.md).
