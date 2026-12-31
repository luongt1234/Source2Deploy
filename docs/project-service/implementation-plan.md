# Kế hoạch triển khai `project-service` & đồng bộ phân quyền

**Nhánh dự kiến** `feat/project-service` · **Service** cổng `8081`, database `project_db` · **Issues** [#18](https://github.com/luongt1234/Source2Deploy/issues/18), [#19](https://github.com/luongt1234/Source2Deploy/issues/19)

Mục tiêu nghiệm thu là **`project-service` trở thành nguồn sự thật duy nhất (single source of truth)** về chủ sở hữu dự án, danh mục repository và phân quyền môi trường (`grants`): người dùng tạo project qua API sẽ tự động có repository chính cùng quyền mặc định, được đồng bộ tin cậy qua Transactional Outbox / Kafka / Idempotent Inbox sang `deployment-service` để tạo được ngay `release-group` mà không cần can thiệp SQL thủ công, đồng thời cách ly tuyệt đối dữ liệu giữa các chủ sở hữu dự án.

---

## 1. Đối chiếu thực trạng baseline & khoảng trống cần đóng

| Vấn đề tại baseline | Tệp hiện tại | Hệ quả cần khắc phục |
|---|---|---|
| Không có `owner_subject` & chưa dùng `@CurrentUser` | [V1__init_projects.sql](../../project-service/src/main/resources/db/migration/V1__init_projects.sql), [ProjectController.java](../../project-service/src/main/java/com/source2deploy/projectservice/presentation/controller/ProjectController.java), [ProjectRepositoryController.java](../../project-service/src/main/java/com/source2deploy/projectservice/presentation/controller/ProjectRepositoryController.java) | `GET /api/v1/projects` trả toàn bộ DB; user có `project:create` có thể thêm repo hoặc tự cấp/thu hồi grant trên project của người khác. |
| Tạo project không tự khởi tạo `project_repositories` & grant | [ProjectApplicationService.java](../../project-service/src/main/java/com/source2deploy/projectservice/application/service/ProjectApplicationService.java) | Tạo project xong bảng `project_repositories` và `project_repository_grants` vẫn rỗng → gọi `POST /api/v1/release-groups` bị chặn `403`. |
| Phát Kafka trực tiếp ngoài transaction & thiếu sự kiện grant | [KafkaProjectEventPublisher.java](../../project-service/src/main/java/com/source2deploy/projectservice/infrastructure/messaging/producer/KafkaProjectEventPublisher.java), [ProjectRepositoryCatalog.java](../../project-service/src/main/java/com/source2deploy/projectservice/application/service/ProjectRepositoryCatalog.java) | Có thể mất sự kiện khi broker lỗi sau DB commit; `release_project_grants` của `deployment-service` không tự đồng bộ khi cấp/thu hồi quyền. |
| Chưa có unique index tên dự án & sai loại ngoại lệ | [V1__init_projects.sql](../../project-service/src/main/resources/db/migration/V1__init_projects.sql), [ProjectApplicationService.java](../../project-service/src/main/java/com/source2deploy/projectservice/application/service/ProjectApplicationService.java) | `existsByName` bị race condition khi gọi đồng thời, khóa trùng tên toàn hệ thống thay vì theo chủ sở hữu, và ném `IllegalArgumentException` (`400`) thay vì `ConflictException` (`409`) đa ngôn ngữ. |
| Thiếu API vòng đời, phân trang & rule Gateway | [Project.java](../../project-service/src/main/java/com/source2deploy/projectservice/domain/model/Project.java), [ApiPermissions.java](../../shared/resource-security/src/main/java/com/source2deploy/security/ApiPermissions.java) | Đã có `updateDetails` / `archive` trong domain nhưng chưa có UseCase, Controller, `PageQuery`/`PageResponse` và rule trên Gateway. |
| Nguy cơ đảo thứ tự sự kiện `GRANTED` / `REVOKED` | `release_project_grants` trong `deployment-service` | Cấp rồi thu hồi nhanh có thể bị bản tin `GRANTED` retry muộn ghi đè nếu không có số thứ tự `revision` đơn điệu. |

---

## 2. Thiết kế hợp đồng sự kiện & luồng đồng bộ liên service

```mermaid
sequenceDiagram
    actor U as Người dùng (@CurrentUser)
    participant G as Gateway (ApiPermissions)
    participant P as project-service
    participant PDB as project_db
    participant K as Kafka (project.events)
    participant D as deployment-service
    participant DDB as deployment_db

    U->>G: POST / PATCH / DELETE trên /api/v1/projects/**
    G->>P: X-S2D-Gateway-Key + X-S2D-User-Subject + Roles
    P->>PDB: 1 Transaction:<br/>1. Kiểm tra owner / ADMIN & trạng thái ACTIVE<br/>2. Ghi projects / project_repositories / grants<br/>3. Tăng đơn điệu revision trên project_grant_ledger<br/>4. Ghi project_outbox_events
    P-->>U: ApiResponse (201 / 200) đa ngôn ngữ vi/en

    P->>K: ProjectOutboxRelay phát DomainEvent (key = projectId)
    K->>D: ProjectGrantSyncConsumer
    D->>DDB: 1 Transaction:<br/>1. Ghi deployment_inbox_events (dedup eventId)<br/>2. Khóa dòng trạng thái đồng bộ theo (project, repoUrl, env, principal)<br/>3. Chỉ áp dụng nếu event.revision > last_revision
```

### Hợp đồng trong `shared/event-contracts`

1. **`KafkaTopics`**: bổ sung hằng số `PROJECT_EVENTS = "project.events"` và `PROJECT_EVENTS_DLT = "project.events.DLT"`.
2. **`ProjectGrantChangedEvent`** (bất biến, đặt trong `com.source2deploy.event.project`):
   ```java
   public record ProjectGrantChangedEvent(
           UUID projectId,
           String sourceKey,
           String repositoryUrl,
           String environment,
           String principal,
           Action action,      // GRANTED | REVOKED
           long revision,      // > 0, tăng đơn điệu trên mỗi tuple (projectId, repositoryUrl, environment, principal)
           Instant changedAt
   ) {
       public enum Action { GRANTED, REVOKED }
   }
   ```
   - **Partition key Kafka**: `projectId.toString()` để mọi thay đổi của cùng một project luôn đi vào cùng một partition theo đúng thứ tự ghi outbox.
   - **Bất biến chống đảo thứ tự**: Kể cả khi consumer chạy nhiều thread hoặc phát lại DLT, bên nhận luôn so sánh `event.revision() > last_revision` trên bảng ledger đồng bộ trước khi `INSERT` hoặc `DELETE` dòng trong `release_project_grants`.

---

## 3. Thiết kế Schema & Migration Flyway

### A. `project-service` — `V3__project_ownership_and_outbox.sql`

1. **Mở rộng bảng `projects`**:
   - Thêm `owner_subject VARCHAR(128)` → backfill `'legacy-system'` cho các bản ghi cũ (nếu có) → đặt `NOT NULL`.
   - Thêm `description VARCHAR(1000)`.
   - Tạo unique index theo chủ sở hữu và tên không phân biệt hoa thường:
     ```sql
     CREATE UNIQUE INDEX uq_projects_owner_lower_name
         ON projects (owner_subject, lower(name));
     CREATE INDEX idx_projects_owner_status
         ON projects (owner_subject, status, created_at DESC);
     ```
   - Backfill tự động: với mọi dòng trong `projects` chưa có bản ghi tương ứng trong `project_repositories`, chèn 1 dòng `source_key = 'primary'` dùng `repository_url`, `default_branch`, `github_connection_id` của project đó để dữ liệu cũ tương thích 100%.

2. **Bảng `project_grant_ledger`** *(giữ `revision` tăng đơn điệu kể cả sau khi xóa rồi cấp lại)*:
   ```sql
   CREATE TABLE project_grant_ledger (
       project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
       repository_url VARCHAR(512) NOT NULL,
       environment VARCHAR(50) NOT NULL,
       principal VARCHAR(128) NOT NULL,
       revision BIGINT NOT NULL,
       active BOOLEAN NOT NULL,
       updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
       PRIMARY KEY (project_id, repository_url, environment, principal)
   );
   ```
   - Mỗi lần `grant` (từ không có → có): `UPSERT` tăng `revision = ledger.revision + 1`, `active = true` và ghi 1 outbox `GRANTED`. Gọi `grant` lặp khi `active = true` là **idempotent** (không tăng `revision`, không phát sự kiện thừa).
   - Mỗi lần `revoke` (hoặc xóa repo phụ / archive project): nếu `active = true`, tăng `revision = ledger.revision + 1`, đặt `active = false`, xóa dòng trong `project_repository_grants` và ghi 1 outbox `REVOKED`. Gọi `revoke` khi chưa có quyền là **idempotent**.

3. **Bảng `project_outbox_events`**:
   ```sql
   CREATE TABLE project_outbox_events (
       id UUID PRIMARY KEY,
       aggregate_id UUID NOT NULL,
       topic VARCHAR(128) NOT NULL,
       partition_key VARCHAR(128) NOT NULL,
       event_type VARCHAR(128) NOT NULL,
       payload TEXT NOT NULL,
       status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
       attempts INT NOT NULL DEFAULT 0,
       next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
       last_error VARCHAR(500),
       created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
       published_at TIMESTAMP WITH TIME ZONE
   );
   CREATE INDEX idx_project_outbox_pending
       ON project_outbox_events (status, next_attempt_at, created_at)
       WHERE status = 'PENDING';
   ```

### B. `deployment-service` — `V14__project_grant_sync.sql`

- Tạo bảng `release_project_grant_sync` để lưu `last_revision` cho cả trạng thái đã cấp lẫn đã thu hồi (tombstone):
  ```sql
  CREATE TABLE release_project_grant_sync (
      project_id UUID NOT NULL,
      environment VARCHAR(50) NOT NULL,
      principal VARCHAR(128) NOT NULL,
      repository_url VARCHAR(512) NOT NULL,
      last_revision BIGINT NOT NULL,
      active BOOLEAN NOT NULL,
      updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
      PRIMARY KEY (project_id, environment, principal, repository_url)
  );
  ```
- Khi nhận `ProjectGrantChangedEvent`:
  1. Kiểm tra chống trùng `eventId` trong `deployment_inbox_events` (`consumer_name = 'project-grant-sync'`).
  2. Khóa/đọc `release_project_grant_sync`: nếu `existing.last_revision >= event.revision` → ghi inbox `IGNORED` và kết thúc.
  3. Cập nhật `release_project_grant_sync(last_revision = event.revision, active = ...)` và đồng thời:
     - Nếu `GRANTED`: `INSERT INTO release_project_grants ... ON CONFLICT DO NOTHING`.
     - Nếu `REVOKED`: `DELETE FROM release_project_grants WHERE project_id=? AND environment=? AND principal=? AND repository_url=?`.
  - Giữ tương thích hoàn toàn với các test hiện có của `deployment-service` chèn trực tiếp vào `release_project_grants`.

---

## 4. Quy tắc nghiệp vụ, Phân quyền & Bảng API

### Quy tắc phân quyền đối tượng
1. **Quyền quản trị dự án (`requireOwnerOrAdmin`)**: chỉ user có `principal.subject().equals(project.ownerSubject())` hoặc `principal.isAdmin()`. Không thỏa trả `ForbiddenException` (`403`).
2. **Quyền xem dự án (`requireViewer`)**: `owner`, `ADMIN`, hoặc user có ít nhất 1 bản ghi trong `project_repository_grants` thuộc `projectId` đó. Không thỏa trả `ForbiddenException` (`403`); project không tồn tại trả `ProjectNotFoundException` (`404`).
3. **Ràng buộc trạng thái `ARCHIVED`**:
   - Khi project ở trạng thái `ARCHIVED`, mọi thao tác ghi (`PATCH` project, đăng ký/xóa repo, cấp grant mới) đều bị từ chối với `ConflictException(ProjectMessageCode.PROJECT_ARCHIVED)` (`409`).
   - Khi gọi `POST /api/v1/projects/{id}/archive`: chuyển `status = ARCHIVED`, thu hồi toàn bộ grant đang active của project đó (phát đầy đủ `ProjectGrantChangedEvent(REVOKED)` qua outbox) để chặn ngay việc tạo/duyệt deployment mới bên `deployment-service`. Gọi `archive` lại trên project đã `ARCHIVED` là idempotent (`200 OK`).
4. **Hành vi khi tạo Project mới (`POST /api/v1/projects`)**:
   - Đặt `ownerSubject = currentUser.subject()`.
   - Tự động đăng ký repository mặc định vào `project_repositories` với `sourceKey = "primary"` (hoặc `primarySourceKey` tùy chọn nếu hợp lệ).
   - Tự động cấp grant mặc định trên môi trường cấu hình `project.default-grant-environments` (mặc định `dev`) cho `ownerSubject`, ghi ledger `revision = 1` và xếp hàng `ProjectGrantChangedEvent(GRANTED)` + `ProjectCreatedEvent` vào `project_outbox_events` trong **cùng 1 transaction**.
5. **Bảo vệ repository chính khi xóa repo**:
   - `DELETE /api/v1/projects/{id}/repositories/{sourceKey}`: không cho xóa repository cuối cùng hoặc repository đang trùng `projects.repository_url` (trả `409 Conflict` hướng dẫn cập nhật repo chính hoặc archive project); khi xóa repo phụ, tự động thu hồi toàn bộ grant của repo đó qua ledger + outbox trước khi xóa dòng repo.

### Bảng API & Quyền trên Gateway ([ApiPermissions.java](../../shared/resource-security/src/main/java/com/source2deploy/security/ApiPermissions.java))

| Method & Path | Gateway Permission | Kiểm tra ở Service | Phản hồi |
|---|---|---|---|
| `POST /api/v1/projects` | `project:create` | Authenticated | `201 Created` · `ApiResponse<ProjectResponse>` |
| `GET /api/v1/projects` | `project:read` | Lọc theo `owner` ∪ `granted` (`ADMIN`: tất cả) | `200 OK` · `ApiResponse<PageResponse<ProjectResponse>>` (`page`, `size`, `status`, `keyword`) |
| `GET /api/v1/projects/{id}` | `project:read` | Viewer (`owner` / `granted` / `ADMIN`) | `200 OK` · `ApiResponse<ProjectResponse>` |
| `PATCH /api/v1/projects/{id}` | `project:create` | Owner / Admin (`ACTIVE`) | `200 OK` · cập nhật `name`, `description`, `defaultBranch` (đồng bộ sang repo chính) |
| `POST /api/v1/projects/{id}/archive` | `project:create` | Owner / Admin | `200 OK` · chuyển `ARCHIVED` & thu hồi mọi grant |
| `POST /api/v1/projects/{id}/grants/resync` | `project:create` | Owner / Admin | `202 Accepted` · xếp hàng đồng bộ lại toàn bộ grant & tombstone qua outbox |
| `POST /api/v1/projects/{id}/repositories` | `project:create` | Owner / Admin (`ACTIVE`) | `201 Created` · `ApiResponse<RepositorySource>` |
| `GET /api/v1/projects/{id}/repositories` | `project:read` | Viewer | `200 OK` · `ApiResponse<List<RepositorySource>>` |
| `DELETE /api/v1/projects/{id}/repositories/{sourceKey}` | `project:create` | Owner / Admin (`ACTIVE`, không phải repo chính) | `204 No Content` · thu hồi grant qua outbox + xóa repo |
| `POST /api/v1/projects/{id}/repositories/{sourceKey}/grants` | `project:create` | Owner / Admin (`ACTIVE`) | `201 Created` · `ApiResponse<RepositoryGrant>` + outbox `GRANTED` |
| `GET /api/v1/projects/{id}/repositories/{sourceKey}/grants` | `project:read` | Owner / Admin | `200 OK` · `ApiResponse<List<RepositoryGrant>>` |
| `DELETE /api/v1/projects/{id}/repositories/{sourceKey}/grants` | `project:create` | Owner / Admin | `204 No Content` + outbox `REVOKED` |

### Mã thông điệp đa ngôn ngữ (`vi` / `en`) trong `ProjectMessageCode`
- `PROJECT_CREATED`, `PROJECT_UPDATED`, `PROJECT_ARCHIVED_SUCCESS`, `PROJECT_FETCHED`, `PROJECT_LIST_FETCHED`
- `REPOSITORY_REGISTERED`, `REPOSITORY_LIST_FETCHED`, `GRANT_ASSIGNED`, `GRANT_LIST_FETCHED`
- Lỗi nghiệp vụ: `PROJECT_NOT_FOUND` (`404`), `REPOSITORY_NOT_FOUND` (`404`), `PROJECT_FORBIDDEN` (`403`), `PROJECT_NAME_CONFLICT` (`409`), `PROJECT_ARCHIVED` (`409`), `REPOSITORY_CONFLICT` (`409`), `PRIMARY_REPOSITORY_PROTECTED` (`409`).

---

## 5. Lộ trình triển khai theo 4 Phase (Checklist)

### Phase 1 — Hợp đồng dùng chung & Gateway Permissions (`shared/`)
- [x] Thêm `PROJECT_EVENTS` và `PROJECT_EVENTS_DLT` vào [KafkaTopics.java](../../shared/event-contracts/src/main/java/com/source2deploy/event/KafkaTopics.java).
- [x] Tạo `ProjectGrantChangedEvent` kèm kiểm tra dữ liệu đầu vào và unit test round-trip JSON trong `shared/event-contracts`.
- [x] Bổ sung các rule `PATCH /api/v1/projects/*`, `POST /api/v1/projects/*/archive`, `DELETE /api/v1/projects/*/repositories/*` vào [ApiPermissions.java](../../shared/resource-security/src/main/java/com/source2deploy/security/ApiPermissions.java).

### Phase 2 — Domain, Migration `V3`, Phân quyền, CRUD/Phân trang & Outbox (`project-service`)
- [x] Viết migration `V3__project_ownership_and_outbox.sql` (thêm `owner_subject`, `description`, unique index `(owner_subject, lower(name))`, backfill `project_repositories` cho dữ liệu cũ, tạo `project_grant_ledger` và `project_outbox_events`).
- [x] Mở rộng `Project`, `ProjectJpaEntity`, `ProjectDto`, `ProjectResponse`, `UpdateProjectRequest`, `ProjectMessageCode` và `messages_vi.properties` / `messages_en.properties`.
- [x] Nâng cấp `ProjectApplicationService` và `ProjectRepositoryCatalog`:
  - Kiểm tra quyền `owner` / `viewer` / `ADMIN` từ `@CurrentUser UserPrincipal`.
  - Tạo project tự sinh repo `primary` + grant `dev` cho owner + ghi outbox trong cùng transaction.
  - Hỗ trợ `PageQuery` (`page`, `size`, `status`, `keyword`), `updateProject`, `archiveProject` (thu hồi toàn bộ grant), `deleteRepository` (bảo vệ repo chính, thu hồi grant của repo phụ).
  - Bắt `DataIntegrityViolationException` cho trùng tên cùng owner → ném `ConflictException(PROJECT_NAME_CONFLICT)`.
- [x] Thay `KafkaProjectEventPublisher` gửi trực tiếp bằng `ProjectOutboxStore` + `ProjectOutboxRelay` (`@Scheduled` dùng `FOR UPDATE SKIP LOCKED`, exponential backoff khi broker lỗi).

### Phase 3 — Consumer & Inbox đồng bộ quyền trong `deployment-service`
- [x] Viết migration `V14__project_grant_sync.sql` tạo bảng `release_project_grant_sync`.
- [x] Tạo `ProjectGrantSyncStore` + `ProjectGrantSyncConsumer` nghe `KafkaTopics.PROJECT_EVENTS`:
  - Bỏ qua an toàn các `eventType` khác (như `ProjectCreatedEvent`).
  - Ghi `deployment_inbox_events` chống trùng theo `eventId`.
  - Áp dụng `GRANTED` / `REVOKED` vào `release_project_grants` chỉ khi `event.revision() > last_revision`.

### Phase 4 — Kiểm thử toàn diện & Nghiệm thu trước commit
- [x] **Unit & Contract tests**: serialize/deserialize `ProjectGrantChangedEvent`, validate domain `Project` và `ProjectMessageCode` (`vi`/`en`).
- [x] **Integration tests trong `project-service` (Testcontainers PostgreSQL)**:
  - Migration `V1 → V2 → V3` chạy sạch trên DB đã có sẵn project cũ (kiểm tra backfill `owner_subject` và repo `primary`).
  - User A tạo project → tự có repo `primary` + grant `dev` + bản ghi `project_outbox_events`.
  - User B không nhìn thấy project của A trong `GET /api/v1/projects`, gọi `GET/PATCH/archive/grants` vào project của A nhận `403`; sau khi A cấp grant cho B trên 1 repo, B xem được project & danh sách repo nhưng vẫn bị chặn `403` nếu cố sửa project hoặc tự cấp thêm grant.
  - `ADMIN` xem và quản trị được mọi project.
  - Cùng User A tạo trùng tên (khác hoa/thường) nhận `409` (`vi`/`en`), nhưng User B tạo cùng tên đó vẫn thành công (`201`).
  - Phân trang + lọc `status=ACTIVE|ARCHIVED` + tìm kiếm `keyword`.
  - Xóa repo chính bị chặn `409`; xóa repo phụ hoặc `archive` project tự sinh đủ sự kiện `REVOKED` với `revision` tăng đúng thứ tự.
  - Kiểm tra biên: thiếu `X-S2D-User-Subject` (`401`), project/repo không tồn tại (`404`), payload sai định dạng (`400`), revoke idempotent (`204`).
- [x] **Integration tests đồng bộ trong `deployment-service` (Testcontainers PostgreSQL)**:
  - Áp dụng sự kiện `GRANTED` từ `project-service` → user tạo được ngay `release-group` mà không cần chèn SQL thủ công.
  - Áp dụng `REVOKED` → user bị chặn `403` ngay lập tức.
  - Phát lặp cùng `eventId` hoặc gửi bản tin `GRANTED` có `revision` cũ đến muộn sau `REVOKED` (`revision` lớn hơn) → bị bỏ qua (`IGNORED_STALE`), không mở lại quyền đã thu hồi.
  - `ReleaseMigrationTest` kiểm tra trọn chuỗi `V1 → V14`.
- [x] **Full Reactor Verification**: chạy `mvn -B -ntp verify` qua toàn bộ **14/14 module** đạt `0 failures, 0 errors, 0 skipped` trước khi commit.

---

## 6. Lệnh kiểm thử

```powershell
# Kiểm thử chọn lọc trong lúc phát triển
mvn -B -ntp -pl shared/event-contracts,shared/resource-security,project-service,deployment-service,gateway-service -am test

# Kiểm thử toàn bộ 14 module trước khi commit
mvn -B -ntp verify
```
