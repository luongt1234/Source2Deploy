# Bước 3 — Chọn build context và kiểm tra phụ thuộc

[Kế hoạch](implementation-plan.md#step-3)

[ProjectAnalysisEngine](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/ProjectAnalysisEngine.java) tạo được 10 plan khớp [Compose của Source2Deploy](../../docker-compose.yml) từ một lần quét. Luồng triển khai đơn vẫn chọn từng ứng dụng. [ManifestPlanner](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/application/service/ManifestPlanner.java) tạo bản nháp nhiều ứng dụng trong bộ nhớ. [Bước 4](04-release-groups.md) đã nối bản nháp với Kafka và API duyệt nhóm.

## Một plan thực tế

| Trường của `build-service` | Giá trị | Căn cứ |
| --- | --- | --- |
| `appRoot` | `build-service` | Thư mục có POM và mã ứng dụng |
| `buildContext` | `.` | Compose dùng gốc snapshot. Maven cần POM cha và module bên cạnh |
| `dockerfilePath` | `build-service/Dockerfile` | Dockerfile tính từ context, sau đó chuẩn hóa về gốc snapshot |
| `targetPort` | `8084` | `EXPOSE` trong [Dockerfile](../../build-service/Dockerfile) |
| `sourceModules` | `shared/event-contracts`, `shared/resource-security`, `shared/service-base` | Maven biên dịch cùng job qua `-pl build-service -am` |
| `buildDependsOn`, `readyAfter` | Hai danh sách rỗng | Không có job cấp artifact hay service nội bộ cần healthy trước |

## Chọn phạm vi build

1. [BuildSettings](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/model/BuildSettings.java) nhận đường dẫn đã xác nhận, tính từ gốc snapshot. Cấu hình theo từng `appRoot`. Đường dẫn phải nằm trong snapshot và Dockerfile phải tồn tại.
2. [ComposeCatalog](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/ComposeCatalog.java) đọc tĩnh các file `compose` và `docker-compose` đuôi `.yaml` hoặc `.yml`, kể cả bản `.override` có khai báo build. Ví dụ `deployment/compose.yaml` chỉ tới `../backend` và `api/Dockerfile.prod` cho kết quả `backend` và `backend/api/Dockerfile.prod`. Nếu có nhiều lựa chọn, cần xác nhận cặp đường dẫn khớp duy nhất. Biến trong đường dẫn cần được thay bằng cấu hình đã xác nhận.
3. Khi thiếu cấu hình, [MavenReactor](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/MavenReactor.java) tìm POM tổng hợp hoặc POM cha cục bộ, đối chiếu tọa độ module và theo các dependency trực tiếp lẫn bắc cầu. Lệnh `RUN mvn -pl … -am` chọn đúng module là căn cứ để dùng thư mục reactor. Chỉ thấy một dependency dùng chung thì cần xác nhận trước khi mở rộng context.
4. [BuildLayoutResolver](../../analyzer-service/src/main/java/com/source2deploy/analyzerservice/domain/detector/BuildLayoutResolver.java) mặc định dùng context của ứng dụng. Mẫu tự sinh chỉ hỗ trợ context này. Nếu cần biên dịch module bên cạnh, cung cấp Dockerfile phù hợp. Analyzer chặn đường dẫn tuyệt đối, đường dẫn thoát snapshot, symlink được phát hiện trong đầu vào, Dockerfile thiếu và context thiếu module bắt buộc.

Phân tích tĩnh không chạy Maven, Compose, shell hay nội suy môi trường máy chủ. Chưa hợp nhất các file Compose theo toàn bộ quy tắc của Docker, chưa đánh giá Maven profile, POM từ xa hoặc lệnh shell tùy ý. Phép kiểm tra context không mô phỏng toàn bộ `.dockerignore` hay từng lệnh `COPY`. Cần build thật để xác nhận Dockerfile sử dụng đủ source, như [lỗi source-service ở bước 0](00-baseline.md).

## Phân biệt quan hệ

| Dữ liệu | Ảnh hưởng |
| --- | --- |
| `sourceModules` | Thư mục nguồn mỗi job cần. Hai job cùng dùng `common` vẫn chạy đồng thời được |
| `buildDependsOn` | Chờ [image theo digest](06-group-results.md) từ job khác qua `imageInputs`. Chặn loại artifact chưa hỗ trợ với `UNSUPPORTED_BUILD_ARTIFACT` |
| `readyAfter` | Chờ service nội bộ healthy. Suy ra từ `depends_on` bắt buộc với `service_healthy` |
| `runtimeLinks` | Lưu tên đích, loại quan hệ, file bằng chứng và cờ `requiredStart`. Điều kiện bắt đầu hoặc hoàn tất của service nội bộ được kiểm tra riêng với readiness |
| `findings` | Nguồn quyết định, độ tin cậy, cảnh báo và trường cần xác nhận. Bản nháp để service ở mức `INTERNAL` và chưa chọn readiness hay cấu hình bí mật |

Thông tin HTTP, database, cache, broker và dependency chỉ có image ngoài được ghi nhận riêng. Hai service có thể gọi HTTP lẫn nhau mà không tạo vòng chờ. Với URL trong môi trường, analyzer chỉ lưu host và loại kết nối, bỏ qua URL có thông tin đăng nhập hoặc biến chưa biết.

[ManifestDependencies](../../shared/event-contracts/src/main/java/com/source2deploy/event/manifest/ManifestDependencies.java) kiểm tra hai đồ thị độc lập. Đích chờ nội bộ bắt buộc phải có trong manifest và tập được duyệt. Nếu có vòng, lỗi chứa đường đi như `api -> worker -> api`. Cấu hình Compose thiếu đích bắt buộc bị chặn ngay khi phân tích.

### Dùng trong mã Java

Ví dụ đã có workspace được kiểm tra theo snapshot của `request`. Người duyệt xác nhận đường dẫn, giữ suy luận về build và xóa điều kiện chờ healthy. Giá trị `null` giữ suy luận. Danh sách rỗng xóa các cạnh tương ứng, vẫn giữ bằng chứng Compose.

```java
var settings = Map.of("api", new BuildSettings(".", "api/Dockerfile", null, List.of()));
var discovery = new ProjectAnalysisEngine().discover(workspace, settings);
var proposal = new ManifestPlanner().propose(request, 1L, discovery);
```

Bản nháp giữ thành phần chưa rõ trong `findings` để xác nhận. Lỗi lập kế hoạch chặn tạo bản nháp. Phương thức trên chưa ghi database hay phát lệnh build.

## Kiểm chứng ngày 23/12/2026

Chạy từ thư mục gốc. [Source2DeployBaselineIT](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/Source2DeployBaselineIT.java) cần được gọi tường minh. Để kiểm tra trên bản cố định, xuất Git theo [hướng dẫn](00-baseline.md) và thêm `"-Ds2d.baselineRoot=$work/ba92ab6"` vào lệnh đầu tiên.

```powershell
mvn -B -ntp -pl analyzer-service,deployment-service -am test "-Dtest=ProjectAnalysisEngineTest,MonorepoBaselineTest,Source2DeployBaselineIT,ComponentDiscoveryTest,LayoutPlanningTest,ManifestPlanningTest,ManifestContractTest,BuildInputLinksTest,LegacyWorkflowRoutingTest" "-Dsurefire.failIfNoSpecifiedTests=false"
mvn -B -ntp verify
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true"
```

- 78 test trọng tâm trên bản xuất `ba92ab6`, gồm 54 test analyzer, 22 test contract và 2 test định tuyến. Các lượt test có phần trùng nhau.
- `mvn verify` qua 14 module với 163 test, không lỗi và không bỏ qua test nào trong lượt chạy này.
- `BuildPipelineIT` qua 8/8 test. Trong luồng một ứng dụng, `main` và `node` hoàn tất với digest ở registry local. Các nhánh `bad`, `cancel` và `no-app` lần lượt cho `DOCKER_BUILD_FAILED`, `CANCELLED` và `UNSUPPORTED_STACK`. Hạ tầng và triển khai đích vẫn được mô phỏng.
- Trên Linux, một symlink thật nằm trong context của `api` dẫn tới `BUILD_PATH_INVALID`. Ứng dụng nằm cạnh nó vẫn chọn được. [BuildInputLinksTest](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/domain/detector/BuildInputLinksTest.java) kiểm tra thêm các vị trí liên kết bằng dữ liệu chỉ mục để chạy được trên Windows.
- Dùng kết quả `discovery.select(snapshotId, appRoot)` trên `b011408` làm đầu vào cho `docker buildx build --load -f <dockerfilePath> <buildContext>`. Cả 10 image đều tra được bằng ID trong Docker local. Buildx dùng lại cache. Bản này đã sửa Dockerfile của source-service.
- Bản xuất mã bước 3 cho cùng 10 bộ đường dẫn và cổng với `b011408`. Đã build và kiểm tra thêm hai image từ mã mới là `analyzer-service` và `build-service`.
- Trên [mẫu nhỏ](../../analyzer-service/src/test/resources/monorepo), hai lệnh Buildx chạy đồng thời với `--no-cache` cho `api` và `worker` đều thành công. Mỗi lệnh tự biên dịch `common`.

Đây là kiểm chứng đầu vào cho scheduler. Việc tạo job theo nhóm, xác nhận digest từng image trong registry và triển khai runtime của nhóm nằm ở các bước tiếp theo.
