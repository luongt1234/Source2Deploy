package com.source2deploy.common.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Inject trực tiếp {@link UserPrincipal} vào tham số method của Spring MVC Controller.
 * Ví dụ: {@code public ResponseEntity<?> create(@CurrentUser UserPrincipal user, ...)}
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface CurrentUser {
    /** Nếu true và request chưa được xác thực thì ném {@code UnauthorizedException} (401). */
    boolean required() default false;
}
