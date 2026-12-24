# Hủy rollout và thử lại rollback

[Bước 9.4](implementation-plan.md#step-9) · [API release group](release-groups.md) · [Rollout lần đầu](rollout.md) · [Nâng cấp](rollout-upgrades.md) · [Giám sát](runtime-monitoring.md)

**Chỉ coi phục hồi thành công khi `data.rollout.phase` là `ROLLED_BACK`.** HTTP 202 xác nhận API đã ghi lệnh. Kết quả `APPLIED` xác nhận worker đã bắt đầu xử lý. Cả hai đều có thể xuất hiện trước khi Docker hoàn tất thu hồi. Kết quả build của nhóm vẫn là `BUILD_SUCCEEDED`.

## Chọn thao tác

Đọc `GET /api/v1/release-groups/{id}` bằng token có quyền `deployment:read`. Hai lệnh POST bên dưới cần `deployment:cancel`, chủ nhóm còn quyền truy cập project, môi trường và repository, kèm `Idempotency-Key`. Cả hai đều để trống body.

| Trạng thái khi đọc nhóm | Thao tác |
|---|---|
| Chưa build xong | Dùng [hủy build](group-results.md). |
| Build thành công nhưng chưa có `data.rollout` | Chưa hủy được giai đoạn chuẩn bị hạ tầng. Kiểm tra cờ rollout, kết quả chuẩn bị và trạng thái worker. |
| `STARTING` hoặc `SWITCHING` | Gọi `POST /api/v1/release-groups/{id}/cancel`. Nếu được chấp nhận, dừng cấp lệnh khởi chạy, chuyển sang `ROLLING_BACK` với `errorCode=CANCELLED`. |
| `ROLLING_BACK` | Theo dõi thu hồi. Nếu quá hạn hoặc worker không xác nhận đúng kết quả, nhóm chuyển sang `ROLLBACK_FAILED`. |
| `ROLLBACK_FAILED` | Giữ chỗ môi trường. Sau khi xử lý nguyên nhân, gọi `POST /api/v1/release-groups/{id}/rollout/retry-rollback?revision={revision}` với revision của lần lỗi vừa kiểm tra. |
| `ROLLED_BACK` hoặc `HEALTHY` | Đã kết thúc. Muốn thay đổi phiên bản đang phục vụ, tạo đợt phát hành mới. |

### Gửi lệnh hủy qua gateway

Ví dụ PowerShell dùng biến môi trường `GATEWAY_URL`, `RELEASE_GROUP_ID` và `TOKEN`. Dùng lại đúng khóa khi gửi lại cùng lệnh do mất kết nối.

```powershell
$uri = "$env:GATEWAY_URL/api/v1/release-groups/$env:RELEASE_GROUP_ID"
$headers = @{ Authorization = "Bearer $env:TOKEN" }
$group = (Invoke-RestMethod -Uri $uri -Headers $headers).data
if ($group.rollout.phase -notin 'STARTING','SWITCHING') { throw 'Rollout is not active' }
$headers['Idempotency-Key'] = [guid]::NewGuid().ToString()
$receipt = (Invoke-RestMethod -Method Post -Uri "$uri/cancel" -Headers $headers).data
$receipt.controlRequestId
```

### Khi phục hồi thất bại

1. Ghi lại ID nhóm, `data.rollout.commandId`, `revision`, `errorCode` và bản ổn định trước đó. Đối chiếu với lịch sử digest, cảnh báo ở `GET /api/v1/release-groups/{id}/runtime` và bản ghi `sandbox_commands` trên đúng Engine. Cảnh báo cũ vẫn có giá trị tra cứu sau khi phục hồi.
2. Kiểm tra kết nối tới node, nhãn sở hữu, ID và digest từng container, mạng, volume secret và HAProxy. Với bản nâng cấp, kiểm tra readiness và đường vào bản trước. Khắc phục lỗi kết nối hoặc phối hợp với chủ tài nguyên gây xung đột. Không xóa container lạ theo tên, ép mở khóa môi trường hay sửa trạng thái DB để bỏ qua bước xác minh.
3. Chỉ gửi lệnh sau khi xác minh nguyên nhân. Dùng revision đã kiểm tra. Nếu trạng thái thay đổi, đọc lại và đánh giá lại trước khi quyết định. Không tự động lặp theo revision mới.

```powershell
$failed = (Invoke-RestMethod -Uri $uri -Headers $headers).data.rollout
if ($failed.phase -ne 'ROLLBACK_FAILED') { throw 'No failed rollback' }
$failed | Select-Object commandId, revision, errorCode, previous
# Dừng ở đây để kiểm tra và xử lý lỗi của đúng revision vừa đọc.
```

```powershell
$headers['Idempotency-Key'] = [guid]::NewGuid().ToString()
$retry = "$uri/rollout/retry-rollback?revision=$($failed.revision)"
$receipt = (Invoke-RestMethod -Method Post -Uri $retry -Headers $headers).data
```

### Xác nhận kết quả cho cả hai lệnh

```powershell
$group = (Invoke-RestMethod -Uri $uri -Headers $headers).data
$group.rolloutControls | Where-Object requestId -eq $receipt.controlRequestId
$group.rollout | Select-Object phase, revision, errorCode
```

`rolloutControls` hiển thị tối đa 30 yêu cầu gần nhất, mới nhất trước. Trường này được bỏ qua khi chưa có lệnh. Mỗi yêu cầu có `requestId`, `operation`, `expectedRevision`, `requestedAt`, `outcome` và `decisionRevision` khi đã có kết quả. Quyết định rollout và biên nhận lệnh đến qua hai topic độc lập, có thể xuất hiện lệch nhau.

- `QUEUED` đang chờ phản hồi. Nếu chờ lâu, kiểm tra outbox, Kafka và tiến trình worker. Nếu outbox đã chuyển sang `DEAD_LETTER`, cần xử lý lỗi giao nhận và phát lại đúng sự kiện với ID ban đầu. Đổi khóa HTTP cho cùng thao tác và revision vẫn trả lại yêu cầu đã lưu.
- `APPLIED` đã chuyển sang thu hồi. Lần đầu cần xác nhận `REMOVED`. Khi nâng cấp, worker phải xác minh bản trước, chuyển lại traffic, dọn bản mới và trả `RESTORED`. Kiểm tra lại ingress và dữ liệu sau khi thấy `ROLLED_BACK`. Migration và PostgreSQL được giữ nguyên.
- `TOO_LATE` xuất hiện nếu worker đã chốt trạng thái khác, ví dụ `HEALTHY` trước khi xử lý lệnh hủy. `STALE` cho biết revision không còn phù hợp. Cả hai đều giữ nguyên quyết định hiện tại.
- API trả 400 khi revision thiếu, sai kiểu hoặc nhỏ hơn 1. HTTP 409 kèm `ROLLOUT_NOT_ACTIVE` khi không có rollout phù hợp, `STALE_ROLLBACK` khi lần lỗi đã thay đổi hoặc `IDEMPOTENCY_CONFLICT` khi dùng lại khóa cho nội dung khác.

## Nâng cấp và phát lại

- Triển khai migration V4 của deploy-service và V11 của deployment-service cùng phiên bản ứng dụng tương ứng. Chuẩn bị topic `group.rollout.controls` và `group.rollout.control.results` nếu cluster không tự tạo. Nâng cấp các consumer đọc quyết định rollout để hiểu nguyên nhân `CANCELLED` trước khi mở API điều khiển. Sự kiện cũ thiếu `previous` vẫn đọc được cho lần phát hành đầu.
- `rollout_projects.enabled=false` ngừng nhận nhóm mới theo project và môi trường. Giữ worker hoạt động để hoàn tất, hủy hoặc phục hồi các nhóm đã nhận. Bật lại cờ không tự phát lại sự kiện chuẩn bị đã bỏ qua.
- API lưu yêu cầu và outbox trong một giao dịch. Cùng lệnh, cùng revision và cùng thao tác dùng chung ID yêu cầu. Worker khóa dòng rollout như khi nhận kết quả runtime và ghi phản hồi theo ID yêu cầu. Hủy cho phép revision đã tăng do thăm dò nếu còn đang khởi chạy hoặc chuyển ingress. Thử lại rollback đòi hỏi đúng revision lỗi.
- Nếu Docker đã thu hồi và ghi `RETIRED` nhưng xác nhận đến trễ, hạ tầng chỉ phát lại kết quả khi quyết định thu hồi khớp với quyết định đã xác minh, ngoại trừ revision. Không tác động lại lên tài nguyên có thể đã được nhóm mới sử dụng.

## Kiểm thử

Từ thư mục gốc với Java 21, Maven và [sandbox Docker](sandbox-runtime.md), chạy verify để đóng gói JAR trước khi chạy từng ca riêng.

```powershell
mvn -B -ntp verify
if ($LASTEXITCODE -ne 0) { throw "verify failed" }
foreach ($mode in 'cancel','cancel-switch','rollback-failed') {
    mvn -B -ntp -pl infrastructure-service -am test "-Dtest=SandboxDockerIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Drollout.mode=$mode"
    if ($LASTEXITCODE -ne 0) { throw "SandboxDockerIT failed for $mode" }
}
```

[ReleaseGroupIntegrationTest](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/ReleaseGroupIntegrationTest.java) dùng MockMvc, PostgreSQL thật và Kafka mô phỏng. [RolloutWorkerTest](../../deploy-service/src/test/java/com/source2deploy/deployservice/rollout/RolloutWorkerTest.java) kiểm tra thứ tự sự kiện và lịch sử qua nhiều phiên bản. [SandboxWorkerTest](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxWorkerTest.java) mô phỏng Docker để kiểm tra xác nhận đến trễ. [SandboxDockerIT](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxDockerIT.java) đưa lệnh trực tiếp vào Kafka với hai service mẫu, Docker, Vault, PostgreSQL, HAProxy và JAR deploy-service thật. Registry và bằng chứng image do fixture cung cấp. Chưa chạy xuyên suốt từ HTTP gateway tới Docker trong cùng một bài thử.

### Bằng chứng trên sandbox ngày 24/12/2026

`mvn -B -ntp verify` thành công trên 14 module với 260 test, 0 lỗi và 0 bỏ qua. Ba lần chạy `SandboxDockerIT` dưới đây đều thành công và được tính riêng.

| Ca Docker | Kết quả |
|---|---|
| `cancel` | Worker đang chờ readiness, API chưa chạy. Tắt nhận nhóm mới và gửi lặp yêu cầu hủy. Chỉ worker xuất hiện trong thứ tự khởi chạy. Nhóm về `ROLLED_BACK` với nguyên nhân `CANCELLED`. |
| `cancel-switch` | Khi HAProxy trả 503 cho bản mới, gửi lặp lệnh hủy rồi restart deploy-service. Bản trước phục vụ lại qua cùng proxy. Nâng cấp lần tiếp theo thành công dù thử ngắt giao dịch ghi kết quả chuyển ingress. |
| `rollback-failed` | Container không thuộc nhóm được giữ nguyên và nhóm báo `ROLLBACK_FAILED`. Fixture gỡ đúng ID do nó tạo, tắt nhận nhóm mới và gửi lặp lệnh thử lại. Nhóm về `ROLLED_BACK`, hạ tầng ghi `RETIRED`, volume secret đã dọn, dòng dữ liệu mẫu vẫn còn. |
