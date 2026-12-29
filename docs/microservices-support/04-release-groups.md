# Bước 4 — Tạo nhóm và duyệt manifest

[Kế hoạch](implementation-plan.md#step-4)

Một lần gọi `POST /api/v1/release-groups` tạo nhóm và một deployment điều phối. Source lấy đúng một snapshot cho nhóm. Analyzer đề xuất các service có thể build từ snapshot đó. Sau khi duyệt, mỗi service đã chọn có một deployment con ở trạng thái `PENDING`.

**Sau khi duyệt** · Nhóm chuyển sang `APPROVED`, outbox ghi sự kiện duyệt. [Scheduler bước 5](05-group-builds.md) phát job khi đã bật build local cho đúng project và commit. [Bước 6](06-group-results.md) tổng hợp trạng thái và kiểm tra điều kiện phát lệnh hạ tầng chung. API triển khai đơn vẫn chạy độc lập.

## Luồng thực thi

```mermaid
sequenceDiagram
    participant U as Người dùng
    participant G as Gateway
    participant D as deployment-service
    participant P as PostgreSQL
    participant S as source-service
    participant A as analyzer-service
    U->>G: POST /release-groups
    G->>D: Subject đã xác thực và Idempotency-Key
    D->>P: Kiểm tra quyền, tạo nhóm, coordinator và outbox
    D-->>U: 202 FETCHING_SOURCE
    D->>S: SourceFetchRequestedEvent qua Kafka
    S-->>D: SourceFetchedEvent kèm checksum, size và expiresAt
    D->>P: Lưu snapshot và chuyển ANALYZING
    D->>A: ManifestAnalysisRequestedEvent qua Kafka
    A-->>D: ManifestProposedEvent
    D->>P: Lưu bản nháp và chuyển AWAITING_APPROVAL
    U->>G: GET /release-groups/{id}
    G->>D: Lấy đề xuất
    D-->>U: Manifest, bằng chứng, cảnh báo và hạn snapshot
    U->>G: POST /release-groups/{id}/approve
    G->>D: Phiên bản, lựa chọn và chính sách
    D->>P: Khóa nhóm, kiểm tra lại, lưu bản duyệt, deployment con và outbox
    D-->>U: 202 APPROVED
```

## Cấp quyền

Gateway xác thực token, kiểm tra quyền theo [ApiPermissions](../../shared/resource-security/src/main/java/com/source2deploy/security/ApiPermissions.java) và thay header danh tính bằng subject của token. Backend kiểm tra khóa gateway. Các API nhóm chỉ dùng `X-S2D-User-Subject` do gateway chuyển tiếp.

[Migration V6](../../deployment-service/src/main/resources/db/migration/V6__release_groups.sql) tạo bảng `release_project_grants` trong DB của `deployment-service` và [Migration V13](../../deployment-service/src/main/resources/db/migration/V13__polyrepo_release_groups.sql) mở rộng khóa chính theo `repository_url` để hỗ trợ nhiều repository trên cùng project. Từ [bước 10.3](10.3-polyrepo.md), `project-service` cũng đã cung cấp API quản lý danh mục repository và phân quyền theo từng repo (`/api/v1/projects/{projectId}/repositories` và `/grants`); việc đồng bộ tự động giữa hai DB được theo dõi trong [nợ kỹ thuật đồng bộ phân quyền](../tech-debt/architecture-and-sync.md). Ví dụ SQL dưới dùng cho dữ liệu thử trên `deployment-service`:

```sql
INSERT INTO release_project_grants (project_id, environment, principal, repository_url)
VALUES ('11111111-1111-4111-8111-111111111111', 'dev', 'example-user',
        'https://github.com/example/fixture.git');
```

Mọi lần đọc và ghi đều kiểm tra grant hiện hành. Chỉ người tạo nhóm mới có quyền thao tác trên nhóm của mình. Xóa grant chặn các yêu cầu tiếp theo. Các deployment thuộc nhóm được loại khỏi repository của workflow đơn, kể cả API cũ và bộ xử lý timeout.

## Gọi API qua gateway

Gửi bearer token. Với mỗi thao tác ghi, tạo một `Idempotency-Key` riêng, tối đa 128 ký tự. Dùng lại khóa cùng nội dung và cùng subject khi gửi lại. API trả biên nhận ban đầu trong `data`. Dùng GET để xem tiến độ mới nhất. Dùng lại khóa cho yêu cầu khác trả 409.

| Phương thức và đường dẫn | Quyền | Kết quả |
| --- | --- | --- |
| `POST /api/v1/release-groups` | `deployment:create` | 202, `data.id` và trạng thái |
| `GET /api/v1/release-groups/{id}` | `deployment:read` | 200, `proposal`, `approval`, `snapshotExpiresAt`, `children`, `errorCode` |
| `POST /api/v1/release-groups/{id}/approve` | `deployment:create` | 202, lưu bản duyệt và các deployment con |
| `POST /api/v1/release-groups/{id}/cancel` | `deployment:cancel` | 202, hủy build hoặc [yêu cầu hủy rollout đang chạy](09.4-rollout-controls.md) |
| `POST /api/v1/release-groups/{id}/rollout/retry-rollback?revision={revision}` | `deployment:cancel` | 202, [thử lại rollback](09.4-rollout-controls.md) sau khi xử lý nguyên nhân lỗi |
| `POST /api/v1/release-groups/{id}/services/{key}/retry` | `deployment:create` | 202, đưa service lỗi về `PENDING` trên cùng deployment và bản duyệt |

Ví dụ tạo nhóm với branch. Có thể thêm `commitHash` đầy đủ để cố định commit.

```json
{
  "projectId": "11111111-1111-4111-8111-111111111111",
  "repositoryUrl": "https://github.com/example/fixture.git",
  "branch": "main",
  "environment": "dev"
}
```

Khi nhóm ở `AWAITING_APPROVAL`, đọc `data.proposal.draft.manifestVersion`, `services` và `data.proposal.findings`. Ví dụ chọn hai service và chỉnh mức hiển thị của một service.

```json
{
  "manifestVersion": 1,
  "selectedServices": ["app-1", "app-2"],
  "overrides": {
    "app-1": { "visibility": "PUBLIC", "readiness": { "path": "/ready", "timeoutSeconds": 30 } }
  },
  "failurePolicy": "ALL_OR_NOTHING",
  "maxParallelBuilds": 2
}
```

- [ReleasePolicy](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/domain/model/ReleasePolicy.java) cho phép chỉnh `visibility`, `readiness`, `readyAfter` và `imageInputs` của service được chọn. Đường dẫn, lệnh build và source được cố định theo kết quả phân tích. Muốn đổi chúng cần tạo nhóm mới. Chưa có API cấp secret.
- Có thể tạo nhóm **polyrepo** bằng cách truyền mảng `sources` (từ 2 repository trở lên) thay cho `repositoryUrl`/`branch` ở cấp ngoài — xem [bước 10.3](10.3-polyrepo.md). Khi duyệt có thể chọn `failurePolicy: "PARTIAL"` để chỉ phát hành tập service độc lập đủ điều kiện — xem [bước 10.5](10.5-partial-releases.md).
- Có thể thêm `reuseFromGroupId` vào lệnh duyệt để [build theo thay đổi](10-incremental-builds.md). Khi đủ bằng chứng cho tất cả service và không có thay đổi, biên nhận 202 có `data.status=BUILD_SUCCEEDED`. Xem `data.reuse` qua GET để biết những job đã dùng lại.
- Lựa chọn phải có ít nhất một service, không trùng, đủ dependency bắt buộc sau chỉnh sửa và không có chu trình. Đường dẫn phải chuẩn hóa trong snapshot. Yêu cầu không hợp lệ trả 400, thiếu quyền trả 403, sai phiên bản, sai trạng thái hoặc snapshot hết hạn trả 409.
- Hạn retry trùng `expiresAt` của source, mặc định 24 giờ từ khi lưu archive, cấu hình qua `SOURCE_ARTIFACT_TTL_HOURS`. Triển khai phiên bản source có trường này trước khi bật nhóm. Snapshot thiếu hạn dùng hoặc hết hạn khi nhận kết quả sẽ làm nhóm thất bại. Duyệt và retry kiểm tra lại hạn.
- Hủy và retry dùng POST không có body. Retry build áp dụng cho nhóm `BUILD_FAILED`, `PARTIALLY_FAILED` hoặc `FAILED` có bản duyệt và service đã chọn bị lỗi, chưa có digest. Job cũ được giữ trong `release_build_attempts`. Trường hợp đang build, nhóm dừng ở `CANCEL_REQUESTED` để chờ worker phản hồi hoặc hết hạn.

## Giao dịch và khôi phục

[ReleaseAnalysisWorkflow](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/ReleaseAnalysisWorkflow.java) đối chiếu mã lệnh, stage, coordinator, nhóm và thông tin snapshot. Kết quả lặp hoặc đến muộn không tạo thêm bản nháp. Source dùng ID lệnh làm ID snapshot. Analyzer mở archive với checksum và kích thước đã lưu. Thời gian chờ mỗi stage theo `deployment.timeout.stage-minutes`, mặc định 15 phút.

[ReleaseGroupService](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/ReleaseGroupService.java) dùng khóa dòng PostgreSQL. Hai yêu cầu duyệt khác khóa cho cùng bản cho một lần thành công và một lần 409. Trong cùng transaction, [ReleaseStore](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/persistence/ReleaseStore.java) giữ bản nháp, ghi bản duyệt riêng, sao chép commit, đường dẫn object, checksum, kích thước và plan của từng service vào deployment con. Lệnh ghi outbox và biên nhận idempotency cũng commit trong transaction này.

Topic `release.group.events` thông báo `ReleaseApprovedEvent` và `ReleaseServiceRetryRequestedEvent`. Scheduler cần đọc lại trạng thái sau khi khóa nhóm vì có thể có lệnh hủy sau thời điểm phát sự kiện. Khi relay khởi động lại, các bản ghi chưa phát vẫn nằm trong DB.

## Kiểm tra lại

Ngày 23/12/2026, `mvn verify` qua 14 module với 176 test. Hai lượt chạy riêng gồm 8 test `BuildPipelineIT` và 5 test `Source2DeployBaselineIT` đều thành công. Cả ba lượt không có test bị bỏ qua.

Chạy tại gốc repository với Docker đang hoạt động. Lệnh cuối dùng JAR do lệnh đầu đóng gói.

```powershell
mvn -B -ntp verify
mvn -B -ntp -pl analyzer-service -am test "-Dtest=Source2DeployBaselineIT" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true"
```

- [ReleaseMigrationTest](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/ReleaseMigrationTest.java) nâng DB V5 có deployment cũ. [ReleaseGroupIntegrationTest](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/ReleaseGroupIntegrationTest.java) khởi tạo DB trống và kiểm tra tranh chấp duyệt, phát lại outbox với relay mới, quyền, phiên bản, thiếu dependency, snapshot hết hạn, timeout, hủy và retry.
- [GatewayServiceApplicationTests](../../gateway-service/src/test/java/com/source2deploy/gateway/GatewayServiceApplicationTests.java) dùng gateway thật với upstream thử. [BuildPipelineIT](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPipelineIT.java) gửi HTTP trực tiếp tới deployment với header gateway thử, dùng PostgreSQL, Kafka và MinIO thật trong Testcontainers. Phần checkout Git dùng [fixture](../../source-service/src/test/java/com/source2deploy/fixtures/PipelineSource.java). Kết quả nhóm gồm 10 plan, 1 snapshot, 0 job trước duyệt và 2 deployment con sau duyệt ở bước 4. Từ [bước 5](05-group-builds.md), bài tích hợp chọn 3 service để kiểm tra hai slot.
- Trạng thái job đang chạy và job lỗi trong test hủy, retry được dựng trong DB. Chưa triển khai workload thật.
