# Bước 9.2 — Nâng cấp và phục hồi bản ổn định

[Kế hoạch](implementation-plan.md#step-9) · [Rollout lần đầu](rollout.md) · [Cấp phát Docker](sandbox-runtime.md) · [Bảo vệ image](image-policy.md) · [Giám sát runtime](runtime-monitoring.md)

Khi môi trường có bản ổn định, một release group mới có thể dùng lại địa chỉ truy cập của nhóm trước. Hai bản chạy trên cùng Docker Engine, mỗi bản có mạng nội bộ riêng. Giữ bản cũ đang chạy giúp phục hồi đúng các container đã qua kiểm tra mà không cần pull hoặc dựng lại image.

## Trình tự triển khai

```mermaid
sequenceDiagram
    participant D as deploy-service
    participant I as infrastructure-service
    participant P as HAProxy
    participant A as Bản ổn định
    participant B as Bản mới
    P->>A: Tiếp tục phục vụ trên cổng cũ
    I->>B: Chuẩn bị container trên mạng thứ hai
    I->>D: PREPARED kèm ID và digest bản ổn định
    D->>I: STARTING theo thứ tự đã duyệt
    I->>B: Kiểm tra trạng thái từng service
    I->>D: OBSERVED
    D->>I: SWITCHING
    I->>P: Gắn mạng mới rồi ngắt mạng cũ
    P->>B: GET readiness qua Host công khai
    alt Cổng truy cập và toàn bộ service đạt
        I->>D: SWITCHED
        D->>I: HEALTHY
        I->>A: RETIRING rồi RETIRED
    else Lỗi hoặc quá hạn
        D->>I: ROLLING_BACK
        I->>A: Đối chiếu digest và readiness
        I->>P: Gắn lại mạng cũ
        P->>A: Kiểm tra đường truy cập
        alt Đã xác minh bản cũ và dọn được bản mới
            I->>B: Thu hồi theo thứ tự ngược
            I->>D: RESTORED
            D->>D: ROLLED_BACK
        else Không xác nhận được phục hồi
            I->>D: ERROR hoặc quá hạn chờ
            D->>D: ROLLBACK_FAILED
        end
    end
```

### Điều kiện trước khi chạy

- Dùng các cờ và quyền theo project của [bước 9.1](rollout.md). Duyệt một nhóm mới với `rollout=true` và `ALL_OR_NOTHING`. Mỗi nhóm mô tả đầy đủ bản muốn phát hành. Service vắng mặt trong nhóm mới sẽ mất khi bản cũ bị thu hồi.
- Dành đủ CPU và RAM cho cả hai bản và tài nguyên phụ trợ. Worker giữ nguyên Engine đã cấp phát. Node đang ngừng nhận việc hoặc không còn thuộc project sẽ không được cấp thêm bản mới.
- Các đường công khai phải giữ nguyên tên service, cổng và đường dẫn readiness. Mỗi service `PUBLIC` phải có probe. Worker từ chối cấu hình khác bằng `INCOMPATIBLE_INGRESS` trước khi áp dụng migration. Nhóm chỉ gồm service nội bộ bỏ qua kiểm tra HTTP qua proxy.
- Trong giai đoạn chạy đồng thời, cả hai bản có thể truy cập cùng database và xử lý tác vụ nền. Chỉ sử dụng migration tương thích ngược và workload chịu được hai phiên bản chạy song song. Hệ thống không tự đảo migration.

### Quyết định và trạng thái

[Deploy-service](../../deploy-service/src/main/java/com/source2deploy/deployservice/rollout/RolloutWorker.java) đối chiếu thông tin bản trước trong kết quả cấp phát với kế hoạch ổn định đã lưu. Mỗi quyết định chứa `previous.commandId`, `previous.releaseGroupId` và `previous.images` khi nâng cấp. Có thể đọc các trường này tại `data.rollout.previous` qua `GET /api/v1/release-groups/{id}`. Kết quả build giữ nguyên.

| Tình huống | Cách xử lý |
|---|---|
| Nhiều lệnh cùng môi trường | [Các khóa duy nhất](../../infrastructure-service/src/main/resources/db/migration/V7__sandbox_slots.sql) giữ tối đa một bản ổn định và một bản đang thử. Lệnh khác nhận `ENVIRONMENT_BUSY` khi vị trí còn lại chưa được dọn xong. |
| Bản mới sẵn sàng | [SandboxSwitch](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxSwitch.java) kiểm tra nhãn, image proxy, địa chỉ loopback và các mạng. Proxy giữ nguyên ID và cổng. Worker kiểm tra HTTP 2xx qua từng Host công khai và kiểm tra lại toàn bộ container trước khi báo `SWITCHED`. |
| Chuyển thành công | [Bản ghi ổn định](../../deploy-service/src/main/resources/db/migration/V3__stable_rollout.sql) thay đổi cùng giao dịch ghi `HEALTHY`. Hạ tầng chỉ thu hồi bản trước sau khi nhận quyết định này. Giữ lịch sử và bảo vệ digest cũ thêm 7 ngày sau khi thu hồi. |
| Kiểm tra thất bại hoặc quá hạn | Thời hạn chuyển là 90 giây, gồm thời gian chờ worker. Kết quả trễ không được thăng cấp. Worker chỉ báo `RESTORED` khi xác minh được bản cũ và đã thu hồi bản mới. Chờ phục hồi tối đa 180 giây. |
| Worker dừng giữa hai thao tác mạng | [SandboxRollout](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxRollout.java) đọc lại revision còn chờ và trạng thái mạng thực tế. Nếu đã gắn đúng mạng thì kiểm tra lại đường truy cập. Nếu lệnh chuyển hết hạn thì không đổi mạng theo lệnh cũ. |
| Không thể xác minh bản trước | Giữ chỗ môi trường. Kiểm tra Engine, nhãn sở hữu, digest, health, network và cổng HAProxy. Không tự chuyển node. Khi gặp `ROLLBACK_FAILED`, [xác minh tài nguyên và thử lại rollback](rollout-controls.md). |

Trong thời gian Docker đổi mạng và HAProxy cập nhật DNS, request có thể nhận lỗi. Một bản qua health check nội bộ nhưng từ chối Host công khai có thể trả `503` trước khi quay lại bản cũ. Worker thử kiểm tra ingress trong 20 giây. Bước này chưa đảm bảo chuyển đổi không gián đoạn, chưa hỗ trợ failover sang Engine khác hoặc rollback theo yêu cầu sau khi đã thu hồi bản cũ.

### Nâng từ bước 9.1

Cập nhật các service dùng chung hợp đồng trước khi nhận nhóm mới. Flyway V3 của deploy-service đánh dấu các nhóm `HEALTHY` đã lưu. Flyway V7 của infrastructure-service giữ lệnh cũ ở mạng đầu tiên. Consumer `infrastructure-rollout-slots` đọc lại topic từ đầu theo cấu hình `earliest` để nhận quyết định cuối của các nhóm cũ. Mỗi quyết định được đối chiếu với revision đã lưu. Nếu Kafka đã hết thời gian lưu event `HEALTHY`, cần đối chiếu lại lịch sử và phát lại đúng quyết định đã lưu trước khi nâng cấp. Không suy đoán bản ổn định từ trạng thái `PREPARED`.

Dùng các truy vấn dưới đây trên từng database tương ứng khi cần kiểm tra. Cột `stable` của sandbox được đọc cùng `status='PREPARED'` để phân biệt bản phục vụ với bản đang thu hồi.

```sql
-- deploy_db
select command_id, previous_command_id, phase, stable,
       decision #>> '{payload,errorCode}' as error_code
from rollout_groups
where project_id=:project_id and environment=:environment
order by updated_at;

-- infrastructure_db
select command_id, previous_command_id, engine_id, alternate, status, stable,
       rollout_revision, runtime_result #>> '{payload,outcome}' as outcome
from sandbox_commands
where project_id=:project_id and environment=:environment
order by created_at;
```

## Kiểm thử

Chạy tại gốc repository với điều kiện Docker của [sandbox](sandbox-runtime.md). Bài thử dùng hai service mẫu, Kafka, Vault, PostgreSQL, Docker và HAProxy thật. Fixture cấp bằng chứng image và mô phỏng registry. Điểm bắt đầu là lệnh chuẩn bị hạ tầng sau build.

```powershell
mvn -B -ntp verify
if ($LASTEXITCODE -ne 0) { throw "verify failed" }
mvn -B -ntp -pl infrastructure-service -am test "-Dtest=SandboxDockerIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Drollout.mode=upgrade"
```

- [RolloutWorkerTest](../../deploy-service/src/test/java/com/source2deploy/deployservice/rollout/RolloutWorkerTest.java) dùng PostgreSQL thật và Kafka mô phỏng, kiểm tra sai bản trước, ACK muộn, hết thời gian chuyển và trường hợp chỉ xóa được bản mới.
- [SandboxWorkerTest](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxWorkerTest.java) mô phỏng node đích vắng mặt, node khác không được nhận thay, lệnh quá hạn khi node quay lại, thiếu container ổn định và xung đột cấp phát.
- [SandboxDockerIT](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxDockerIT.java) kiểm tra ba nhóm liên tiếp. Bản đầu trả 200, bản lỗi trả 503 qua Host công khai, sau phục hồi bản đầu trả lại 200. Bản cuối trả 201 trên cùng proxy và cổng. Worker nội bộ trả 403 từ ngoài. Dữ liệu PostgreSQL vẫn đọc được.

### Bằng chứng ngày 24/12/2026

- `mvn verify` thành công trên 14 module với 251 test, 0 lỗi và 0 bỏ qua. Đã chạy lại riêng 18 test của [API nhóm](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/ReleaseGroupIntegrationTest.java) sau khi thêm kiểm tra `rollout.previous`. Các test chạy lại không cộng vào tổng trên.
- Lần thử Docker đầu tiên xác nhận bản lỗi qua được Docker health nhưng không qua được ingress. Nhóm ghi `INGRESS_ERROR`, nhận `RESTORED` và chuyển sang `ROLLED_BACK`. ID container API cũ và ID HAProxy giữ nguyên. Sau lần nâng cấp thành công, bản đầu được thu hồi và cả hai digest cũ được giữ thêm 7 ngày.
- Lần thử bổ sung khởi động lại tiến trình deploy-service sau khi nhận 503 từ bản lỗi. HAProxy đổi lại địa chỉ IP backend của bản đầu. Kiểm tra lỗi giao dịch dùng trigger trong PostgreSQL thử nghiệm, giới hạn ở lần ghi `SWITCHED` đầu tiên. Mục đích là tái tạo tình huống Docker đã đổi mạng nhưng giao dịch chưa lưu được kết quả.
- Cả hai lượt `SandboxDockerIT` đều thành công. Lượt bổ sung ghi đúng hai lần thử lưu `SWITCHED` cho bản cuối, gồm lần lỗi chủ động và lần thử lại thành công. Log `simulated interrupted switch` xuất hiện đúng ở bước gây lỗi. Bài này restart JAR điều phối thật và ngắt giao dịch của worker hạ tầng. Mất Docker Engine vật lý chỉ được mô phỏng trong test worker.
