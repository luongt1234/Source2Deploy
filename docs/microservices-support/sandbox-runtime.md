# Bước 8.4 — Cluster Docker, Vault và kết nối runtime

[Kế hoạch](implementation-plan.md#step-8) · [Sandbox](sandbox.md) · [Database](sandbox-databases.md) · [Image](image-policy.md)

Phạm vi là một tập Docker Engine do người vận hành đăng ký. Một nhóm chạy trên một Engine, không chia container của cùng nhóm sang nhiều node. Các worker dùng chung Kafka và PostgreSQL điều phối. Mỗi worker chạy cạnh một Engine với Docker context cố định. Worker giữ workload ở trạng thái `created` để bước 9 điều phối khởi động. Chỉ container kiểm tra và các thành phần hỗ trợ được chạy trong lúc chuẩn bị.

## Đăng ký và thu hồi node

Lấy ID trên máy của worker bằng `docker info --format '{{.ID}}'`. [Flyway V5](../../infrastructure-service/src/main/resources/db/migration/V5__sandbox_clusters.sql) tạo hai bảng cần dữ liệu do người vận hành cấp. Ví dụ dưới đây dùng tham số bind trong database điều phối.

```sql
insert into sandbox_nodes(engine_id,accepting,memory_mb,cpu_millis)
values (:engine_id,true,8192,8000);

insert into sandbox_cluster_members(project_id,environment,engine_id)
values (:project_id,'test',:engine_id);
```

- [SandboxCluster](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/SandboxCluster.java) khóa lệnh và các node theo thứ tự cố định. Hạn mức là ngân sách do người vận hành dành riêng cho sandbox. Phải chừa tài nguyên cho hệ điều hành, database, kiểm tra tạm, proxy dùng chung sau thu hồi và các tải khác trên máy. Worker không đo tài nguyên còn trống của toàn bộ máy.
- Khi node nhận lệnh thiếu ngân sách, worker thử giữ chỗ trên node hợp lệ khác trước khi thay đổi hạ tầng. `engine_id` xác định worker được xử lý tiếp. Kiểm tra cả RAM và CPU của workload, proxy và container giữ secret. `CLUSTER_DENIED` cho biết thiếu quyền hoặc cấu hình giữ chỗ đã đổi. `CLUSTER_CAPACITY` cho biết không đủ ngân sách.
- Đặt `accepting=false` để ngừng nhận nhóm mới. Đợi lệnh đang chạy được [thu hồi](sandbox.md) rồi mới gỡ thành viên. Gỡ quyền khi đang hoạt động sẽ chặn lần đối chiếu tiếp theo. Lệnh đã gắn node chỉ được dọn trên node đó. Khi node mất kết nối, phục hồi worker trên đúng Engine. Chưa có tự động chuyển dữ liệu hay nhân bản sang node khác.
- Khi nâng từ V4, thu hồi nhóm đang hoạt động bằng worker cũ trước khi nâng. V5 không suy đoán Engine của tài nguyên đã tạo. Nếu còn lệnh cũ ở `STAGING`, `PREPARED` hoặc `RETIRING` chưa có `engine_id`, kiểm kê nhãn container và network trên máy gốc trước khi khôi phục ánh xạ và số tài nguyên đã giữ. Không chạy song song worker V4 và V5.
- Chuẩn bị đủ image, khóa xác minh, cấu hình Vault và đích PostgreSQL trên từng node được phép nhận lệnh. Nếu database chỉ tồn tại trên một máy, chỉ đăng ký máy đó cho môi trường tương ứng.

## Secret có phiên bản

[VaultSecrets](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/VaultSecrets.java) dùng [Vault KV v2](https://developer.hashicorp.com/vault/api-docs/secret/kv/kv-v2) tại mount `secret`. Mỗi lần xoay secret dùng UUID mới và một đường dẫn mới. Worker đọc đúng phiên bản KV số 1. Dữ liệu nằm trong trường `value` dạng Base64. Base64 là cách biểu diễn byte. Cần bảo vệ kết nối và kho lưu trữ.

| Cấu hình | Giá trị |
| --- | --- |
| `RELEASE_SANDBOX_VAULT_URL` | URL gốc HTTPS của Vault, không thêm dấu gạch chéo cuối. HTTP chỉ dùng để thử trên loopback. |
| `RELEASE_SANDBOX_VAULT_READERS` | Thư mục tuyệt đối ngoài repository. Token đọc ở `<projectId>/<environment>/<serviceKey>.token`. |
| Đường dẫn KV | `secret/data/s2d/<projectId>/<environment>/<serviceKey>/<varKey>/<versionUUID>` |
| Tham chiếu trong manifest | `s2d-secret://<versionUUID>/<varKey>` |

Tạo policy đọc riêng cho từng service. Ví dụ dưới đây dành cho một project thử.

```hcl
path "secret/data/s2d/11829e82-121f-41fc-8267-b02992a1a29a/test/api/*" {
  capabilities = ["read"]
}
```

Tài khoản nhập dùng token riêng, chỉ cấp quyền tạo tại phạm vi đã duyệt. Không đặt token ghi trên worker. Không chuyển token vào container ứng dụng. Token đọc được nạp lại từ file mỗi lần dùng. Tách quyền đọc file giữa các worker theo môi trường.

## Chuyển một dòng dữ liệu cũ

[VaultImport](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/VaultImport.java) là công cụ độc lập, không chạy theo lịch. Dùng login chỉ có SELECT trên `deployment_env_vars` và `deployments` của deployment-service. Đặt `LEGACY_DB_URL` dạng JDBC, `LEGACY_DB_USER`, `LEGACY_DB_PASSWORD_FILE`, `VAULT_IMPORT_TOKEN_FILE` và hai biến Vault ở bảng trên. Chỉ định đường dẫn file, không truyền nội dung bí mật qua dòng lệnh.

1. Chọn ID dòng nguồn và kiểm tra project, môi trường, service, tên biến. Với deployment một ứng dụng cũ chưa có service key, người vận hành phải xác định service đích. Ghi lại UUID mới cho lần chuyển này để có thể chạy lại.
2. Đóng gói JAR và chạy với sáu đối số theo thứ tự bên dưới. `$rowId` là khóa chính của dòng biến môi trường.

```powershell
mvn -B -ntp -pl infrastructure-service -am package
$jar = 'infrastructure-service/target/infrastructure-service-1.0.0-SNAPSHOT.jar'
$main = 'com.source2deploy.infrastructureservice.sandbox.VaultImport'
java "-Dloader.main=$main" -cp $jar org.springframework.boot.loader.launch.PropertiesLauncher $rowId $projectId test api TOKEN $versionId
```

3. Công cụ dùng `cas=0` để chỉ tạo khi chưa tồn tại, đọc lại bằng token của service và so sánh byte với nguồn. Chạy lại cùng UUID với giá trị khác sẽ thất bại. Chỉ khi đọc lại thành công mới in tham chiếu. Công cụ không sửa, xóa hay thay thế dòng cũ.
4. Sau khi kiểm tra kết quả, cấp quyền sử dụng phiên bản đó trong database điều phối và chỉ định tham chiếu trong `configRefs` khi duyệt manifest. Chỉ xóa dữ liệu cũ qua quy trình riêng sau thời hạn rollback. Lần xoay tiếp theo phải dùng UUID khác.

```sql
insert into sandbox_secret_versions(version_id,project_id,environment,service_key,var_key,enabled)
values (:version_id,:project_id,'test','api','TOKEN',true);
```

[RuntimeSecrets](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/RuntimeSecrets.java) kiểm tra quyền trước migration và đọc lại lúc tạo workload. Giới hạn 16 biến mỗi service, 1–65536 byte mỗi biến. Nội dung đi qua stdin tới container riêng không có mạng, được ghi trong volume tmpfs 2 MiB theo lệnh và service. File thuộc UID service, mode 0400. Worker so sánh lại nội dung trước khi mount chỉ đọc vào `/run/secrets/<varKey>/value`. Container giữ volume chạy đến khi thu hồi. Nếu mất vùng nhớ, gửi lại lệnh để nạp lại. Thu hồi lệnh xóa container giữ secret và volume của lệnh, giữ phiên bản ở Vault cho rollback. Quyền quản lý Docker cho phép đọc tài nguyên trên node. Chỉ dùng máy thử tin cậy và dữ liệu mẫu.

## Kết nối PostgreSQL

[RuntimeDatabase](../../infrastructure-service/src/main/java/com/source2deploy/infrastructureservice/sandbox/RuntimeDatabase.java) yêu cầu một container PostgreSQL riêng đã được vận hành trên đúng node. Khai báo `container-id` đầy đủ trong [cấu hình đích](sandbox-databases.md). Cổng trong container là 5432, chỉ publish cổng migration trên `127.0.0.1`. UID được cấp cho service xác định tên DNS `s2d-db-<uid>`. Dùng mật khẩu cho role runtime, không bật trust authentication.

Cấp secret `PGPASSFILE` với nội dung một dòng theo định dạng libpq, ví dụ `s2d-db-10001:5432:orders:app_runtime:<mật khẩu thử>`. Dùng quy trình lưu và cấp quyền ở trên. Nếu không có biến cũ, tạo trực tiếp một phiên bản ở Vault bằng quy trình vận hành rồi bật đúng UUID. Không đưa mật khẩu vào Dockerfile, Kafka, tham số CLI hay biến môi trường của container.

Worker nối container database vào mạng nội bộ, cấp `PGHOST`, `PGHOSTADDR`, `PGPORT`, `PGDATABASE`, `PGUSER`, `PGPASSFILE` và `PGCONNECT_TIMEOUT`. Đường dẫn PGPASSFILE trỏ tới file secret. Trước khi cấp workload, container psql tạm dùng cùng UID, mạng và mount để kiểm tra đăng nhập không mật khẩu bị từ chối, kiểm tra đúng địa chỉ, database, role, quyền dùng `s2d_app` và không dùng được `s2d_meta`. Lỗi trả `DATABASE_RUNTIME_DENIED`. Database và kết nối mạng dùng chung được giữ sau thu hồi. Kiểm tra lại cấu hình khi IP hoặc ID container thay đổi. Ứng dụng dùng JDBC cần tự đọc secret theo cấu hình của thư viện, các biến libpq không tự cấu hình Spring Datasource.

## Kiểm thử độc lập

```powershell
docker pull python@sha256:3ed2b2d6f92e4b4fce1ae0ea0e6759f05799626387ec288962e947565ab7d3dc
docker pull postgres@sha256:f2f98726820d0342055351c6e9d36e705f5bfffb3dd53ff556325114b08afb6d
mvn -B -ntp -pl infrastructure-service -am test "-Dtest=VaultImportIT,SandboxDockerIT" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp verify
```

[VaultImportIT](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/VaultImportIT.java) dùng Vault dev và hai bảng nguồn tạm. [SandboxDockerIT](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxDockerIT.java) dùng Kafka, Spring, Vault, PostgreSQL điều phối, PostgreSQL ứng dụng, Docker và HAProxy thật. Registry và bằng chứng image dùng fixture của bài thử hạ tầng. [SandboxWorkerTest](../../infrastructure-service/src/test/java/com/source2deploy/infrastructureservice/sandbox/SandboxWorkerTest.java) dùng PostgreSQL thật và mô phỏng hai ID Engine. Không sửa Docker Swarm, Kubernetes hoặc tài nguyên cloud.

### Kết quả ngày 24/12/2026

- `mvn verify` qua 14/14 module với 239 test. Hai bài tích hợp chạy riêng đều qua. Tổng cộng 241 ca khác nhau, 0 lỗi và 0 bỏ qua. Đã chạy lại `SandboxDockerIT` thành công với cổng migration chỉ bind vào loopback.
- Hai ID Engine mô phỏng xác nhận lệnh được chuyển trước khi tạo tài nguyên nếu node đầu hết chỗ, giữ nguyên node khi phát lại hoặc thu hồi, chặn khi mất quyền và cho phép dừng nhận lệnh mới. Bài Docker dùng một Engine thật.
- Từ container `api`, psql xác nhận role `app_runtime` đọc được hàng mẫu và bị từ chối khi truy cập bảng lịch sử. Container `worker` thiếu secret không đăng nhập được. Probe xác nhận PostgreSQL từ chối đăng nhập không mật khẩu. Sau thu hồi, container giữ secret và volume tmpfs đã được xóa.
- Công cụ nhập chạy lại cùng phiên bản thành công, từ chối dữ liệu khác và giữ nguyên giá trị nguồn. Chỉ dùng dữ liệu giả. Chưa chuyển secret thật hoặc rollout mười service.
