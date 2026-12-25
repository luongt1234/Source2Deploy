# Bước 7 — Kiểm tra từ API đến container

[Kế hoạch](implementation-plan.md#step-7)

[BuildPipelineIT](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPipelineIT.java) gọi HTTP trực tiếp tới deployment-service bằng khóa gateway tạm. [PipelineSource](../../source-service/src/test/java/com/source2deploy/fixtures/PipelineSource.java) thay phần lấy Git bằng mã mẫu. Source thực hiện nén, lưu snapshot và phát sự kiện. Luồng tiếp tục qua analyzer, deployment, build, registry và monitoring.

## Cách chạy lại

Từ thư mục gốc, dùng JDK 21, Maven 3.9 và Docker có Buildx. Chờ đóng gói xong trước khi chạy bài tích hợp vì bài này mở các tiến trình Java từ JAR trong `target`.

```powershell
mvn -B -ntp verify
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true"
```

PostgreSQL, Kafka, MinIO và registry chạy trong Testcontainers. Build-service dùng hai worker trong cùng tiến trình với `BUILD_WORKER_CONCURRENCY=2`. Fixture giới hạn `maxParallelBuilds=2` trên mỗi nhóm. Mỗi lần chạy chỉ cho phép cặp project và commit giả lập của bài test.

## Hai nhóm được kiểm tra

| Service duyệt từ 10 plan | Cách cấp job | Điều kiện đạt |
| --- | --- | --- |
| `app-6`, `app-7` | Hai job độc lập | Hai khoảng chạy giao nhau. Hai container trả về đúng tên service của mình |
| `app-1`, `app-2`, `app-3` | Hai job đầu độc lập. `app-3` cần image của `app-1` | Không cấp job thứ ba trước khi job đầu hoàn tất. Label `base` của image thứ ba khớp repository và digest của image thứ nhất. Cả ba container trả đúng tên |

1. Gửi lại yêu cầu tạo nhóm với cùng khóa, đối chiếu ID, một snapshot trên coordinator, 10 plan và 0 job trước duyệt.
2. Gửi lại yêu cầu duyệt với cùng khóa. Kiểm tra mỗi service đã chọn có một deployment con dùng đúng snapshot và checksum, một job và một kết quả được inbox ghi `APPLIED`.
3. Kiểm tra repository, tag theo commit và job, tải manifest theo tag rồi tính lại digest. Tải lại bằng digest, đối chiếu từng blob cấu hình và layer trước khi nạp image vào Docker.
4. Chạy container với `--pull=never` trên cổng loopback được cấp riêng. Yêu cầu HTTP 200 và nội dung khớp tên service. Dọn container và tag tạm sau khi kiểm tra.
5. Đối chiếu log kết thúc lần chạy thứ nhất của từng service trong monitoring. Yêu cầu 0 lệnh hạ tầng trên cả topic triển khai đơn và triển khai nhóm.

Kiểm tra log ở `build-service/target/workflow-logs` và báo cáo trong `build-service/target/surefire-reports`. Cả hai nhóm chạy trong phương thức `deploymentThroughAllWorkers`. Khi không bật `s2d.workflow`, phương thức này bị bỏ qua.

## Kết quả ngày 23/12/2026

- `mvn verify` qua 194 test trên 14 module. Lượt chạy riêng `BuildPipelineIT` qua 8 test. Cả hai lượt đều có 0 lỗi và 0 test bị bỏ qua.
- Hai nhóm trả tổng cộng 5 kết quả HTTP đúng theo tên service. Mỗi nhóm có một snapshot, đủ kết quả được ghi vào inbox và log thành công của từng service. Cả hai nhóm đều có 0 yêu cầu cấp hạ tầng.
- Luồng một ứng dụng vẫn hoàn tất với `main` và `node`. Ba nhánh còn lại kết thúc đúng dự kiến với `DOCKER_BUILD_FAILED`, `CANCELLED` và `UNSUPPORTED_STACK`.

## Lỗi được phát hiện khi chạy thử

Image Alpine đầu tiên build và push thành công nhưng Docker trả mã 127 vì không tìm thấy `httpd`. Fixture hiện dùng `python:3.12-alpine` và chạy `python -m http.server` với thư mục riêng `/www`. Kiểm tra HTTP giúp xác nhận lệnh khởi động thực sự có trong image, cũng như phân biệt hai service dùng chung base image.

## Khôi phục worker và xử lý lỗi

Chạy riêng từng chế độ sau khi đóng gói các JAR. Bộ kiểm thử thay phần lấy Git, dùng các tiến trình Spring thật, Kafka, PostgreSQL, MinIO, Docker Buildx và registry tạm. Lệnh PowerShell cần giữ dấu nháy quanh bộ lọc phương thức.

```powershell
mvn -B -ntp -DskipTests package
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT#deploymentThroughAllWorkers" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true" "-Ds2d.recovery=true"
```

Lượt chạy ngày 23/12/2026 hoàn tất trong 246,6 giây. Job `421baa3a-3917-4c82-b8df-9fe0ce1ebaf2` được worker thứ hai nhận lại sau khi worker đầu dừng. Tất cả các ca dưới đây đều đạt và tổng số lệnh hạ tầng bằng 0.

Chế độ này giữ consumer Kafka và outbox của build-service trong JVM kiểm thử. Scheduler trong JVM đó chỉ poll lúc khởi động khi hàng đợi còn trống, sau đó chờ một giờ. JVM worker riêng dùng cùng DB, tắt listener Kafka và giữ lease 10 giây. Xem log tại `build-service/target/recovery-logs`.

| Tình huống | Kiểm tra |
| --- | --- |
| Restart khi `app-8` đang build | Dừng cưỡng bức JVM đang giữ job ở bước `BUILDING_IMAGE`, mở JVM mới. Sau khi lease hết hạn, cùng job đạt `SUCCESS` với attempt 2, một kết quả chính và nhóm `BUILD_SUCCEEDED` |
| Dockerfile của `app-4` thoát mã 19 | `app-2` bị chặn, `app-1` vẫn có digest. Gửi retry hai lần cùng khóa chỉ tạo một stage và job mới. Lỗi Dockerfile lặp lại đúng dự kiến trên cùng snapshot. Digest và job của `app-1` giữ nguyên |
| Kafka phát lại | Gửi lại hai lần kết quả cũ qua Kafka, sau đó gửi cùng payload với event ID mới. Inbox chỉ có một dòng cho ID gốc, kết quả cũ mang ID mới bị đánh dấu `IGNORED` |
| Hủy `app-5` | Gọi API khi worker đã bắt đầu build. Kiểm tra trạng thái `CANCELLED` ở cả job và nhóm |
| Deadline của `app-9` | Đưa deadline của attempt tại deployment-service về quá khứ bằng SQL trong DB thử nghiệm. Worker thật vẫn chạy. Kết quả muộn bị bỏ qua, service không nhận digest và `app-7` bị chặn |
| Retry sau timeout | API tạo job mới cho `app-9`. Sau khi có digest, `app-7` được mở lại. Kiểm tra label `base` từ image đã nạp theo digest và gọi HTTP tới container |
| Dữ liệu nhạy cảm | Fixture không có `.dockerignore`. Worker lọc `.env`, `nested/.ENV.production` và `nested/identity.pem` trước Docker. Test kiểm tra context, output của lệnh lỗi, log, outbox, cấu hình và từng layer gzip của image mẫu được tải để kiểm tra HTTP. Xem [giới hạn và các ca restart khi push](07.1-build-hardening.md) |

## Build Source2Deploy

```powershell
mvn -B -ntp -pl build-service -am test "-Dtest=BuildPipelineIT#deploymentThroughAllWorkers" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.workflow=true" "-Ds2d.self=true"
```

Cần có Git và commit `b13809d0c855216deb7d34d954a85f6a79651d1c` trong repository local. `PipelineSource` xuất đúng cây mã bằng `git archive`. Cặp project UUID tạm và commit này được cấu hình tại cả scheduler lẫn worker. Các thay đổi chưa commit không đi vào snapshot. Test duyệt cả 10 service, xác nhận mỗi service có đúng một job, một kết quả đã xử lý, log monitoring và không có lệnh hạ tầng. Test tải manifest theo tag và theo digest, băm lại dữ liệu rồi đối chiếu với DB. Registry được Testcontainers thu hồi khi kết thúc.

Xem [bảng job và digest của lần chạy](07-self-build-results.md). Phạm vi nghiệm thu là build và xác minh image. Khởi động đồng bộ cả hệ thống với database, broker và các secret runtime thuộc các bước sau.
