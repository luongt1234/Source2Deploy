# Bước 2 — Nhận diện thành phần trong snapshot

[Kế hoạch](implementation-plan.md#step-2) · [Mẫu đối chứng](00-baseline.md) · [Hợp đồng manifest](01-contracts.md) · 23/12/2026

## Kết quả phân loại

| Snapshot | Thành phần phát hiện | Có thể chọn để build |
| --- | --- | --- |
| [Mẫu Maven nhỏ](../../analyzer-service/src/test/resources/monorepo) | POM tổng hợp, `api`, `worker`, `common`, `tests`, `unknown` | `api` và `worker` |
| Source2Deploy tại `ba92ab6` và cây mã bước 2 | 10 ứng dụng, 3 thư viện và 1 POM tổng hợp | 10 thư mục service khai báo build trong Compose |

Trước bước 2, mẫu nhỏ có bốn ứng viên và Source2Deploy có 13. Luồng một ứng dụng vẫn trả `AMBIGUOUS_PROJECT` khi có nhiều lựa chọn. Chọn riêng `shared/service-base` trả `UNSUPPORTED_STACK` và không tạo BuildPlan.

## Dùng kết quả một lần quét

[ProjectAnalysisEngine](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/ProjectAnalysisEngine.java) cung cấp API nội bộ cho các bước phân tích. `analyze(path, snapshotId, appRoot)` tiếp tục phục vụ workflow hiện tại. Nếu cần chọn nhiều root của cùng một snapshot, giữ lại kết quả `discover`.

```java
var engine = new ProjectAnalysisEngine();
var discovery = engine.discover(workspace);
var components = discovery.components();
var services = discovery.services();
var api = discovery.select(snapshotId, "api");
var worker = discovery.select(snapshotId, "worker");
```

Chỉ dùng `snapshotId` của workspace đã quét. `select` dùng dữ liệu đã phân tích trong bộ nhớ. Nó không đọc lại file hay gửi lệnh Kafka. Mỗi lần gọi `discover` mới sẽ quét lại. [RepositoryIndex](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/RepositoryIndex.java) gán file cho thư mục dự án gần nhất để mã nguồn của module con không trở thành bằng chứng cho module cha.

[RepositoryComponent](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/model/RepositoryComponent.java) chứa `appRoot`, `kind`, `confidence`, `reason`, `requiresConfirmation` và `signals`. Điểm 0–100 là trọng số theo quy tắc nhận diện. Chỉ `APPLICATION` và `WORKER` không có xung đột được đưa vào `services()`.

## Quy tắc chính

[ComponentClassifier](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/ComponentClassifier.java) tổng hợp các tín hiệu độc lập từ detector Java, Node.js, Python, Dockerfile và (từ [bước 10.2](10.2-dotnet-go-discovery.md)) `.NET` cùng `Go`. Quá trình phân tích chỉ đọc file, không chạy Maven, script hay lệnh trong Dockerfile.

| Loại | Bằng chứng tiêu biểu |
| --- | --- |
| `AGGREGATOR` | Maven có packaging `pom` và khai báo module, hoặc Node workspace không có lệnh start |
| `APPLICATION` | Entry point đủ điểm của Java/Kotlin, framework hoặc lệnh start của Node.js, biến ứng dụng FastAPI/Flask, Django hoặc Dockerfile có FROM |
| `WORKER` | Đã có tín hiệu chạy và tên root gợi ý worker/consumer hoặc lớp entry point có hậu tố Worker/Consumer |
| `LIBRARY` | Plugin Gradle java-library, package xuất module hoặc khai báo types, hay module có source mà thiếu bằng chứng khởi chạy |
| `TEST` | Chỉ có source test, module chuyên kiểm thử hoặc dự án mẫu nằm trong cây test |
| `MIGRATION` | Module có tên migration hoặc thư mục SQL migration độc lập. Không tách script Flyway trong `src/main/resources` thành service |
| `TOOL` | Package khai báo bin hoặc module công cụ, CLI, codegen |
| `UNKNOWN` | Thiếu chứng cứ hoặc có mâu thuẫn, ví dụ plugin đóng gói chưa tìm được entry point hoặc thư viện đi cùng Dockerfile |

Nếu có nhiều stack chạy được tại một root, hoặc vai trò thư viện/công cụ mâu thuẫn với tín hiệu runtime, analyzer giữ lại bằng chứng và đánh dấu `requiresConfirmation`. Chọn lại chính root đó vẫn trả `AMBIGUOUS_PROJECT`. Chọn một root hợp lệ khác vẫn được. Root không tồn tại trả `INVALID_APP_ROOT`, snapshot rỗng trả `EMPTY_REPOSITORY`.

**Giới hạn** · Phân tích tĩnh dùng quy ước tên, đường dẫn và mẫu mã nguồn. Tên worker, plugin tùy chỉnh, ứng dụng tạo qua factory hoặc entry point sinh lúc build có thể cần xác nhận. Chế độ này chưa có màn hình duyệt và chưa cấp quyền build cho thành phần chưa rõ. Từ [bước 3](03-build-context.md), analyzer xác định build context riêng cho từng ứng dụng và có thể lập bản nháp manifest.

## Kiểm tra lại

Ngày 23/12/2026, 27 test mục tiêu bên dưới đều đạt với bản xuất `ba92ab6`. Toàn bộ `mvn verify` có 138 test đạt trên 14 mục reactor. Cộng thêm 3 test `Source2DeployBaselineIT` và 8 test `BuildPipelineIT` được gọi riêng, 35 báo cáo Surefire ghi nhận **149 test đạt, 0 lỗi, 0 bỏ qua**. Các suite mục tiêu đã chạy trong `verify` chỉ được tính một lần.

Luồng một ứng dụng qua Kafka trả đúng trạng thái cho `main`, `node`, `bad`, `cancel`, `no-app`. Bộ tích hợp dùng Git fixture, PostgreSQL, MinIO, BuildKit và registry local. Cấp hạ tầng và rollout được mô phỏng. Chưa chạy build nhóm qua scheduler.

Chạy từ gốc repo. Lệnh dưới dùng chính checkout hiện tại làm mẫu lớn.

```powershell
mvn -B -ntp -pl analyzer-service -am test "-Dtest=ProjectAnalysisEngineTest,MonorepoBaselineTest,ComponentDiscoveryTest,Source2DeployBaselineIT" "-Dsurefire.failIfNoSpecifiedTests=false"
```

Để đối chiếu với mã cố định, xuất `ba92ab6` theo [hướng dẫn bước 0](00-baseline.md), sau đó thêm `"-Ds2d.baselineRoot=$work/ba92ab6"` vào lệnh. Bài kiểm tra mẫu lớn kết thúc bằng `IT` nên cần gọi tường minh.

| Suite | Số test ở bước 2 | Kiểm tra |
| --- | ---: | --- |
| [ProjectAnalysisEngineTest](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/ProjectAnalysisEngineTest.java) | 7 | Các stack cũ, Dockerfile đơn, repo rỗng, chọn root |
| [MonorepoBaselineTest](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/MonorepoBaselineTest.java) | 4 | Sáu thành phần và đúng hai ứng dụng, giữ phép đối chứng context |
| [ComponentDiscoveryTest](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/ComponentDiscoveryTest.java) | 13 | Một lần quét, chọn nhiều lần, nguồn test, Node + Python, xung đột, thư viện, công cụ và module lồng nhau |
| [Source2DeployBaselineIT](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/Source2DeployBaselineIT.java) | 3 | Đối chiếu danh sách độc lập với POM, Compose và kết quả analyzer |
