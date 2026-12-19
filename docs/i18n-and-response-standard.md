# Quy chuẩn Localization (i18n `vi`/`en`) & Response Message Code

Tài liệu này quy định bắt buộc cho toàn bộ các microservice Spring MVC trong **Source2Deploy** (và mọi nhánh feature merge vào về sau) nhằm loại bỏ hoàn toàn chuỗi thông báo fix cứng trong code.

## 1. Kiến trúc tổng quan

`shared/service-base` tự động kích hoạt `ServiceBaseI18nAutoConfiguration` cho mọi service:

1. **Multi-layer `MessageSource` (UTF-8):**
   - Tầng 1 (ưu tiên): `classpath:i18n/messages.properties`, `messages_en.properties`, `messages_vi.properties` trong từng service.
   - Tầng 2 (fallback): `classpath:i18n/common-messages.properties`, `common-messages_en.properties`, `common-messages_vi.properties` trong `shared/service-base`.
2. **Locale Resolution:**
   - Đọc header HTTP `Accept-Language` (`vi`, `vi-VN`, `en`, `en-US`).
   - Mặc định: `en` (cấu hình qua `service.i18n.default-locale`).
3. **Bean Validation (`@Valid`):**
   - `LocalValidatorFactoryBean` dùng chung `MessageSource`, nên mọi annotation validation dùng `{key}` sẽ tự động dịch theo `Accept-Language`.

## 2. Quy tắc bắt buộc cho mọi Service & PR mới

### A. Không viết chuỗi thông báo cứng trong Controller
- Mỗi service định nghĩa một enum riêng implements `com.source2deploy.common.i18n.MessageCode`:
  - `code()`: `UPPER_SNAKE_CASE`, có tiền tố tên service (ví dụ: `PROJECT_CREATED`, `DEPLOYMENT_CANCELLED`, `SOURCE_NOT_FOUND`, `ANALYSIS_JOB_NOT_FOUND`).
  - `messageKey()`: `lower.dot.case` (ví dụ: `project.created`, `deployment.error.not_found`).
- Trả về qua `ApiResponse.ok(data, MyMessageCode.XXX)` hoặc `ApiResponse.okMessage(MyMessageCode.XXX)`:

```java
return ResponseEntity.status(HttpStatus.CREATED)
        .body(ApiResponse.ok(ProjectResponse.fromDto(created), ProjectMessageCode.PROJECT_CREATED));
```

Format JSON trả về chuẩn:
```json
{
  "success": true,
  "code": "PROJECT_CREATED",
  "message": "Tạo dự án thành công",
  "data": { "...": "..." },
  "correlationId": "...",
  "timestamp": "2026-12-08T03:50:00Z"
}
```

### B. Tầng Domain giữ Pure Java — chỉ ném `MessageCode` + `args`
- Domain exception kế thừa `BaseDomainException` (hoặc `ResourceNotFoundException`, `BadRequestException`, `ConflictException`, `ForbiddenException`, `UnauthorizedException`) và truyền `MessageCode` + `Object... args`:

```java
public class ProjectNotFoundException extends ResourceNotFoundException {
    public ProjectNotFoundException(UUID id) {
        super(ProjectMessageCode.PROJECT_NOT_FOUND, id);
    }
}
```

- `BaseGlobalExceptionHandler` tự động dịch sang `vi` hoặc `en` theo `Accept-Language` và trả về `ErrorResponse` với `code` ổn định.

### C. Bean Validation dùng `{message.key}`
- Không viết chuỗi cứng như `@NotBlank(message = "Project name is required")`.
- Viết bằng key: `@NotBlank(message = "{project.validation.name.required}")` và khai báo đủ bản dịch trong cả 3 file:
  - `src/main/resources/i18n/messages.properties`
  - `src/main/resources/i18n/messages_en.properties`
  - `src/main/resources/i18n/messages_vi.properties`

## 3. Checklist khi merge nhánh feature mới

> Ghi chú: `gateway-service` (WebFlux) và `auth-service` (OAuth 2.1 độc lập) không import `shared/service-base`.

Trước khi merge bất kỳ nhánh nào vào `master`/`main`, kiểm tra đủ 5 mục sau:
- [ ] Mọi `ApiResponse.ok(...)` / `fail(...)` dùng `MessageCode` (không truyền chuỗi cứng tiếng Anh/Việt).
- [ ] Mọi domain exception mới kế thừa `BaseDomainException` và truyền `MessageCode` + `args`.
- [ ] Mọi annotation `@NotBlank` / `@NotNull` / `@Size` / `@Pattern` / `@Min` / `@Max` dùng `{service.validation.*}`.
- [ ] Đủ 3 file UTF-8 `messages.properties`, `messages_en.properties`, `messages_vi.properties` với key khớp nhau 100%.
- [ ] Có unit/integration test kiểm chứng trả về đúng cả `Accept-Language: en` và `Accept-Language: vi`.
