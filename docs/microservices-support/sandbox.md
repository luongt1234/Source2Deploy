# Bước 8.1 — Chuẩn bị workload trên Docker local

[Trở về kế hoạch](implementation-plan.md#step-8) · [Điều kiện phát lệnh](group-results.md) · [Cấu trúc dữ liệu](../../infrastructure-service/src/main/resources/db/migration/V2__sandbox.sql)

Worker mặc định tắt. Phạm vi thử nghiệm là **mỗi nhóm gắn với một Docker Engine trong cluster thử và mỗi cặp project, môi trường có tối đa một bản ổn định và một bản đang thử**. Chỉ dùng với image đã duyệt trên máy thử. Chưa có cluster cloud hay IAM. `PREPARED` xác nhận tài nguyên đã được tạo. Ứng dụng vẫn ở trạng thái `created` khi chuẩn bị lần đầu. [Bộ điều phối ở bước 9.1](rollout.md) có thể khởi động các ứng dụng sau khi nhận kết quả.

## Luồng lệnh

```mermaid
sequenceDiagram
    participant D as deployment-service
    participant K as Kafka
    participant I as infrastructure-service
    participant P as PostgreSQL điều phối
    participant R as OCI registry
    participant V as Vault KV v2
    participant A as PostgreSQL ứng dụng
    participant E as Docker Engine
    D->>K: GroupInfrastructureRequestedEvent
    K->>I: group.infrastructure.events
    I->>P: Ghi commandId, releaseGroupId, PENDING
    I->>P: Kiểm tra quyền và giữ chỗ trên node Docker
    I->>I: Xác minh chữ ký, nguồn và SBOM
    I->>R: HEAD digest và tag của job
    I->>P: Giữ digest và kiểm tra plan migration
    opt Có secret
        I->>V: Đọc đúng phiên bản bằng quyền service
    end
    opt Có database riêng
        I->>A: Khóa, áp dụng migration và đối chiếu schema
        A-->>I: Phiên bản và kết quả
    end
    alt Không đạt chính sách
        I->>P: REJECTED và mã lỗi
    else Đã duyệt
        I->>P: Ghi STAGING và kiểm tra lại ở lượt sau
        I->>E: Đối chiếu network, tmpfs, workload, proxy
        opt Có database riêng
            E->>A: Kiểm tra đăng nhập bằng role runtime
        end
        I->>P: PREPARED và kết quả
    end
    I->>K: group.infrastructure.results
    I->>P: Ghi published_at sau ACK
```

1. Cần bật `RELEASE_ROLLOUT_ENABLED=true` ở deployment-service và duyệt `rollout=true`, `ALL_OR_NOTHING`. Chỉ phát lệnh khi toàn bộ service đã chọn build thành công. `images` chứa tham chiếu theo digest. `workloads` lấy cổng, visibility, readiness và `configRefs` từ bản đã duyệt, kèm `origin` của job thành công. Thiếu origin hoặc bằng chứng hợp lệ sẽ chặn cấp phát. Yêu cầu cũ thiếu workload nhận `MISSING_WORKLOADS`.
2. [SandboxWorker](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxWorker.java) kiểm tra ID lệnh và nhóm. Unique index giữ chỗ cả khi worker bị dừng giữa chừng. [Khi nâng cấp](rollout-upgrades.md), worker giữ bản ổn định và cấp mạng riêng cho bản mới trên cùng Engine. Khi cả hai mạng đang bận, lệnh mới nhận `ENVIRONMENT_BUSY`. Dữ liệu khác dùng lại ID cũ không ghi đè được. Việc cấp phát và gửi kết quả dùng khóa hàng PostgreSQL với `SKIP LOCKED`.
3. [DockerSandbox](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/DockerSandbox.java) dùng tên và nhãn theo phạm vi. Trước quyết định rollout đầu tiên, gửi lại cùng lệnh đã chuẩn bị sẽ kiểm tra tài nguyên, tạo lại phần bị mất và giữ nguyên tài nguyên phù hợp. Docker lỗi, chưa nạp image hoặc cấu hình bị sửa ngoài hệ thống sẽ được kiểm tra lại sau 30 giây. Nếu lỗi kéo dài, kiểm tra Docker và xử lý sai lệch hoặc thu hồi lệnh. Worker không tự xóa container lạ.
4. Kết quả chứa ID lệnh và nhóm, project, môi trường, phiên bản manifest, tên mạng, tên container, cổng loopback nếu có và `errorCode` nếu từ chối. Bên nhận cần khử trùng theo `eventId` vì tiến trình có thể dừng sau ACK trước khi đánh dấu gửi. Khi trạng thái tài nguyên không đổi, phát lại lệnh giữ nguyên bản ghi kết quả. Kết quả mới thêm `targets` gồm digest, điều kiện và thời hạn. Trạng thái build của nhóm giữ nguyên `BUILD_SUCCEEDED` trong suốt rollout.

## Vận hành trên máy thử

- Chạy JAR infrastructure-service trên máy có Docker CLI và quyền truy cập Engine thử nghiệm. Dùng PostgreSQL và Kafka của môi trường đó, đặt `GATEWAY_KEY_FILE` như các service khác. Chỉ cho producer tin cậy ghi vào topic lệnh. Tạo hai topic trong sơ đồ nếu broker tắt tự tạo. Mỗi worker dùng một Engine cố định. Đăng ký node theo [hướng dẫn cluster và Vault](sandbox-runtime.md).
- Cấu hình [ký, quét, kiểm tra quyền đọc registry và giữ digest](image-policy.md) trước khi phát lệnh. Mỗi worker cần đọc được bằng chứng và khóa công khai của project.
- Nạp trước HAProxy theo digest bên dưới cùng từng image ứng dụng theo đúng tên `<registry>/<projectId>/<serviceKey>@sha256:…`. Biến `RELEASE_SANDBOX_REGISTRY` mặc định là `localhost:5000/source2deploy`, gồm cả tiền tố repository. Worker dùng `--pull=never`. Giữ các digest cho tới khi hết thời hạn rollback.
- Cấp dữ liệu dưới đây cho từng service và bật `RELEASE_SANDBOX_ENABLED=true`. Khi bật lần đầu, consumer dùng `earliest`, nên kiểm tra các lệnh đang tồn trước khi mở quyền. Flyway V2 và V3 chuẩn bị bảng điều phối. Chỉ service có khai báo database mới cần cấu hình [đích PostgreSQL riêng](sandbox-databases.md).
- Mỗi service có DNS alias trùng service key trên bridge nội bộ. Key phải là nhãn DNS chữ thường dài tối đa 63 ký tự, trừ `localhost`, `ingress-proxy` và tiền tố `s2d-db-`. Giới hạn mỗi nhóm là 20 service, 8192 MiB và 8 CPU. Container chạy bằng UID riêng, bỏ capabilities, root filesystem chỉ đọc, có vùng tạm và giới hạn PID. Nếu khai báo readiness, image phải cung cấp `wget` và shell. Không tự tạo volume từ chỉ thị `VOLUME` trong image.
- Chỉ proxy được publish cổng động ở `127.0.0.1`. Dùng `curl.exe -H "Host: api.localhost" http://127.0.0.1:<loopbackPort>/` với service `api` đã khởi động. Host khác danh sách PUBLIC nhận 403. Nhóm chỉ có INTERNAL không cần proxy. Chỉ coi mạng này là cách ly giữa các container thử nghiệm. Người có quyền điều khiển Engine vẫn có thể truy cập tài nguyên.

| Bảng | Điều kiện bắt buộc |
| --- | --- |
| `sandbox_services` | Project, môi trường, service, cổng, UID 10000–60000, RAM và CPU. Cấp riêng `registry_read` và `allow_public`. |
| `sandbox_image_reviews` | Nếu có dòng đánh giá cũ thì mọi cờ phải đạt và thời hạn giữ còn trên 7 ngày. Cờ thủ công chỉ có thể chặn thêm. Worker luôn xác minh bằng chứng đã ký. |
| `sandbox_image_holds` | Worker tự ghi sau khi kiểm tra registry và chữ ký. Giữ vô thời hạn khi lệnh đang hoạt động và thêm 7 ngày khi thu hồi. |
| `sandbox_secret_versions` | Phiên bản UUID đã bật, đúng project, môi trường, service và tên biến. |
| `sandbox_migrations` | Nếu service khai báo database, cần chuỗi phiên bản liên tục, tương thích ngược, đã duyệt đúng nội dung và phạm vi. Worker áp dụng bản `PENDING` và kiểm tra lại bản `APPLIED` trên đích. |

[SandboxPolicy](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxPolicy.java) kiểm tra các khai báo trước khi tạo tài nguyên. [Bước 8.2](sandbox-databases.md) đã cấp quyền trong database và chạy migration dưới khóa riêng. [Bước 8.3](image-policy.md) kiểm tra image trước khi thay đổi database. Không thực thi SQL do repository cung cấp.

## Cấu hình và di chuyển dữ liệu

Khi duyệt, có thể chỉ định tham chiếu theo phiên bản. Ví dụ sau là một phần của request duyệt.

```json
{
  "overrides": {
    "api": {
      "visibility": "PUBLIC",
      "configRefs": { "TOKEN": "s2d-secret://5a721079-d590-41f9-8137-819fe353c622/TOKEN" }
    }
  }
}
```

Mỗi UUID tham chiếu tới một đường dẫn riêng trong [Vault KV v2](sandbox-runtime.md). Worker chỉ cấp các phiên bản đã bật cho đúng service, ghi vào tmpfs theo lệnh và mount chỉ đọc. Ứng dụng đọc `/run/secrets/TOKEN/value`. Không cần tự tạo volume chứa giá trị.

Quy trình chuyển [deployment_env_vars](../../deployment-service/src/main/resources/db/migration/V3__inbox_outbox_and_idempotency.sql) với công cụ nhập từng dòng ở bước 8.4

1. Kiểm kê theo `deployment_id` và `var_key`, ánh xạ tới project, môi trường, service. Giữ các dòng chưa xác định được chủ sở hữu để duyệt riêng. Không đưa `var_value` ra log, Kafka hoặc báo cáo.
2. Tạo phiên bản ở kho đích bằng tiến trình chuyển dữ liệu có quyền giới hạn. Dùng ID dòng nguồn và phiên bản để tránh tạo trùng khi chạy lại. Lưu ánh xạ mới riêng, giữ nguyên `secret_ref` và `var_value` cũ.
3. Cấp quyền đọc đúng service, đọc lại dưới danh tính runtime, so sánh trong bộ nhớ và thử đọc chéo môi trường để xác nhận bị chặn. Ghi nhận thành công hoặc thất bại theo ID. Dòng lỗi tiếp tục dùng đường cũ.
4. Chuyển từng nhóm nhỏ, kiểm thử restart và rollback bằng phiên bản cũ. Dừng ghi giá trị trực tiếp khi toàn bộ bên đọc đã được chuyển. Chỉ sau thời hạn rollback và phê duyệt mới thay ràng buộc `NOT NULL`, xóa giá trị cũ theo đợt và thu hồi quyền cũ. Bước này chưa thay đổi dữ liệu thật.

## Thu hồi và kiểm thử

Người vận hành có thể thu hồi bằng câu lệnh tham số hóa sau. Xác nhận đúng ID, project và môi trường trước khi thực hiện. Worker xóa container thuộc lệnh, kể cả khi đang chạy. Worker dọn container giữ secret và volume tmpfs riêng. Mạng, proxy, database và phiên bản trong Vault được giữ. Lệnh đã thu hồi không cấp lại khi Kafka phát lại.

```sql
update sandbox_commands set status='RETIRING', next_attempt=now()
where command_id=:command_id and project_id=:project_id and environment=:environment
  and (status in ('PENDING','STAGING') or (status='PREPARED' and published_at is not null));
```

```powershell
docker pull python:3.12-alpine
docker pull haproxy@sha256:eec148bb95375dd4cc6392b0a6fa29923cbe176a617edbeda95aa65cf4886042
mvn -B -ntp -pl infrastructure-service -am test "-Dtest=SandboxWorkerTest,SandboxDockerIT" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp verify
```

[SandboxWorkerTest](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxWorkerTest.java) dùng PostgreSQL thật, giả lập Docker và Kafka để ép lỗi rồi tạo lại worker. [SandboxDockerIT](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxDockerIT.java) chạy riêng với Spring Boot, Testcontainers, Kafka, PostgreSQL, Buildx, hai service Python và HAProxy. Bài test gửi lệnh trực tiếp vào Kafka, dùng dữ liệu xét duyệt mẫu và dọn tài nguyên sau khi kiểm tra. Phía phát lệnh được kiểm tra riêng trong [ReleaseGroupIntegrationTest](../../deployment-service/src/test/java/com/source2deploy/deploymentservice/ReleaseGroupIntegrationTest.java). Chưa chạy rollout mười service của Source2Deploy.

## Kết quả bước 8.1 tại commit `98741bd` ngày 24/12/2026

- `mvn verify` thành công ở 14/14 module với 204 test, 0 lỗi, 0 bỏ qua. Trong đó có hai test về cấu hình mặc định và hạn mức, bốn test xử lý lệnh trên PostgreSQL.
- Lệnh kiểm thử riêng ở trên chạy 5 test, 0 lỗi, 0 bỏ qua. Bốn test PostgreSQL trùng với lần verify. Ca bổ sung là `SandboxDockerIT`.
- API công khai trả HTTP 200, host nội bộ qua proxy nhận 403. API truy cập được worker qua DNS. Container ở mạng ngoài không phân giải được tên worker và không kết nối được tới IP riêng. Chỉ API đọc được file thử nghiệm qua mount chỉ đọc.
- Gửi lại lệnh giữ nguyên ID của tài nguyên đang có, khôi phục container đã xóa và phát hiện CPU bị sửa. Khi thu hồi, cả hai workload được xóa, mạng và proxy vẫn tồn tại. Fixture sau đó dọn cả tài nguyên dùng chung của bài test.
