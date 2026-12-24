# Bước 8.2 — Migration PostgreSQL cho từng service

[Kế hoạch](implementation-plan.md#step-8) · [Luồng sandbox](sandbox.md) · [Flyway V3](../../infrastructure-service/src/main/resources/db/migration/V3__sandbox_database_plans.sql)

`infrastructure-service` chuẩn bị schema và quyền trước khi tạo workload. Mỗi service có thể dùng một database PostgreSQL riêng cho từng project và môi trường. Service không dùng database giữ cả `database_name` và `schema_version` bằng `NULL`. Sandbox mặc định tắt.

## Hai nơi lưu trạng thái

| Nơi lưu | Dữ liệu | Khi xảy ra lỗi |
| --- | --- | --- |
| Database điều phối của infrastructure-service | `sandbox_services`, `sandbox_migrations`, `sandbox_commands.database_plans` | Lưu quyền, nội dung được duyệt, phiên bản cần đạt và trạng thái điều phối. |
| Database ứng dụng | `s2d_app` cho dữ liệu và `s2d_meta.history` cho phiên bản, digest, thời điểm áp dụng | DDL, lịch sử và quyền cùng commit hoặc rollback trong một transaction. |

[SandboxDatabases](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxDatabases.java) kiểm tra tất cả plan trước khi mở kết nối đích. Chuỗi phiên bản phải bắt đầu từ 1, liên tục tới `schema_version`, cùng chủ sở hữu và runtime role. Một lệnh đã lưu danh sách digest không thể tự chuyển phiên bản ở lượt xử lý sau.

[PostgresSandboxMigration](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/PostgresSandboxMigration.java) lấy khóa `pg_try_advisory_xact_lock` trong database đích. Worker đối chiếu lịch sử đã commit rồi chỉ chạy phần còn thiếu. Trước khi cấp quyền, worker kiểm tra tên, kiểu, nullability, identity, default và chủ sở hữu của bảng và cột thuộc phạm vi quản lý. Việc này không xác minh mọi index, trigger hoặc ràng buộc do quản trị viên thêm bên ngoài.

## Chuẩn bị môi trường thử

1. Người vận hành tạo trước database trống và hai login riêng trên PostgreSQL 16. Login migration sở hữu database. Login runtime không sở hữu DB. Cả hai không có quyền superuser, tạo database, tạo role, replication, bypass RLS hoặc thành viên của role khác. Thu hồi quyền mặc định của PUBLIC trên **database thử mới**. Kiểm tra runtime không có quyền tạo schema hoặc tạo object trong `public`. Không trỏ tới database điều phối hoặc database đã có dữ liệu.
2. Cấp file mật khẩu migration cho tiến trình infrastructure-service. Cấp thông tin đăng nhập runtime riêng cho ứng dụng theo [cơ chế secret có phiên bản](sandbox.md). Runtime dùng schema `s2d_app`, cần chỉ rõ schema trong truy vấn hoặc cấu hình kết nối. Worker gắn container PostgreSQL được duyệt vào mạng nội bộ và kiểm tra đăng nhập bằng [PGPASSFILE từ Vault](sandbox-runtime.md). Người vận hành tạo login trước. Mật khẩu không đi qua Kafka. Chỉ dùng mạng thử tin cậy. Chưa có quản lý chứng thư cho kết nối từ xa.
3. Trên mọi worker cùng môi trường, khai báo cùng danh sách đích bằng cấu hình Spring đặt ngoài repository. Chỉ cho phép đúng cặp host và port, tên database, project, môi trường, service và role đã cấu hình. Dùng cùng cách đặt tên host cho cùng máy chủ. [SandboxDatabaseTargets](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxDatabaseTargets.java) từ chối cấu hình trùng database hoặc login trên cùng host và port.

```yaml
release:
  sandbox:
    enabled: true
    targets:
      - project-id: "11829e82-121f-41fc-8267-b02992a1a29a"
        environment: test
        service-key: api
        database-name: orders
        host: localhost
        port: 5432
        username: app_owner
        password-file: "C:/sandbox-secrets/orders-owner.txt"
        runtime-role: app_runtime
        container-id: "<ID đầy đủ của container PostgreSQL trên node>"
```

## Khai báo và duyệt

Ví dụ sau dùng tham số bind trên database **điều phối**. Service `api` phải có bản ghi `sandbox_services` cùng project và môi trường. Tài khoản viết đề xuất và người có quyền phê duyệt cần được tách bằng quyền PostgreSQL của môi trường. `approved_by` là danh tính do quy trình vận hành cung cấp. Worker không xác thực danh tính người duyệt qua API.

```sql
begin;
update sandbox_services
   set database_name='orders', schema_version=1
 where project_id=:project_id and environment='test' and service_key='api';

insert into sandbox_migrations
    (project_id,environment,service_key,database_name,schema_version,
     backwards_compatible,status,plan,runtime_role,access_mode)
values
    (:project_id,'test','api','orders',1,true,'PENDING',
     '[{"op":"CREATE_TABLE","table":"orders","columns":{"note":"TEXT"}}]'::jsonb,
     'app_runtime','READ_WRITE');
commit;

select m.*, sandbox_migration_digest(m) as digest_to_review
from sandbox_migrations m
where project_id=:project_id and environment='test' and service_key='api'
  and database_name='orders' and schema_version=1;
```

Người duyệt kiểm tra nội dung, quyền, khả năng tương thích với phiên bản đang chạy và phiên bản rollback. Chỉ ghi nhận digest đã xem. Câu lệnh phải cập nhật đúng một dòng. Nếu không có dòng nào khớp, đọc và duyệt lại.

```sql
update sandbox_migrations m
   set approved_by=current_user, approved_digest=:reviewed_digest, status='PENDING'
 where project_id=:project_id and environment='test' and service_key='api'
   and database_name='orders' and schema_version=:version
   and status in ('PENDING','FAILED') and backwards_compatible
   and sandbox_migration_digest(m)=:reviewed_digest;
```

Digest ràng buộc phạm vi, phiên bản, role, quyền, cờ tương thích và nội dung JSONB. Dòng V2 chỉ có trạng thái `APPLIED` thiếu bằng chứng này sẽ bị chặn. Không tự dựng lại lịch sử cho database cũ. Cần đối chiếu, sao lưu và lập kế hoạch chuyển riêng trước khi đưa dữ liệu cũ vào phạm vi quản lý.

[SandboxChangePlan](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxChangePlan.java) chỉ biên dịch hai thao tác. `CREATE_TABLE` tự thêm khóa chính `id BIGINT GENERATED ALWAYS AS IDENTITY`. `ADD_COLUMN` thêm cột nullable. Các kiểu hỗ trợ là `BIGINT`, `INTEGER`, `TEXT`, `BOOLEAN`, `UUID`, `TIMESTAMPTZ` và `JSONB`. Không nhận SQL tự do, biểu thức default, thay đổi kiểu, xóa, đổi tên hay `NOT NULL`. Ví dụ plan phiên bản 2 giữ nguyên các hàng cũ.

```json
[
  {"op":"ADD_COLUMN","table":"orders","columns":{"active":"BOOLEAN"}}
]
```

Quyền được lấy từ phiên bản cuối đã duyệt. `READ_ONLY` cho phép SELECT. `READ_WRITE` thêm INSERT và UPDATE. Cả hai được CONNECT và USAGE trên schema ứng dụng, không được DELETE, sửa cấu trúc hoặc đọc bảng lịch sử qua các quyền worker cấp. Chỉ thu hẹp quyền khi phiên bản rollback còn hoạt động được. Đợi hết thời hạn rollback trước khi phê duyệt công việc xóa dữ liệu ở một quy trình riêng.

## Sự cố và phục hồi

| Dấu hiệu | Cách xử lý |
| --- | --- |
| Đang giữ khóa, mất kết nối tạm thời, file mật khẩu chưa sẵn sàng | Lệnh được hẹn lại sau 30 giây. PostgreSQL tự giải phóng khóa theo transaction. Kiểm tra kết nối, file và phiên đang giữ khóa nếu kéo dài. |
| Worker dừng sau commit ở đích, trước commit ở điều phối | Lượt sau đối chiếu `s2d_meta.history` và digest, không chạy lại DDL đã commit. |
| `DATABASE_DENIED` | Kiểm tra cấu hình đích, xác thực, quyền PUBLIC, chủ sở hữu và đặc quyền của login. |
| `MIGRATION_BLOCKED` | Kiểm tra chuỗi phiên bản, digest, phê duyệt, plan đã lưu và cấu trúc thực. Không sửa lịch sử để vượt kiểm tra. |
| `MIGRATION_FAILED` | Mọi thay đổi mới của đợt trên database đó được rollback. Dòng lỗi thành `FAILED`. Sửa plan chưa áp dụng, duyệt lại rồi gửi nhóm phát hành mới. Lệnh bị từ chối không tự chạy lại. |

Mỗi database có transaction riêng. Nếu service sau lỗi, các migration tương thích đã commit ở service trước được giữ lại. Worker dừng trước khi chuẩn bị workload của nhóm. Thu hồi workload không xóa database. Bước 8.4 kiểm tra đường mạng và kết nối bằng role runtime trước khi báo `PREPARED`.

## Kiểm thử

```powershell
mvn -B -ntp -pl infrastructure-service -am test "-Dtest=SandboxChangePlanTest,SandboxDatabaseTest,SandboxWorkerTest,SandboxDefaultsTest,SandboxDockerIT" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp verify
```

Cần Docker và các image trong [hướng dẫn chạy sandbox](sandbox.md). [SandboxDatabaseTest](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxDatabaseTest.java) dùng hai kết nối PostgreSQL để tranh khóa và mô phỏng mất transaction điều phối sau commit ở đích. [SandboxDockerIT](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxDockerIT.java) chạy Kafka, Spring, PostgreSQL và Docker thật. Test dùng JDBC từ JVM và psql trong container ứng dụng để kiểm tra dữ liệu và quyền runtime.

### Kết quả ngày 24/12/2026

- `mvn verify` qua 14/14 module, 224 test, không có lỗi hoặc test bị bỏ qua.
- Lượt riêng có `SandboxDockerIT` qua 27 test, gồm 26 test sandbox trùng với lượt verify và một ca tích hợp thật. Sau khi bổ sung ca hai database, lượt chạy lại bốn lớp test sandbox thường qua 27/27. Tổng cộng 226 ca khác nhau qua các lượt.
- Đã xác nhận giữ dữ liệu cũ khi thêm cột, thu hẹp quyền đọc, phát hiện schema bị sửa thủ công, từ chối plan chưa duyệt đúng digest, chờ khi khóa bận, chạy lại sau khi worker mất transaction điều phối và rollback khi một phiên bản lỗi. Với hai database, lỗi ở database thứ hai chặn tạo workload cho cả nhóm và giữ nguyên phần đã commit ở database thứ nhất.
