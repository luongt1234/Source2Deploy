# Runbook triển khai deployment-service

## 1. Mục tiêu và điểm bắt đầu

Một lần gọi `POST /api/v1/deployments` phải tạo được một pipeline có thể truy vết từ commit nguồn đến release. Qua API, người vận hành phải biết deployment đang đợi ai, stage nào lỗi, image nào đã được chọn và worker nào đã xác nhận kết quả. Khi Kafka giao lại sự kiện hoặc một container khởi động lại, pipeline phải tiếp tục từ dữ liệu đã commit.

Mốc đối chiếu là commit `7975837`, sau khi gộp registry vào build. Nhánh chuẩn bị cho PR đầu là `feat/deployment-workflow-state-machine`. Các mục dưới đây là kế hoạch triển khai. Nghiệm thu đầu tiên dùng worker mô phỏng của repo. Push ECR thật, rollout ECS thật, tích hợp LLM, promote và rollback là các đợt phát triển tiếp theo.

### Khảo sát trước khi sửa

Chạy từ thư mục gốc. Ghi lại nhánh, SHA, thay đổi có sẵn và kết quả test ban đầu. Nếu agent tiếp nhận ở commit mới hơn, đối chiếu phần đã có và bắt đầu từ tiêu chí nghiệm thu còn thiếu.

```powershell
git status --short --branch
git log -1 --oneline
rg --files deployment-service shared/event-contracts
rg -n '@KafkaListener|DomainEvent.of|kafkaTemplate.send' deployment-service source-service analyzer-service build-service infrastructure-service deploy-service
docker compose config -q
mvn -B -pl deployment-service -am test
```

Repo dùng Java 21 và Maven. Trên máy Windows của dự án, nếu `mvn` chưa nằm trong PATH, có thể dùng `C:/tools/apache-maven-3.9.9/bin/mvn.cmd`. Docker cần chạy khi thực thi các test PostgreSQL/Kafka bằng Testcontainers.

| Đọc trước | Điều cần xác nhận tại baseline |
|---|---|
| [Deployment](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/domain/model/Deployment.java) và [schema V1](../../deployment-service/src/main/resources/db/migration/V1__init_deployments.sql) | Aggregate hiện thêm stage khi chuyển bước. Kiểm tra cách đóng stage, ánh xạ JPA, version và thứ tự trả về sau khi đọc lại DB. |
| [Application service](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/application/service/DeploymentApplicationService.java) và [Kafka consumer](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/infrastructure/messaging/consumer/DeploymentChoreographyConsumer.java) | Create lưu DB rồi publish. Consumer xử lý hai kết quả thành công, tự chọn cấu hình build và môi trường. |
| [Publisher phía source](../../source-service/src/main/java/com/source2deploy/sourceservice/infrastructure/messaging/producer/KafkaSourceEventPublisher.java) và [consumer phía analyzer](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/infrastructure/messaging/consumer/DeploymentStartedConsumer.java) | Fetch hiện có lối vào REST. Kết quả fetch dùng snapshot làm aggregate và thiếu deployment ID. Analyzer tự chạy từ sự kiện bắt đầu deployment. |
| [BuildCompletedEvent](../../shared/event-contracts/src/main/java/com/source2deploy/event/build/BuildCompletedEvent.java) và [consumer phía deploy](../../deploy-service/src/main/java/com/source2deploy/deployservice/infrastructure/messaging/consumer/InfrastructureReadyConsumer.java) | Build đã trả digest. Release đang tự bắt đầu khi infra sẵn sàng và dùng image cố định. |
| [DeploymentController](../../deployment-service/src/main/java/com/source2deploy/deploymentservice/presentation/controller/DeploymentController.java) và [quyền API](../../shared/resource-security/src/main/java/com/source2deploy/security/ApiPermissions.java) | Ghi nhận bốn endpoint, mã HTTP, payload và quyền hiện hữu để chạy test tương thích sau thay đổi. |

## 2. Quy trình nghiệp vụ đích

Quyền ghi trạng thái tổng thuộc `deployment-service`. Worker quản lý job của mình và trả kết quả. Khi một stage thành công, orchestrator lưu output, đóng stage và tạo lệnh cho bước tiếp theo. Cột tên lệnh bên dưới mô tả contract đích. Đối chiếu record hiện hữu trước khi thêm record mới.

| Khi deployment đang ở | Lệnh và worker | Dữ liệu phải lưu trước khi chuyển bước |
|---|---|---|
| `FETCHING_SOURCE` | Yêu cầu source lấy snapshot từ repo, branch và commit tùy chọn | Snapshot ID, commit đã resolve, tham chiếu storage mà worker tiếp theo đọc được |
| `ANALYZING` | Yêu cầu analyzer đọc đúng snapshot | Analysis job ID, snapshot tương ứng, build tool, Dockerfile hoặc tham chiếu cấu hình build, port |
| `BUILDING` | Gửi `BuildRequestedEvent` với build job ID ổn định và kết quả phân tích đã chọn | Build job ID, repository image đầy đủ, tag và digest từ `BuildCompletedEvent`. Build bao gồm publish image |
| `PROVISIONING_INFRA` | Gửi `InfrastructureRequestedEvent` với môi trường từ yêu cầu deploy và port đã chọn | Môi trường đích, cluster ARN, target group ARN, địa chỉ truy cập và dữ liệu cần cho rollout |
| `DEPLOYING` | Phát `ApplicationDeployRequestedEvent` chứa artifact và thông tin đích. Deploy worker trả kết quả release | Release ID, trạng thái, live URL hoặc nguyên nhân thất bại |
| `COMPLETED`, `FAILED`, `CANCELLED` | Đóng stage còn mở và kết thúc pipeline | Thời điểm kết thúc và kết quả cuối. Các sự kiện muộn không được phát lệnh mới |

**Quy tắc chuyển trạng thái**

- Dùng `deploymentId` để tìm pipeline, `stageExecutionId` để tìm đúng lần chạy stage, `eventId` để nhận diện một message và `commandId` để worker tái sử dụng kết quả khi nhận lại lệnh. Giữ nguyên các ID tương ứng qua retry giao nhận. Một lần chạy lại nghiệp vụ tạo execution ID mới.
- Trong luồng tuần tự, mỗi deployment có tối đa một stage đang chạy. Đóng đúng stage, ghi `completedAt` rồi mới mở bước tiếp theo trong cùng transaction. Timeline trả về ổn định theo thứ tự stage và lần thử.
- Kết quả lỗi của worker kết thúc đúng stage và ghi mã lỗi cùng mô tả an toàn cho người dùng. Lỗi tạm thời của broker/DB được retry ở tầng giao nhận. Ghi nhận event sai thứ tự để chẩn đoán. Với kết quả hợp lệ nhưng đến sớm, cần retry có giới hạn hoặc lưu chờ xử lý, tránh xác nhận rồi mất kết quả.
- `BuildCompletedEvent` là tín hiệu duy nhất cho orchestrator đi tiếp sau build. `ImagePushedEvent` vẫn có thể đến trước, sau hoặc lặp lại. Digest `simulated:…` chỉ hợp lệ cho worker mô phỏng. Đường triển khai thật phải có repository và manifest digest thực.
- Duy trì phân biệt giữa môi trường, deployment và release. Hai deployment cùng project phải có thể dùng hai commit hoặc môi trường khác nhau. Thông tin release cho biết phiên bản nào đã rollout. Một lần build lỗi vẫn phải giữ được thông tin về release trước đó đang phục vụ.

## 3. Thứ tự triển khai và cách tự kiểm tra

### PR 1 — Domain, schema và timeline

**Đích giao.** Aggregate cưỡng chế đúng thứ tự stage; dữ liệu cũ vẫn đọc được. PR này có thể merge trước các consumer mới. Chỉ bật luồng bắt đầu bằng fetch sau khi worker ở PR 3 sẵn sàng.

1. Mở rộng `DeploymentStatus`, `DeploymentStage` và `Deployment`. Tập trung thao tác mở stage, nhận success/failure và đóng deployment trong domain. Truyền thời gian từ clock hoặc tham số để test được timeout và timestamp.
2. Tạo migration Flyway tiếp sau V1 trong `deployment-service/src/main/resources/db/migration`. Bổ sung dữ liệu môi trường, snapshot/commit, analysis, build/artifact và release theo bảng trên. Stage cần thứ tự, lần thử và ID thực thi. Có thể tái sử dụng UUID hiện tại của stage nếu mỗi lần thử tạo một row mới.
3. Cập nhật JPA entity, persistence adapter, DTO và response cùng nhau. Giữ các field cũ; metadata lịch sử còn thiếu có thể trả null. Với trạng thái cũ như `PUSHING_IMAGE`, giữ khả năng đọc. Nếu bổ sung ràng buộc duy nhất cho stage đang chạy, kiểm tra trước các row V1 có nhiều stage mở; chỉ áp dụng sau khi có cách xử lý dữ liệu cũ.
4. Kiểm tra xung đột cập nhật qua trường version. Sau xung đột, đọc lại aggregate rồi đánh giá lại điều kiện chuyển bước.

**Agent tự kiểm tra**

- [ ] Unit test happy path đầy đủ, bỏ bước, xử lý lại cùng kết quả, kết quả của lần thử cũ, lỗi stage và event đến sau terminal.
- [ ] Integration test PostgreSQL bắt đầu từ schema V1 có dữ liệu, chạy migration mới, đọc deployment và stage cũ bằng API/repository.
- [ ] Lưu, đọc lại từ DB và kiểm tra thứ tự stage, digest, thời điểm đóng. Test hiện tại cho phép gọi `complete()` từ bước build cần cập nhật để kiểm chứng quy tắc mới.

### PR 2 — Inbox, outbox và xử lý đồng thời

**Đích giao.** Mỗi lần chuyển bước đã commit đều có lệnh kế tiếp có thể gửi lại sau restart.

1. Thêm inbox có khóa duy nhất theo consumer và event ID; outbox chứa command/event ID ổn định, topic, partition key, payload, thời điểm tạo, trạng thái gửi và lịch retry.
2. Tách quyết định chuyển bước ra khỏi `DeploymentChoreographyConsumer`. Listener giải mã payload, xác thực trường cần thiết và gọi application use case. Cùng một transaction PostgreSQL thực hiện ghi inbox, kiểm tra execution, cập nhật deployment/stage và ghi outbox. Exception phải rollback toàn bộ.
3. Publisher nhận từng nhóm row pending, có cơ chế claim/lease để nhiều replica cùng chạy. Đánh dấu đã gửi sau khi broker xác nhận. Nếu chết sau ack và trước khi cập nhật DB, lần gửi lại dùng cùng ID. Mỗi worker kiểm tra command ID trước khi tạo tác dụng phụ, đặc biệt ở build và release.
4. Key Kafka dùng deployment ID cho luồng điều phối. Cấu hình retry có giới hạn và dead-letter cho payload không thể xử lý. Theo dõi tuổi của outbox cũ nhất, số lần retry và command/event ID trong log để truy nguyên.

**Agent tự kiểm tra**

- [ ] Kafka tạm dừng khi tạo deployment: bản ghi và outbox cùng tồn tại; khi Kafka trở lại, worker nhận lệnh.
- [ ] Tiến trình chết sau khi DB commit trước khi ack Kafka: redelivery không thêm stage hay phát sinh một lệnh nghiệp vụ mới.
- [ ] Mô phỏng publisher chết sau broker ack. Worker nhận lại cùng command ID và chỉ tạo một job/release.
- [ ] Cho hai handler tranh cùng deployment và gửi hai event ID khác nhau cho cùng execution. Kiểm tra số row và số lệnh bằng truy vấn DB, ngoài việc kiểm tra HTTP.

### PR 3 — Nối source, analyzer và build

**Đích giao.** Một deployment theo đúng một snapshot đến hết build, kể cả khi có nhiều lần chạy trên cùng repo.

1. Trong `shared/event-contracts`, bổ sung contract yêu cầu fetch, kết quả source success/failure và yêu cầu phân tích. Tái sử dụng dữ liệu hiện có của source. Thêm deployment ID và execution ID cho các sự kiện thuộc pipeline. Fetch ad hoc qua REST vẫn có thể tồn tại độc lập.
2. Cho source worker nhận lệnh fetch và trả snapshot ID, commit, storage reference. Orchestrator ghi output rồi gửi lệnh phân tích. Cho analyzer đọc snapshot tương ứng và trả kết quả có ID. Chuyển trigger analyzer từ `DeploymentStartedEvent` sang lệnh mới khi cutover.
3. Sửa cả **producer lẫn consumer** của build request để dùng snapshot, build tool và Dockerfile thực tế. Build worker trả tham chiếu repository cùng digest. Orchestrator ghi artifact trước khi yêu cầu infra. Với contract cũ thiếu field, xác định cách nhận diện workflow cũ và kiểm thử tương thích.
4. Chỉ bật workflow fetch-first cho deployment mới sau khi cả ba worker đọc được contract. Trong giai đoạn chạy hai phiên bản, phân biệt bằng phiên bản workflow lưu trên deployment hoặc cơ chế cutover tương đương.

**Agent tự kiểm tra**

- [ ] Hai deployment cùng project, cùng branch, khác commit, nhận kết quả xen kẽ. Mỗi build dùng đúng snapshot của mình.
- [ ] Fixture analyzer trả Gradle, đường dẫn Dockerfile tùy chỉnh và port 9090. Kiểm tra payload mà build và infra **nhận**, bên cạnh dữ liệu orchestrator đã lưu.
- [ ] Fetch/analysis/build lỗi lần lượt. Mỗi lần chỉ có stage tương ứng chuyển FAILED và không có lệnh bước sau.
- [ ] Giao cả `ImagePushedEvent` và `BuildCompletedEvent`, rồi replay. Chỉ một yêu cầu infra được ghi cho stage đó.

### PR 4 — Nối infrastructure, release và kết quả cuối

**Đích giao.** Artifact đã lưu được rollout đến đúng môi trường; API phản ánh chính xác kết quả worker trả về.

1. Thêm môi trường vào input tạo deployment và quy định rõ default tương thích cho client cũ. Môi trường và port đi từ deployment context sang infra request. Lưu kết quả `InfrastructureReadyEvent` để có thể tiếp tục sau restart.
2. Mở rộng contract `ApplicationDeployRequestedEvent` theo nhu cầu consumer, gồm command/execution ID, deployment, artifact, môi trường, đích rollout và thông tin tạo live URL. Thay giá trị `app-image:latest` ở listener bằng artifact của build.
3. Deploy worker trả `ReleaseCompleted` hoặc `ReleaseFailed` trên `deploy.events` với release ID. Orchestrator xử lý kết quả và phát kết quả toàn pipeline trên `deployment.events`. Kiểm tra subscriber monitoring khi đổi producer.
4. Chuyển trigger theo workflow version hoặc drain các deployment cũ trước khi đổi. Trong mọi tình huống chỉ một trigger được phép tạo release cho từng execution. Khi nhiều deployment nhắm cùng ứng dụng và môi trường, quy định thứ tự rollout tại release worker để kết quả đến muộn không ghi đè release mới.

**Agent tự kiểm tra**

- [ ] Restart orchestrator giữa lúc nhận infra ready và phát lệnh release. Sau phục hồi, release worker tạo đúng một release logic và nhận đúng artifact.
- [ ] Infra fail không tạo release. Rollout fail đóng deployment FAILED. Rollout success lưu release ID, live URL và đóng toàn bộ stage.
- [ ] Deployment cũ đang chạy tại thời điểm cutover có đường đi đến terminal. Hai phiên bản worker không cùng tạo release cho một lệnh.

### PR 5 — API, hủy, timeout và vận hành

**Đích giao.** Người dùng tạo, quan sát và hủy deployment với hành vi nhất quán khi client retry hoặc worker chậm.

1. Giữ API create/detail/stages/cancel hiện có. Với create, hỗ trợ `Idempotency-Key` theo principal/project, lưu fingerprint của request và deployment ID cùng transaction. Cùng key và payload trả deployment cũ; cùng key nhưng payload khác trả `409`. Kiểm tra cả hai request đồng thời.
2. Kiểm tra quyền theo project cho create/read/stages/cancel. Đối chiếu gateway, shared permission và nguồn dữ liệu membership thực tế. Nếu hệ thống chỉ có scope cấp API, ghi rõ dependency về membership và chưa đánh dấu hoàn thành test truy cập chéo project.
3. Hủy trước khi lệnh được giao phải vô hiệu hóa lệnh pending một cách nguyên tử. Kiểm tra race giữa cancel và publisher đang claim. Khi lệnh đã giao, dùng `CANCEL_REQUESTED` nếu worker hỗ trợ dừng và chỉ chuyển `CANCELLED` sau xác nhận. Nếu rollout đã bắt đầu mà worker chưa thể dừng an toàn, trả `409`. Hủy lặp sau `CANCELLED` trả cùng kết quả.
4. Đặt deadline theo stage và cho tiến trình phục hồi kiểm tra các execution quá hạn. Với rollout có kết quả chưa rõ, tra cứu trạng thái worker theo command ID trước khi quyết định retry hay báo lỗi. Ghi timeout và kết quả đối soát vào timeline.
5. Rà soát `environmentVariables` hiện có trước khi lưu payload vào outbox. Biến nhạy cảm dùng secret reference; chỉ worker cần sử dụng mới resolve. Kiểm thử cả API response, log, outbox và dead-letter bằng một giá trị giả dễ truy tìm.

**Agent tự kiểm tra**

- [ ] API trả `201` khi tạo mới, `404` cho ID không tồn tại, `409` cho xung đột trạng thái và kết quả phân quyền nhất quán với gateway. User của project A không đọc/hủy deployment của B.
- [ ] Test cancel trước dispatch, trong lúc dispatch, sau khi worker đã nhận, sau terminal và khi kết quả thành công đến muộn. Không phát lệnh mới sau khi hủy có hiệu lực.
- [ ] Khi worker mất phản hồi, timeline có deadline, kết quả đối soát và trạng thái cuối hoặc trạng thái đang chờ xác minh. Có thể tìm toàn bộ log theo deployment ID.

## 4. Nghiệm thu liên service

Chạy test hẹp theo PR trước, sau đó chạy toàn reactor. Viết test regression tại module sở hữu hành vi. Dùng PostgreSQL để xác nhận migration/locking và Kafka thực hoặc Testcontainers để xác nhận serialization, restart và redelivery. Mock publisher chỉ đủ kiểm tra quyết định ở tầng application.

```powershell
mvn -B -pl deployment-service -am test
mvn -B -pl shared/event-contracts,source-service,analyzer-service,build-service,infrastructure-service,deploy-service,deployment-service,gateway-service -am test
mvn -B verify
docker compose config -q
git diff --check
```

**Kịch bản end-to-end trên môi trường test**

1. Khởi động stack test có DB và broker riêng. Kiểm tra worker và gateway đã sẵn sàng. Dùng một project test cùng credential có quyền deployment. Gọi qua gateway để kiểm tra cả quyền và routing.
2. Tạo deployment với repo, commit và môi trường đã biết. Lưu request ID, deployment ID và thời điểm tạo. Poll `GET /api/v1/deployments/{id}` đến terminal với timeout hữu hạn. Lưu thêm kết quả `GET /api/v1/deployments/{id}/stages`.
3. Đối chiếu source commit, analysis output, build digest, môi trường và release ID giữa API, DB và event đã nhận. Xác nhận một release logic, stage đóng đúng thứ tự và URL xuất phát từ release worker.
4. Lặp lại với worker trả lỗi, broker tạm dừng và một kết quả giao hai lần. Chạy hai deployment trên cùng project và hủy một deployment đang chạy. Kiểm tra deployment còn lại hoàn tất và không nhận nhầm output.
5. Diễn tập cutover với bản ghi V1 và một deployment đang chạy. Khi cần rollback, ngừng tạo workflow phiên bản mới, drain hoặc đối soát các execution đang chạy rồi chuyển trigger theo phiên bản. Giữ migration bổ sung và dữ liệu lịch sử.

## 5. Bàn giao sau mỗi PR

Điền phần này vào mô tả PR hoặc báo cáo bàn giao. Chỉ đánh dấu mục đã có bằng chứng. Nếu môi trường thiếu Docker, credential hoặc worker thật, ghi đúng phạm vi đã kiểm tra và bài test còn thiếu.

```text
PR / nhánh / commit đã kiểm tra
Hành vi đã triển khai và phiên bản workflow áp dụng
Contract, producer, consumer và migration đã thay đổi
Lệnh test đã chạy, kết quả và test còn thiếu
Deployment ID hoặc fixture cho happy path, failure và replay
Bằng chứng từ DB/event về số stage, job và release
Cách chuyển phiên bản, cách quay lui và deployment đang chạy bị ảnh hưởng
Dependency còn mở, người/module sở hữu và điểm bắt đầu của PR kế tiếp
```
