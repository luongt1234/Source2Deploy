# Bước 7 — Kết quả build Source2Deploy ngày 23/12/2026

[Kế hoạch](implementation-plan.md#step-7)

**10/10 service đạt `SUCCESS` ngay lần đầu.** Nhóm kết thúc ở `BUILD_SUCCEEDED`. Từ lúc worker nhận job đầu đến lúc job cuối hoàn tất mất 377.5 giây với hai slot. Bài tích hợp gồm cả khởi động môi trường và kiểm tra registry mất 456,4 giây.

| Thông tin | Giá trị |
| --- | --- |
| Commit đầu vào | `b13809d0c855216deb7d34d954a85f6a79651d1c` |
| Release group | `47d00bd1-9b57-458f-93f7-3302ffb5bf66` |
| Snapshot | `9a61cfbf-4574-4781-b549-c8c36da09d27` |
| SHA-256 của archive | `f032dc606c505221aad4efaea55dd7721a55e4e01798ca60ad627e15594b94f0` |
| Bản duyệt | Manifest 1, `ALL_OR_NOTHING`, `maxParallelBuilds=2` |
| Kết quả | 1 snapshot, 10 plan, 10 job, 10 kết quả chính được áp dụng, 10 digest được kiểm tra, 0 yêu cầu hạ tầng |

## Từng job

Mốc thời gian theo giờ Việt Nam (UTC+7). Cột lần chạy lấy từ `build_jobs.attempt`. Cả 10 service dùng Dockerfile tại `<appRoot>/Dockerfile`. Bảng lấy từ log `Self job` của [BuildPipelineIT](../../build-service/src/test/java/com/source2deploy/buildservice/BuildPipelineIT.java).

| Service | appRoot | Context | Job ID | Digest | Trạng thái | Lần chạy | Bắt đầu | Kết thúc |
| --- | --- | --- | --- | --- | --- | ---: | --- | --- |
| analyzer-service | `analyzer-service` | `.` | `8bf31b43-cf31-4eef-9f29-13bf32e6ca39` | `sha256:28397698effe37b728216fe681fdf61b20ed837a4e59c93c13fae8e0fe986642` | SUCCESS | 1 | 16:42:35.694 | 16:44:10.435 |
| auth-service | `auth-service` | `.` | `db71b140-63a5-446f-8798-7b7549992826` | `sha256:0ee2de1d0c11ed1faa8ae66490130b51cd02bd42ec2062b462f52ecd498bd331` | SUCCESS | 1 | 16:42:35.694 | 16:44:10.529 |
| build-service | `build-service` | `.` | `80abc254-838a-42c5-ae34-da2dece78441` | `sha256:9f99631f5becfc33d927cda2de1fad49a2861326a906c0b3e1914afae4bee018` | SUCCESS | 1 | 16:44:11.675 | 16:46:08.897 |
| deploy-service | `deploy-service` | `.` | `c3578e5f-5234-49e0-a2c7-286f29920269` | `sha256:fd55e369fec4c5cf966b1f473fb17917a80348638ec72b0904da56af072f9db8` | SUCCESS | 1 | 16:44:13.398 | 16:46:02.218 |
| deployment-service | `deployment-service` | `.` | `47e71e0e-82ed-460e-8c9d-f0559f55d321` | `sha256:cc5b76b6a8f77ed5a7a5857311709f245e1fb61737d8a7b65e3fae6fb619c6bb` | SUCCESS | 1 | 16:46:02.642 | 16:47:02.737 |
| gateway-service | `gateway-service` | `.` | `c4e1a61e-1f8a-4605-8516-b825f3354b00` | `sha256:9de6bfb7b27445aac287b899190c733f344d1d80903fb33b77aeba8475207ea8` | SUCCESS | 1 | 16:46:09.779 | 16:47:00.810 |
| infrastructure-service | `infrastructure-service` | `.` | `1e28b8bc-9e21-42f5-92d5-338f2a2ba4ee` | `sha256:01de70a117ac1dd97bdcb355954bd7152f38f0f672396c30288a8590ed744470` | SUCCESS | 1 | 16:47:02.107 | 16:47:49.644 |
| monitoring-service | `monitoring-service` | `.` | `5a377155-e91c-428e-9083-431a2615a404` | `sha256:a95b27524502e265dc59bdd95346b05e65ac839d7b8a326f2a08073f773699f7` | SUCCESS | 1 | 16:47:03.185 | 16:47:49.734 |
| project-service | `project-service` | `.` | `a2c575ad-a9d7-410c-8096-921fad9728b6` | `sha256:425da529ec71dad440fbe231e64ad256417b5b19f24eb7554bb626aeaca81131` | SUCCESS | 1 | 16:47:50.186 | 16:48:42.521 |
| source-service | `source-service` | `.` | `ba99ac8f-eaa6-4d9b-9841-279c3cb88271` | `sha256:d0489771fc7b517b7fc504cd626869fde238383c3514c2e387e0c8c34ad8cd59` | SUCCESS | 1 | 16:47:50.186 | 16:48:53.166 |

## Đối chiếu

[Source2DeployBaselineIT](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/Source2DeployBaselineIT.java) chạy riêng trên bản xuất Git cùng commit. Cả 5 test đạt. Analyzer nhận diện 10 ứng dụng, 3 thư viện và 1 POM tổng hợp. Chỉ các ứng dụng được chọn nhận job.

[Quy trình chạy lại](07-pipeline-validation.md) dùng registry tạm. Test kiểm tra manifest theo tag, băm lại nội dung và tải theo digest để đối chiếu. Các ID trong bảng dùng để tra cứu lần chạy này. Registry đã được thu hồi. Chưa kiểm tra khởi động cả 10 service cùng hệ thống phụ trợ.

## Hồi quy ngày 24/12/2026

Nhóm `c5cb0c6a-536c-41fc-a358-e8ab767cc3af` dùng snapshot `9bdaa70e-39d9-4f03-b8d6-ee40baf1d08e` từ cùng commit. Bài chạy [bước 7.1](07.1-build-hardening.md) kiểm tra bộ lọc tên file và đường dẫn bằng hai worker `local`. Cả 10 job đều thành công ở lần đầu, dùng cùng appRoot và context như bảng trên. Từng digest trùng với lần chạy 23/12. Không có lệnh hạ tầng. Bài tích hợp mất 258,7 giây, bao gồm cả thiết lập và thu hồi môi trường. Kiểm tra nội dung private key PEM được bổ sung và kiểm thử riêng sau lượt này.

| Service | Job ID | Bắt đầu (UTC+7) | Kết thúc (UTC+7) |
| --- | --- | --- | --- |
| analyzer-service | `14dcf63e-3acf-4385-90ff-9731cc06ece1` | 09:23:41.582 | 09:24:25.220 |
| auth-service | `9032848c-97b7-4707-90dc-961306aa0c7d` | 09:23:41.582 | 09:24:23.399 |
| build-service | `930ba936-d3df-4c52-b6ef-cac3a54b2a43` | 09:24:25.887 | 09:25:04.857 |
| deploy-service | `bc39db65-95df-4847-98b8-e573e460dd62` | 09:24:25.887 | 09:24:50.674 |
| deployment-service | `a30d7b95-4f52-4b73-ae9b-72aeb73ae7c8` | 09:24:51.910 | 09:25:18.693 |
| gateway-service | `4f2993d5-4071-472f-b4f9-57241f916bec` | 09:25:05.271 | 09:25:27.655 |
| infrastructure-service | `142026cc-b103-431a-8659-93a25736a0ad` | 09:25:19.787 | 09:25:48.823 |
| monitoring-service | `7215c7da-5771-4295-9841-2b371f91b6f8` | 09:25:28.203 | 09:25:50.545 |
| project-service | `c26e254c-c25d-477c-a4dd-525daab0ad01` | 09:25:50.048 | 09:26:15.227 |
| source-service | `edcc9f79-7dca-4672-863f-6f022aaf8bd8` | 09:25:51.260 | 09:26:18.700 |
