# Bước 0 — Bộ mẫu kiểm chứng monorepo

[Quay lại kế hoạch](implementation-plan.md#step-0) · 22/12/2026 · JDK 21, Maven 3.9.9, Docker Buildx, Linux containers.

## Kết quả ban đầu trước bước 2

| Phép thử | Quan sát | Kết luận |
| --- | --- | --- |
| Phân tích bản sạch `ba92ab6` | POM có 13 module, Compose khai báo build cho 10 service. Analyzer trả `AMBIGUOUS_PROJECT` với 13 ứng viên | Ba module trong `shared/` bị nhận nhầm |
| Cùng `build-service/Dockerfile` tại `ba92ab6` | Context `.` thành công. Context `build-service` lỗi `Non-resolvable parent POM` | Analyzer chọn thiếu source cho Maven |
| `source-service/Dockerfile` tại `ba92ab6`, context `.` | Maven báo thiếu 12 module của `/pom.xml` | Lỗi nằm ở cách Dockerfile copy reactor ngay cả khi chọn đúng context |
| Cùng context tại `b011408` | Image source build được. Kiểm tra trong container có `/app/app.jar`, Git và user `appuser` | Đã sửa riêng Dockerfile và bỏ lệnh bỏ qua lỗi Maven |

[MonorepoBaselineTest](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/MonorepoBaselineTest.java) và [Source2DeployBaselineIT](../../analyzer-service/src/test/java/com/source2deploy/analyzerservice/Source2DeployBaselineIT.java) đã cập nhật kỳ vọng theo [bước 2](02-discovery.md). Analyzer hiện loại thư viện và module test khỏi danh sách có thể chọn. Từ [bước 3](03-build-context.md), test kiểm tra context gốc cho cả hai ứng dụng mẫu và cả 10 service thật. Bảng trên giữ lại kết quả ban đầu.

## Kết quả kiểm thử tại bước 0

| Lượt chạy | Đạt | Lỗi | Bỏ qua |
| --- | ---: | ---: | ---: |
| 5 suite chọn lọc, gồm 21 test cũ và 5 test mới | 26 | 0 | 0 |
| Maven verify của source, analyzer và các module phụ thuộc | 36 | 0 | 0 |
| Test của module `tests` trong mẫu nhỏ | 1 | 0 | 0 |

Hai lượt đầu có test trùng nhau. Buildx đã build và nạp đủ 10 image vào Docker local. Đã đối chiếu toàn bộ 488 file trong context trước và sau sửa với bản xuất Git tương ứng. Bảng sau ghi ID image local rút gọn trong lần chạy này. Chưa chạy scheduler, push registry hay rollout nhóm.

| Service | Image ID | Service | Image ID |
| --- | --- | --- | --- |
| analyzer-service | `6e20b578b476` | gateway-service | `1b396933b51e` |
| auth-service | `abb822bd53b5` | infrastructure-service | `190a94ac2c4d` |
| build-service | `16718493c76b` | monitoring-service | `64b0e91e7f25` |
| deploy-service | `dbda9dc649a0` | project-service | `841b21379e0e` |
| deployment-service | `a1c69b557616` | source-service | `2e326908ecbf` |

## Chạy lại trên bản mã cố định

Chạy các khối PowerShell theo thứ tự từ gốc repo, với `mvn` trong PATH. Cần có lịch sử Git chứa cả hai commit. Test chạy từ nhánh hiện tại, còn dữ liệu đưa cho analyzer và Docker lấy từ bản xuất Git sạch.

```powershell
$work = Join-Path $env:TEMP ("s2d-baseline-" + [guid]::NewGuid())
foreach ($rev in @('ba92ab6', 'b011408')) {
    New-Item -ItemType Directory -Path "$work/$rev" | Out-Null
    git archive --format=tar -o "$work/$rev.tar" $rev
    if ($LASTEXITCODE) { throw "git archive $rev" }
    tar -xf "$work/$rev.tar" -C "$work/$rev"
    if ($LASTEXITCODE) { throw "tar $rev" }
}
mvn -B -ntp -pl analyzer-service,deployment-service,build-service -am test "-Dtest=ProjectAnalysisEngineTest,DeploymentWorkflowServiceTest,RecipeTest,MonorepoBaselineTest,Source2DeployBaselineIT" "-Dsurefire.failIfNoSpecifiedTests=false" "-Ds2d.baselineRoot=$work/ba92ab6"
mvn -B -ntp -pl source-service,analyzer-service -am verify
```

Kiểm tra số test thực chạy trong báo cáo Surefire. Sau đó build trực tiếp trên hai bản mã.

```powershell
$before = "$work/ba92ab6"
docker buildx build --load -f "$before/build-service/Dockerfile" -t s2d-check/build-service:ba92ab6 $before
# Hai phép thử sau phải lỗi đúng nguyên nhân trong bảng trên.
docker buildx build --load -f "$before/build-service/Dockerfile" "$before/build-service"
docker buildx build --load -f "$before/source-service/Dockerfile" $before

$after = "$work/b011408"
$services = @('source-service', 'analyzer-service', 'deployment-service', 'deploy-service',
    'project-service', 'infrastructure-service', 'monitoring-service', 'gateway-service',
    'auth-service', 'build-service')
foreach ($service in $services) {
    docker buildx build --load -f "$after/$service/Dockerfile" -t "s2d-check/${service}:step0-d67bdc4" $after
    if ($LASTEXITCODE) { throw "Build failed for $service" }
}
```

## Chạy lại mẫu nhỏ

[Bộ mẫu Maven](../../analyzer-service/src/test/resources/monorepo) đặt hậu tố `.in` cho POM và Dockerfile để khi quét chính Source2Deploy, analyzer không đếm thêm service giả từ test resources. JUnit tự bỏ hậu tố trong thư mục tạm. Với Docker, copy trước rồi mới đổi tên trong bản sao.

```powershell
$small = Join-Path $work 'small'
Copy-Item -LiteralPath 'analyzer-service/src/test/resources/monorepo' -Destination $small -Recurse
Get-ChildItem $small -Recurse -Filter '*.in' | Rename-Item -NewName { $_.BaseName }
Push-Location $small
try {
    mvn -B -ntp test
    docker compose -f docker-compose.yml -f compose.slow.yml config
    docker compose -f docker-compose.yml -f compose.broken.yml config
    foreach ($app in @('api', 'worker')) {
        docker buildx build --load -f "$app/Dockerfile" -t "s2d-check/${app}:step0" .
        if ($LASTEXITCODE) { throw "Build failed for $app" }
    }
    # Đối chứng âm. BuildKit phải báo exit code 42 ở lệnh RUN.
    docker buildx build --load -f worker/Dockerfile.broken .
} finally {
    Pop-Location
}
```

| Biến thể | Kết quả quan sát |
| --- | --- |
| POM tổng hợp | `common` cung cấp mã cho cả hai image. Module `tests` chạy 1 test đạt. Thư mục `unknown` chỉ có POM trả `UNSUPPORTED_STACK` |
| Phân tích mẫu | Compose chỉ có `api` và `worker`. Analyzer ở bước 0 liệt kê thêm `common` và `tests`, context của cả hai ứng dụng đều thiếu `common` |
| Hai Dockerfile chuẩn | Build được hai image, HTTP `/ready` trong container trả `api ready` và `worker ready` |
| `compose.slow.yml` | Với `START_DELAY_MS=3000`, lần thăm dò đầu chưa sẵn sàng, lần thành công sau khoảng 3,5 giây. Thời gian đo phụ thuộc máy |
| `compose.broken.yml` | Chỉ đổi Dockerfile của worker. Lệnh `RUN` dừng với mã 42, CLI build trả mã 1 |

Kiểm tra HTTP qua loopback trong container. Dùng ID vừa tạo để chỉ dừng container của phép thử này.

```powershell
foreach ($app in @('api', 'worker')) {
    $delay = if ($app -eq 'worker') { 3000 } else { 0 }
    $id = docker run --rm -d -e "START_DELAY_MS=$delay" "s2d-check/${app}:step0"
    if ($LASTEXITCODE) { throw "Start failed for $app" }
    try {
        $timer = [Diagnostics.Stopwatch]::StartNew()
        $pending = $false
        do {
            $body = docker exec $id wget -q -T 1 -O - http://127.0.0.1:8080/ready 2>$null
            if ($LASTEXITCODE -eq 0) { break }
            $pending = $true
            Start-Sleep -Milliseconds 200
        } while ($timer.Elapsed.TotalSeconds -lt 20)
        if ($body -ne "$app ready" -or ($delay -and !$pending)) { throw "Unexpected readiness for $app" }
        Write-Output "$body after $($timer.ElapsedMilliseconds) ms"
    } finally {
        docker stop -t 1 $id | Out-Null
    }
}
```
