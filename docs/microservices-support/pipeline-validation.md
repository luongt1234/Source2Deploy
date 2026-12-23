# Bước 7 — Kiểm tra từ API đến container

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

## Phạm vi còn lại

Hai nhóm dùng các ứng dụng HTTP tối giản. Mốc [nghiệm thu bước 7](implementation-plan.md#step-7) còn yêu cầu chạy các tình huống lỗi và khôi phục xuyên qua worker thật, kiểm tra dữ liệu nhạy cảm và ghi nhận riêng từng job khi build đủ 10 service của chính Source2Deploy. Các ca kiểm thử [tổng hợp kết quả](group-results.md) với worker mô phỏng được theo dõi riêng.
