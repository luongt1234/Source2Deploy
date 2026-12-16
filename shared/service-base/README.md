# Source2Deploy :: Shared Service Base (`shared/service-base`)

Thư viện dùng chung cho các Spring Boot microservice trong nền tảng **Source2Deploy**, giúp loại bỏ code lặp giữa các service mà vẫn tuân thủ Clean Architecture.

## 1. Cách sử dụng

Thêm dependency vào `pom.xml` của service:

```xml
<dependency>
    <groupId>com.source2deploy</groupId>
    <artifactId>service-base</artifactId>
</dependency>
```

Các AutoConfiguration của Spring Boot sẽ tự động kích hoạt theo dependency thực tế có trên classpath (`@ConditionalOnClass`, `@ConditionalOnWebApplication`, `@ConditionalOnMissingBean`).

## 2. Các thành phần cung cấp

| Package | Lớp chính | Công dụng |
|---|---|---|
| `com.source2deploy.common.i18n` | `MessageCode`, `CommonMessageCode`, `MessageResolver`, `MessageResolverHolder` | Chuẩn hóa mã thông điệp (`code`) và dịch đa ngôn ngữ (`vi`/`en`) theo `Accept-Language` |
| `com.source2deploy.common.web.response` | `ApiResponse<T>`, `PageResponse<T>`, `ErrorResponse` | Chuẩn hóa JSON trả về (kèm `code`, `message` đã dịch, `correlationId` và `timestamp`) |
| `com.source2deploy.common.web.request` | `PageQuery`, `RequestMeta` | Tham số phân trang/sắp xếp & metadata request |
| `com.source2deploy.common.web.filter` | `CorrelationIdFilter`, `CorrelationIdContext` | Đọc/sinh `X-Correlation-ID`, gắn vào SLF4J MDC & response header |
| `com.source2deploy.common.exception` | `BaseDomainException`, `ResourceNotFoundException`, `ConflictException`, `BadRequestException`, `ForbiddenException`, `UnauthorizedException`, `BaseGlobalExceptionHandler` | Bắt lỗi tập trung (`400/401/403/404/409/500`), tự dịch lỗi từ `MessageCode` + `args` |
| `com.source2deploy.common.persistence` | `BaseJpaEntity`, `BaseAuditableEntity`, `TransactionPort`, `SpringTransactionAdapter` | Base `@MappedSuperclass` (`id`, `createdAt`, `updatedAt`, `@Version`) & transaction boundary cho Clean Architecture |
| `com.source2deploy.common.security` | `UserPrincipal`, `JwtClaimExtractor`, `PrincipalResolver`, `@CurrentUser`, `CurrentUserArgumentResolver` | Bóc danh tính người dùng từ OAuth2 JWT hoặc Gateway hop headers (`X-S2D-User-Subject`) |
| `com.source2deploy.common.config` | `OpenApiFactory`, `ServiceBaseI18nAutoConfiguration`, `ServiceBase*AutoConfiguration` | Tự động cấu hình i18n (`vi`/`en`), Validation i18n, Web, Persistence, và OpenAPI mặc định |

## 3. Ví dụ sử dụng trong Controller

```java
@PostMapping
public ResponseEntity<ApiResponse<MyResponse>> create(
        @CurrentUser(required = true) UserPrincipal user,
        @Valid @RequestBody MyRequest request) {
    MyResponse result = useCase.execute(user.subject(), request);
    return ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.ok(result, MyMessageCode.MY_RESOURCE_CREATED));
}
```

Xem quy chuẩn chi tiết và checklist bắt buộc cho các nhánh feature tại [docs/i18n-and-response-standard.md](../../docs/i18n-and-response-standard.md).
