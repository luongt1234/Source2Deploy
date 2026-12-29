# Kế hoạch triển khai nhiều service (Monorepo & Polyrepo)

[Phân tích vấn đề và sơ đồ](README.md) · [Luồng một ứng dụng hiện tại](../deployment-flow.md) · Đã merge vào `master` (mốc khởi đầu `6e4b4f8`)

**Trạng thái** · Đã hoàn thành các bước 0–7.1 trên môi trường local, 8–9.4 trên sandbox Docker và toàn bộ các mở rộng 10.1–10.5. Các tồn đọng sản xuất ngoài phạm vi kế hoạch này được theo dõi tại [danh mục nợ kỹ thuật](../tech-debt/README.md).

**Cách làm mỗi bước** · Viết test tái hiện trước, chạy để thấy đúng nguyên nhân thất bại, triển khai phần nhỏ nhất, chạy lại test mới và hồi quy module. Khi thay contract, chạy cả bên gửi lẫn bên nhận. Ghi commit, lệnh, kết quả, số test bỏ qua và phần còn mô phỏng vào PR. Chỉ đánh dấu xong khi có bằng chứng cho tiêu chí đạt.

## Tổng quan theo bước triển khai

| Bước | Phần việc và tài liệu | Mốc liên quan | Trạng thái | Kết quả cần kiểm chứng |
|---|---|---|---|---|
| [0](#step-0) | [Bộ mẫu kiểm chứng monorepo](00-baseline.md) | — | Hoàn thành | Phân biệt lỗi nhận diện, sai context và lỗi Dockerfile |
| [1](#step-1) | [Hợp đồng manifest và sự kiện nhóm](01-contracts.md) | 0 | Hoàn thành | Đọc được payload cũ và manifest mới |
| [2](#step-2) | [Phân loại thành phần trong snapshot](02-discovery.md) | 1 | Hoàn thành | Nhận diện 10 service và 3 thư viện |
| [3](#step-3) | [Build context và phụ thuộc](03-build-context.md) | 2 | Hoàn thành | Kiểm tra context, module nguồn và phụ thuộc của từng service |
| [4](#step-4) | [Tạo nhóm và duyệt manifest](04-release-groups.md) | 1, 3 | Hoàn thành | Duyệt một lần, tạo một deployment con cho mỗi service đã chọn |
| [5](#step-5) | [Lập lịch và build từng service](05-group-builds.md) | 4 | Hoàn thành trên mẫu local | Giới hạn số job chạy đồng thời và trả digest đúng service |
| [6](#step-6) | [Tổng hợp kết quả, retry và hủy](06-group-results.md) | 5 | Hoàn thành | Bỏ qua kết quả trùng hoặc đến muộn |
| [7](#step-7) | [Tích hợp từ API đến registry](07-pipeline-validation.md) · [Kết quả trên Source2Deploy](07-self-build-results.md) | 0–6 | Hoàn thành | Xác minh 10/10 digest và kiểm thử hồi quy toàn luồng |
| [7.1](#step-7-1) | [Bảo vệ đầu vào và khôi phục worker](07.1-build-hardening.md) | 7 | Hoàn thành | Khôi phục job sau khi worker dừng, tránh ghi nhận kết quả trùng |
| [8](#step-8) | **Hạ tầng, cấu hình và dữ liệu** | 7 | Hoàn thành trên sandbox | Tách tài nguyên và quyền theo service, project và môi trường |
| [8.1](#step-8-1) | [Chuẩn bị workload trên Docker](08.1-sandbox.md) | 7 | Hoàn thành trên sandbox | Giữ service nội bộ trong mạng riêng và tránh cấp trùng tài nguyên |
| [8.2](#step-8-2) | [Migration PostgreSQL theo service](08.2-sandbox-databases.md) | 8.1 | Hoàn thành trên sandbox | Chỉ áp dụng migration đã duyệt và chống chạy trùng |
| [8.3](#step-8-3) | [Xác minh image trước khi cấp hạ tầng](08.3-image-policy.md) | 7.1, 8.1 | Hoàn thành trên sandbox | Chặn image không đạt kiểm tra digest, chữ ký hoặc kết quả quét |
| [8.4](#step-8-4) | [Cluster Docker, Vault và kết nối runtime](08.4-sandbox-runtime.md) | 8.1–8.3 | Hoàn thành trên sandbox | Kiểm tra trên một Engine thật và mô phỏng hai node |
| [9](#step-9) | **Rollout, rollback và giám sát runtime** | 8 | Hoàn thành trên sandbox | Kiểm tra sức khỏe và phục hồi khi phát hành lỗi |
| [9.1](#step-9-1) | [Rollout lần đầu trên Docker](09.1-rollout.md) | 8 | Hoàn thành trên sandbox | Chờ readiness và thu hồi workload khi lỗi |
| [9.2](#step-9-2) | [Nâng cấp và phục hồi bản ổn định](09.2-rollout-upgrades.md) | 9.1 | Hoàn thành trên sandbox | Chuyển ingress và đưa traffic về bản trước khi cần |
| [9.3](#step-9-3) | [Giám sát runtime theo nhóm và service](09.3-runtime-monitoring.md) | 9.2 | Hoàn thành trên sandbox | Đọc log, số liệu, lịch sử digest và cảnh báo |
| [9.4](#step-9-4) | [Hủy rollout và thử lại rollback](09.4-rollout-controls.md) | 9.1–9.3 | Hoàn thành trên sandbox | Hủy khi đang chuyển ingress và thử lại đúng revision lỗi |
| [10](#step-10) | **Mở rộng sau nghiệm thu** | Theo từng mục | Hoàn thành | Đã hoàn thành 10.1–10.5 với bộ kiểm thử riêng từng tính năng |
| [10.1](#step-10-1) | [Build theo thay đổi](10-incremental-builds.md) | 7 | Hoàn thành cho nhóm chỉ build | Chỉ build lại service bị ảnh hưởng, build toàn bộ khi thiếu bằng chứng |
| [10.2](#step-10-2) | [Nhận diện dự án .NET và Go](10.2-dotnet-go-discovery.md) | 3 | Hoàn thành | Phân biệt ứng dụng, worker, thư viện, solution/workspace và test |
| [10.3](#step-10-3) | [Nhiều repository trong một nhóm](10.3-polyrepo.md) | 7 | Hoàn thành | Chốt nhiều snapshot theo từng commit vào một manifest, quản lý quyền theo repo và không trộn snapshot cũ khi một repo lỗi |
| [10.4](#step-10-4) | [Tích hợp Harbor](10.4-harbor-registry.md) | 7 | Hoàn thành (kiểm thử mô phỏng giao thức) | Xác minh robot auth, Bearer token refresh, digest và quy tắc giữ tag phục vụ rollback |
| [10.5](#step-10-5) | [Phát hành một phần](10.5-partial-releases.md) | 9 | Hoàn thành | Chỉ phát hành service độc lập đủ điều kiện, chặn các service phụ thuộc bị lỗi và hiển thị `PARTIALLY_FAILED` |

<a id="step-0"></a>
## Bước 0 — Chốt bộ mẫu và kết quả ban đầu

- [x] Chạy hồi quy nhanh trên `6e4b4f8` ngày 22/12/2026 theo lệnh ở cuối tài liệu. Cả 21 test đều đạt, không có test bỏ qua. Gồm 7 test analyzer, 9 workflow và 5 recipe. Giữ [test báo lỗi khi có nhiều root](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/ProjectAnalysisEngineTest.java#L151) cho chế độ cũ.
- [x] Tạo [mẫu nhỏ](../../analyzer-service/src/test/resources/monorepo) gồm POM tổng hợp, `api`, `worker`, thư viện `common`, module test và Compose. Kiểm tra Dockerfile lỗi, worker khởi động chậm và thư mục chưa đủ bằng chứng.
- [x] Xuất mã sạch từ `ba92ab6`. [Test mẫu lớn](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/Source2DeployBaselineIT.java) khai báo độc lập 10 service và 3 thư viện, đối chiếu [POM](../../pom.xml#L30), [Compose](../../docker-compose.yml#L115) và [.dockerignore](../../.dockerignore).
- [x] Build đối chứng `build-service` với hai context, tái hiện lỗi Maven của `source-service`, sửa riêng [Dockerfile](../../source-service/Dockerfile) trong `b011408`. Build trực tiếp thành công 10/10 Dockerfile. Xem [kết quả và lệnh chạy lại](00-baseline.md). Nghiệm thu qua scheduler và registry ở bước 7.

**Đạt khi** test phân biệt được ba lỗi độc lập gồm nhận nhầm thư viện, chọn sai context và lỗi vốn có của Dockerfile. Ghi riêng lỗi tải base image hay Maven dependency nếu môi trường thiếu kết nối.

<a id="step-1"></a>
## Bước 1 — Chốt hợp đồng dữ liệu và tương thích

- [x] Trong [shared/event-contracts](../../shared/event-contracts/src/main/java/com/source2deploy/event), giữ nguyên [BuildPlanDto v1](../../shared/event-contracts/src/main/java/com/source2deploy/event/analysis/BuildPlanDto.java). Bổ sung DTO cho manifest, service và bằng chứng.
- [x] Tách `ManifestProposedEvent.draft` và `ApprovedRelease.manifest` thành hai cấu trúc bất biến. Phân biệt phiên bản schema với phiên bản nội dung. Lưu DB và kiểm tra quyền ở bước 4.
- [x] Định nghĩa `ManifestAnalysisRequestedEvent`, `ManifestProposedEvent` và `ManifestAnalysisFailedEvent` trên topic riêng. Kiểm tra đường ghi outbox và trường hợp gửi nhầm vào consumer cũ.
- [x] Bổ sung `BuildGroupRef` cho [BuildRequestedEvent](../../shared/event-contracts/src/main/java/com/source2deploy/event/build/BuildRequestedEvent.java), lệnh hủy, kết quả và audit. Đọc được bản tin cũ và giữ cấu trúc JSON khi thiếu group. Chưa kích hoạt gửi lệnh build nhóm.

Xem [ví dụ JSON, quy tắc kiểm tra và kết quả test](01-contracts.md).

| Phạm vi | Trường hoặc quy tắc |
| --- | --- |
| Manifest | `schemaVersion`, `manifestVersion`, `projectId`, `sourceSnapshotId`, commit đã resolve, checksum, kích thước, danh sách service |
| Service | `serviceKey` ổn định và duy nhất trong project, loại, `buildPlan`, module nguồn, `buildDependsOn`, `readyAfter`, cổng, visibility, readiness, tham chiếu cấu hình |
| Đề xuất từ analyzer | Đường dẫn bằng chứng, nguồn phát hiện, độ tin cậy, cảnh báo và trường cần người dùng xác nhận |
| Lần phát hành | `releaseGroupId`, phiên bản manifest, môi trường, danh sách đã chọn, `failurePolicy`, `maxParallelBuilds` |
| Job | ID nhóm, `serviceKey`, `deploymentId` con, `stageExecutionId`, `buildJobId`, snapshot, deadline. Mỗi kết quả phải đối chiếu đúng lần chạy |

**Test và tiêu chí đạt** · Đọc lại JSON cũ, round-trip manifest hai service, từ chối schema lạ, khóa service trùng, plan trỏ khác snapshot, cổng sai và secret thô. Bản tin mới gửi nhầm đường cũ không được tạo job.

<a id="step-2"></a>
## Bước 2 — Phân loại thành phần trong analyzer

- [x] Tách thao tác phát hiện nhiều thành phần khỏi thao tác chọn một root trong [ProjectAnalysisEngine](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/ProjectAnalysisEngine.java). Dùng một lần quét cho mỗi snapshot. Không thực thi script trong repo khi phân tích.
- [x] Phân loại POM tổng hợp, ứng dụng, worker, thư viện, test, migration, công cụ và `UNKNOWN`. Kiểm tra entry point, plugin đóng gói, Dockerfile, lệnh khởi động và thông tin module. Có manifest và thư mục source đơn thuần chưa đủ để tự chọn service.
- [x] Trả lý do cho từng kết luận. Khi tín hiệu mâu thuẫn, giữ ứng viên để người dùng xác nhận. Không tự build library, test hay thư mục chưa rõ. Giữ detector Java, Node, Python và Dockerfile độc lập.

**Test và tiêu chí đạt** · Mẫu nhỏ có đúng hai ứng dụng. Mẫu lớn có đúng mười root `*-service` ở cấp đầu, ba thư viện `shared/event-contracts`, `shared/resource-security`, `shared/service-base` và không có job cho POM gốc. Kiểm tra thêm repo rỗng, Dockerfile đơn, Node + Python, chọn root sai và chế độ cũ vẫn trả `AMBIGUOUS_PROJECT`.

Xem [quy tắc phân loại, ví dụ và kết quả kiểm tra](02-discovery.md).

<a id="step-3"></a>
## Bước 3 — Xác định Docker context và hai loại phụ thuộc

- [x] Giải quyết độc lập `appRoot`, `buildContext` và `dockerfilePath`. Ưu tiên cấu hình đã xác nhận, sau đó Compose tĩnh, rồi quy tắc theo stack. Resolve đường dẫn tương đối theo file cấu hình trước khi chuẩn hóa về gốc snapshot. Yêu cầu xác nhận khi Compose cần biến chưa biết hoặc có nhiều lựa chọn.
- [x] Với Maven nhiều module, tìm POM cha, module được tham chiếu và lệnh `-pl … -am`. Chọn context đủ chứa các source cần dùng. Kiểm tra file tồn tại, đường dẫn vượt snapshot, symlink và phạm vi gửi cho builder. Không tự mở rộng context tới toàn repo khi thiếu bằng chứng.
- [x] Lưu `sourceModules` riêng. Chỉ tạo cạnh `buildDependsOn` khi job sau cần artifact của job trước có cách chuyển giao rõ ràng. Nếu chưa hỗ trợ loại artifact đó, báo lỗi trước khi lập lịch.
- [x] Lưu `readyAfter` riêng với thông tin liên lạc, database, cache, broker và API ngoài. Ghi nguồn bằng chứng và cho phép người dùng chỉnh. Từ chối cạnh bắt buộc không có đích hoặc chu trình chờ bắt buộc, trả đường đi tạo vòng. Hai service gọi nhau qua HTTP vẫn có thể khởi động độc lập.

**Test và tiêu chí đạt** · Cả 10 plan có sẵn Dockerfile đều khớp Compose. Riêng `build-service` phải cho ra bộ `build-service`, `.`, `build-service/Dockerfile`, `8084`. Thử context cục bộ, Compose lồng thư mục, thiếu file, đường dẫn thoát root, dependency ngoài, chu trình và hai ứng dụng cùng dùng `common` có thể build song song.

Xem [cách chọn context, tạo manifest và kiểm tra dependency](03-build-context.md).

<a id="step-4"></a>
## Bước 4 — Tạo nhóm, duyệt manifest và lưu deployment con

- [x] Trong `deployment-service`, thêm migration Flyway cho `release_groups`, `release_manifests` và liên kết nhóm với `deployments`. Giữ trường mới nullable cho dữ liệu cũ. Đặt unique theo nhóm và phiên bản manifest, theo nhóm và service cho deployment con. Lưu lịch sử các lần chạy job riêng.
- [x] Tạo một bản ghi điều phối cho giai đoạn source và analysis của nhóm. Sử dụng ID deployment điều phối cho các contract hiện có yêu cầu `deploymentId`. Tách nhánh xử lý kết quả source của nhóm để chỉ phát một lệnh phân tích manifest. Không cho bản ghi điều phối bước vào nhánh build đơn.
- [x] Lấy source một lần qua `source-service`. Giữ snapshot cho tới khi hết thời hạn retry của nhóm. Deployment con bắt đầu từ plan đã duyệt, sử dụng lại commit, vị trí object, checksum và kích thước của nhóm.
- [x] Thêm API qua gateway, kiểm tra quyền theo project và môi trường. Dùng các thao tác dưới đây. Trả cùng kết quả cho yêu cầu trùng khóa và cùng nội dung. Từ chối cùng khóa với nội dung khác.

| API | Hành vi |
| --- | --- |
| `POST /api/v1/release-groups` | Tạo nhóm, trả 202 và ID. Sau khi phân tích, dừng ở `AWAITING_APPROVAL` |
| `GET /api/v1/release-groups/{id}` | Trả bản nháp hoặc manifest đã duyệt, cảnh báo, kết quả và lý do chặn theo service |
| `POST /api/v1/release-groups/{id}/approve` | Nhận phiên bản, tập service, override và chính sách. Kiểm tra lại đường dẫn, quyền và quan hệ bắt buộc. Từ chối bản cũ với 409 |
| `POST /api/v1/release-groups/{id}/cancel` | Ngăn phát job mới và gửi hủy các job đang chạy |
| `POST /api/v1/release-groups/{id}/services/{key}/retry` | Đưa service đủ điều kiện về PENDING trên cùng bản đã duyệt |

- [x] Trong một transaction, khóa phiên bản nhóm, lưu manifest bất biến, tạo một deployment con cho mỗi service đã chọn và ghi outbox. Chặn lựa chọn thiếu phụ thuộc bắt buộc chưa được đáp ứng. Thay đổi source hoặc kế hoạch sau duyệt phải tạo lần phát hành mới.

**Test và tiêu chí đạt** · Migration chạy được trên DB trống và DB có deployment cũ. Hai yêu cầu duyệt đồng thời cho cùng bản chỉ tạo một tập con. Chọn hai trong mười service có một snapshot, hai deployment con, không phát job trước duyệt. Thử sai chủ sở hữu, bản cũ, snapshot hết hạn, hủy trước duyệt và khởi động lại sau khi commit nhưng chưa phát Kafka.

Xem [API, quyền, giao dịch và kiểm tra tích hợp](04-release-groups.md). Scheduler xử lý nhóm đã duyệt khi có cấu hình cho phép chạy fixture local.

<a id="step-5"></a>
## Bước 5 — Lập lịch và build từng service

- [x] Đặt scheduler trong `deployment-service`. Khóa nhóm khi chọn job, tính số slot còn trống sau khi trừ cả job đã phát và đang chạy. Chỉ phát các job đã có đủ đầu vào. Đặt giới hạn dương theo nhóm và trần theo tài nguyên worker. Ghi trạng thái và outbox cùng transaction.
- [x] Dùng lại [BuildQueue](../../build-service/src/main/java/com/source2deploy/buildservice/infrastructure/persistence/BuildQueue.java) và [BuildWorker](../../build-service/src/main/java/com/source2deploy/buildservice/application/service/BuildWorker.java). Mỗi job có workspace riêng, cùng đọc snapshot bất biến. Kiểm tra lease, heartbeat, checksum và deadline trước các thao tác tốn tài nguyên.
- [x] Kiểm tra Dockerfile có sẵn với context khác app root. Với cấu hình tự sinh chưa hỗ trợ layout, từ chối sớm kèm hướng dẫn cung cấp Dockerfile. Chỉ mở rộng template khi có test tạo image và gọi được ứng dụng.
- [x] Đặt repository theo `<prefix>/<projectId>/<serviceKey>`, tag theo commit và job. Kiểm tra tên sau chuẩn hóa để tránh xung đột. Xác minh digest sau push, lưu cùng job và phiên bản manifest. Chỉ dùng kết quả build chính để chuyển bước. `ImagePushedEvent` phục vụ audit.
- [x] Trong giai đoạn local chỉ dùng fixture đã kiểm soát. Không cấp Docker socket, secret runtime hoặc quyền deploy cho mã trong build.
- [ ] Điều kiện trước khi nhận source chưa tin cậy ngoài phạm vi local gồm cô lập builder, giới hạn CPU, RAM, disk, thời gian và egress.

**Test và tiêu chí đạt** · Với ba job độc lập và giới hạn hai, chỉ phát hai job đầu. Một job xong mới mở slot tiếp theo. Thử hai scheduler tranh slot, worker mất lease, checksum sai, timeout, push xong mất kết nối, tag xung đột, digest không khớp và đường dẫn ngoài snapshot. Không có job nào ghi đè kết quả service khác.

Xem [cấu hình, thuật toán cấp slot và kiểm tra digest](05-group-builds.md). Mặc định nhóm dừng tại kết quả build. [Bước 6](06-group-results.md) bổ sung inbox, tổng hợp chi tiết, giám sát và điều kiện gửi lệnh hạ tầng.

<a id="step-6"></a>
## Bước 6 — Tổng hợp kết quả, xử lý lỗi và hủy

- [x] Tách bước `BUILD_SUCCEEDED` của deployment con khỏi [nhánh cấp hạ tầng ngay lập tức](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/DeploymentWorkflowService.java#L170). Chỉ nhóm được phát lệnh chuẩn bị hạ tầng chung sau khi kiểm tra chính sách. Giữ nguyên luồng cũ cho deployment độc lập.
- [x] Dùng inbox loại sự kiện trùng. Đối chiếu ID nhóm, deployment, stage và job đang hoạt động. Cập nhật kết quả con, tổng hợp nhóm, giải phóng slot và ghi outbox trong cùng transaction. Dùng ràng buộc duy nhất theo nhóm và lần chuyển bước để tránh cấp hạ tầng hai lần.
- [x] Phân biệt retry tự động của worker trong cùng job với retry do người dùng yêu cầu sau khi job đã kết thúc. Lần chạy thủ công cấp stage và job mới, giữ lịch sử cũ. Không build lại service đã thành công nếu manifest và digest vẫn hợp lệ.
- [x] Thêm ID nhóm, service và lần chạy vào log của `monitoring-service`. Hiển thị số lượng từng trạng thái và service đang chặn nhóm. Lọc thông tin nhạy cảm ở cả log và event.

| Tình huống cần test | Kết quả bắt buộc với chính sách mặc định |
| --- | --- |
| A thành công trước B | A giữ digest, nhóm còn `BUILDING`, 0 lệnh hạ tầng |
| A và B cùng thành công | Nhóm `BUILD_SUCCEEDED`, tối đa một lệnh chuẩn bị hạ tầng chung khi bật rollout |
| A lỗi, B phụ thuộc build vào A, C độc lập | A `FAILED`, B `BLOCKED` có lý do, C có thể hoàn tất. Nhóm `BUILD_FAILED` sau khi hết job khả thi, 0 lệnh hạ tầng |
| Retry A thành công | Mở lại B khi đủ điều kiện, giữ digest C, bỏ qua kết quả muộn của A cũ |
| Bản tin lặp, sai job hoặc kết quả cũ sau timeout | Không đếm đôi, không phục hồi nhầm job, không phát thêm lệnh |
| Hủy trong khi có cả job đợi và đang chạy | Ngừng cấp slot, gửi hủy đúng bộ job/deployment/stage, chờ xác nhận hoặc deadline. Image đã push có thể còn trong registry |
| Restart sau khi job cuối hoàn tất | Khôi phục từ DB và outbox, không chạy lại service đã xong |

Xem [luồng kết quả, retry, giám sát và điều kiện phát lệnh chung](06-group-results.md). Bài tích hợp kiểm tra truyền tham chiếu image theo digest cho Dockerfile có sẵn. Các loại artifact khác vẫn bị chặn.

**Đạt khi** các trường hợp trên có test riêng, kể cả hai kết quả cuối đến đồng thời. Chế độ chỉ kiểm tra build luôn dừng tại kết quả build, không cấp tài nguyên.

<a id="step-7"></a>
## Bước 7 — Chạy tích hợp từ API đến registry

Đã kiểm tra [các nhóm mẫu, HTTP và khôi phục worker](07-pipeline-validation.md). [Kết quả trên Source2Deploy](07-self-build-results.md) gồm một snapshot, 10 job, 10 digest được đối chiếu và 0 lệnh cấp hạ tầng.

- [x] Mở rộng [PipelineSource](../../source-service/src/test/java/com/source2deploy/fixtures/PipelineSource.java) và [BuildPipelineIT](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPipelineIT.java). Chỉ thay phần lấy Git cho bộ mẫu. Dùng PostgreSQL, Kafka, MinIO, BuildKit và registry tạm. Chạy lại các ca cũ trước khi thêm luồng nhóm.
- [x] Chạy mẫu hai service với hai worker. Gọi API tạo nhóm, duyệt, gửi lặp cùng khóa, kiểm tra số snapshot, plan, job, kết quả, log và số lệnh hạ tầng. Lấy lại image theo digest từ registry, chạy từng image và kiểm tra HTTP hoặc tín hiệu hoạt động của worker.
- [x] Lặp lại với một Dockerfile lỗi, một job bị hủy, retry thủ công, Kafka gửi lặp, deadline hết và worker restart. Đối chiếu từng ca với bảng bước 6. Xác nhận không lộ secret trong log, event, build context và image.
- [x] Chạy mẫu lớn ở chế độ chỉ build trên commit đã qua bước 0. Lưu bảng `serviceKey → appRoot → context → jobId → digest → trạng thái` cùng commit, manifest version, số lần thử và thời gian. Ghi rõ nếu có service chưa build được.

**Đạt khi** bản chạy thành công có 1 snapshot, 10 service, 3 thư viện, 10 plan, 10 job ban đầu và 10 kết quả digest đã xác minh. Không yêu cầu các digest khác nhau nếu nội dung image giống nhau. Hồi quy luồng một ứng dụng vẫn đạt. Không dùng digest mô phỏng để nghiệm thu.

<a id="step-7-1"></a>
## Bước 7.1 — Bảo vệ build và khôi phục worker

Xem [phạm vi cách ly, giới hạn và lệnh chạy kiểm thử](07.1-build-hardening.md).

- [x] Lọc file trước khi tạo context, kiểm tra fixture không có `.dockerignore` và phát hiện header private key trong file đổi tên.
- [x] Thêm builder offline rootless dùng riêng cho mỗi job. Giới hạn CPU, RAM, PID, ghi file tạm và tắt mạng. Giữ builder có mạng cho nguồn đã duyệt.
- [x] Kiểm tra dừng worker sau khi lưu ý định push, sau khi registry xác nhận tag và sau khi DB commit trước Kafka.
- [x] Cho nhiều worker tranh lease đã hết hạn và kiểm tra token cũ.
- [x] Kiểm tra timeout tự nhiên, quét cấu hình và layer của image mẫu, tách helper kiểm thử.

<a id="step-8"></a>
## Bước 8 — Chuẩn bị hạ tầng và dữ liệu trên môi trường thử

- [x] <a id="step-8-1"></a>[Bước 8.1](08.1-sandbox.md) — `infrastructure-service` quản lý network, DNS nội bộ và load balancer theo project và môi trường trên một Docker Engine dành riêng cho thử nghiệm. Tách workload, cổng, tài nguyên, quyền và health check theo service. Chỉ mở ingress công khai cho service được khai báo. Đối chiếu trạng thái thực khi lệnh được gửi lại.
- [x] Tách cấu hình build và runtime theo service, môi trường. Dùng secret reference có phiên bản, cấp quyền đọc lúc chạy. Lập kế hoạch chuyển dữ liệu cũ trong `deployment_env_vars` sang kho secret, xác minh đọc lại trước khi loại bỏ giá trị cũ.
- [x] <a id="step-8-2"></a>[Bước 8.2](08.2-sandbox-databases.md) khai báo chủ sở hữu database, quyền runtime và phiên bản schema cho từng service trên PostgreSQL thử nghiệm. Khóa chống chạy trùng, kiểm tra phê duyệt, chỉ tạo bảng và thêm cột nullable để giữ khả năng rollback. Hoãn thao tác xóa dữ liệu tới sau thời hạn rollback.
- [x] <a id="step-8-3"></a>[Bước 8.3](08.3-image-policy.md) kiểm tra hạn mức và cô lập builder, quyền registry theo project trên Zot thử nghiệm, quét image bằng Trivy, SBOM, provenance, chữ ký và thời gian giữ digest đang chạy hoặc còn dùng để rollback. Chặn phát hành nếu kiểm tra bắt buộc thất bại.
- [x] <a id="step-8-4"></a>[Bước 8.4](08.4-sandbox-runtime.md) quản lý cluster Docker thử nghiệm theo project và môi trường, cấp phát theo hạn mức từng node, tích hợp Vault KV v2, đọc lại phiên bản đã chuyển và kiểm tra PostgreSQL từ mạng runtime. Đã thử một Engine thật và mô phỏng hai node. Chưa cấp cluster cloud hay chuyển dữ liệu thật.

**Test và tiêu chí đạt** · Cấp lại cùng lệnh không nhân đôi tài nguyên. Service nội bộ truy cập được qua DNS trong mạng, bị chặn từ ngoài. Thử secret sai môi trường, migration lỗi, thiếu quyền registry, image bị từ chối và dọn tài nguyên riêng mà vẫn giữ hạ tầng dùng chung.

<a id="step-9"></a>
## Bước 9 — Rollout, rollback và quan sát runtime

- [x] <a id="step-9-1"></a>[9.1 — Lần phát hành đầu tiên](09.1-rollout.md). Triển khai theo digest trên sandbox có bật cờ cho project và môi trường. Chờ điều kiện khởi chạy, readiness và deadline. Lưu riêng trạng thái build, rollout và health. Tắt nhận nhóm mới vẫn cho nhóm đang chạy hoàn tất. Khi lỗi, thu hồi workload theo thứ tự ngược, xác nhận kết quả trước khi báo `ROLLED_BACK` hoặc `ROLLBACK_FAILED`. Giữ dữ liệu và migration.
- [x] <a id="step-9-2"></a>[9.2 — Nâng cấp và phục hồi trên cùng Engine](09.2-rollout-upgrades.md). Lưu digest bản ổn định, cấp mạng riêng cho bản mới, chuyển HAProxy và kiểm tra đường truy cập. Khi lỗi, đưa traffic về bản cũ đã xác minh, dọn bản mới theo thứ tự ngược. Thử mất node và thiếu workload bằng mô phỏng, kiểm tra chuyển phiên bản và rollback trên Docker thật.
- [x] <a id="step-9-3"></a>[9.3 — Giám sát runtime](09.3-runtime-monitoring.md). Đọc log đã phân loại, CPU, RAM, số lần restart, độ trễ và tỷ lệ lỗi theo nhóm hoặc service. Theo dõi các digest đã thử, bản ổn định trước đó và kết quả chuyển phiên bản. Phát cảnh báo qua Kafka khi rollout quá hạn hoặc rollback thất bại.
- [x] <a id="step-9-4"></a>[9.4 — Hủy rollout và thử lại rollback](09.4-rollout-controls.md). Hủy khi đang khởi chạy hoặc chuyển ingress. Thử lại theo đúng revision lỗi sau khi xử lý nguyên nhân. Kiểm tra sự kiện cũ, tắt bật theo project, xác nhận đến trễ và lịch sử qua nhiều phiên bản.

**Test và tiêu chí đạt** · Một service lên chậm phải giữ service phụ thuộc ở trạng thái chờ. Thử workload chạy nhưng readiness lỗi, timeout, rollback thành công, rollback lỗi và truy cập endpoint qua ingress thật. Ghi bằng chứng từ môi trường thử riêng với kết quả mô phỏng.

<a id="step-10"></a>
## Bước 10 — Mở rộng sau khi có mốc nghiệm thu

| Bước | Phần việc | Phạm vi hoặc điều kiện bắt đầu | Kiểm thử bắt buộc |
|---|---|---|---|
| <a id="step-10-1"></a>10.1 | [Build theo thay đổi](10-incremental-builds.md) | Sau bước 7, đã hoàn thành cho nhóm chỉ build | Sửa thư viện chung, lan truyền qua image phụ thuộc, dùng lại digest còn tồn tại. Thiếu bằng chứng hoặc có rollout thì build toàn bộ tập đã chọn |
| <a id="step-10-2"></a>10.2 | [Nhận diện dự án .NET và Go](10.2-dotnet-go-discovery.md) | Sau bước 3, đã hoàn thành | Năm Web project, worker, thư viện và test trong solution có hoặc không có Dockerfile. Phân biệt Go executable với package và test |
| <a id="step-10-3"></a>10.3 | [Nhiều repository trong một nhóm](10.3-polyrepo.md) | Sau bước 7, đã hoàn thành | `project-service` quản lý nguồn và quyền riêng. Chốt nhiều snapshot theo từng commit vào một manifest. Một repo lỗi làm fail nguyên tử cả nhóm, không trộn snapshot cũ |
| <a id="step-10-4"></a>10.4 | [Tích hợp Harbor](10.4-harbor-registry.md) | Sau bước 7, đã hoàn thành (mô phỏng giao thức) | Xác thực robot account, đổi và làm mới Bearer token khi hết hạn, push/đọc lại digest, kiểm tra quy tắc immutability phục vụ rollback |
| <a id="step-10-5"></a>10.5 | [Phát hành một phần](10.5-partial-releases.md) | Sau bước 9, đã hoàn thành | Chỉ phát hành nhóm độc lập đủ điều kiện, chặn các service phụ thuộc bị lỗi (cả build và `readyAfter`), hiển thị `PARTIALLY_FAILED` và thử retry riêng |

## Lệnh kiểm thử từ gốc repository

Dùng JDK 21, Maven 3.9 và Docker có Buildx cho kiểm thử tích hợp. Nếu Maven chưa có trong PATH, thay `mvn` bằng đường dẫn tới Maven đã cài. Các lệnh dưới đây dùng tên suite hiện có. Bổ sung tên suite mới vào lệnh chọn lọc khi triển khai từng bước.

```powershell
# Bước 0 và hồi quy nhanh
mvn -B -ntp -pl analyzer-service,deployment-service,build-service -am test "-Dtest=ProjectAnalysisEngineTest,DeploymentWorkflowServiceTest,RecipeTest" "-Dsurefire.failIfNoSpecifiedTests=false"

# Sau thay đổi từng nhóm module (gồm cả các mở rộng Bước 10.1–10.5)
mvn -B -ntp -pl shared/event-contracts,analyzer-service -am test
mvn -B -ntp -pl project-service,deployment-service,build-service,monitoring-service -am test
mvn -B -ntp -pl infrastructure-service,deploy-service -am test

# Toàn reactor (14 module), sau đó chạy các bài tích hợp nặng (*IT) với JAR vừa đóng gói
mvn -B -ntp verify
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true"
mvn -B -ntp -pl deployment-service -am test "-Dtest=BuildImageLookupIT" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp -pl infrastructure-service -am test "-Dtest=EndToEndReleaseIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.e2e=true"
```

Kiểm tra báo cáo `target/surefire-reports` của từng module và log tại `build-service/target/workflow-logs`. Xác nhận từng suite dự kiến thực sự chạy, đặc biệt khi dùng bộ lọc `-Dtest`. Xem [điều kiện chạy tích hợp hiện tại](../build-service/README.md) để phân biệt phần dùng Testcontainers, Git giả lập và rollout mô phỏng.
