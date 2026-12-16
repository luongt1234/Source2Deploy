package com.source2deploy.common.exception;

import com.source2deploy.common.i18n.CommonMessageCode;
import com.source2deploy.common.i18n.MessageResolver;
import com.source2deploy.common.web.response.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.List;

/**
 * Global exception handler dùng chung cho toàn bộ các service Spring MVC.
 * Tự động dịch thông điệp lỗi sang ngôn ngữ của request (vi/en) qua {@link MessageResolver}.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class BaseGlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(BaseGlobalExceptionHandler.class);

    private final MessageResolver messageResolver;

    public BaseGlobalExceptionHandler() {
        this(null);
    }

    public BaseGlobalExceptionHandler(MessageResolver messageResolver) {
        this.messageResolver = messageResolver;
    }

    @ExceptionHandler(BaseDomainException.class)
    public ResponseEntity<ErrorResponse> handleDomain(BaseDomainException ex, HttpServletRequest request) {
        String resolved = resolveMessage(ex.getMessageKey(), ex.getMessage(), ex.getMessageArgs());
        log.warn("Domain error [{}]: {}", ex.getErrorCode(), resolved);
        return ResponseEntity.status(ex.getHttpStatus())
                .body(ErrorResponse.of(ex.getHttpStatus(), ex.getErrorCode(), resolved, request.getRequestURI(), null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ErrorResponse> handleBadRequest(IllegalArgumentException ex, HttpServletRequest request) {
        String resolved = (ex.getMessage() != null && !ex.getMessage().isBlank())
                ? ex.getMessage()
                : resolveCode(CommonMessageCode.BAD_REQUEST);
        log.warn("Bad request: {}", resolved);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of(HttpStatus.BAD_REQUEST.value(), CommonMessageCode.BAD_REQUEST.code(),
                        resolved, request.getRequestURI(), null));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ErrorResponse> handleConflict(IllegalStateException ex, HttpServletRequest request) {
        String resolved = (ex.getMessage() != null && !ex.getMessage().isBlank())
                ? ex.getMessage()
                : resolveCode(CommonMessageCode.INVALID_STATE);
        log.warn("Invalid state: {}", resolved);
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ErrorResponse.of(HttpStatus.CONFLICT.value(), CommonMessageCode.INVALID_STATE.code(),
                        resolved, request.getRequestURI(), null));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<String> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                .toList();
        String message = resolveCode(CommonMessageCode.VALIDATION_ERROR);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of(HttpStatus.BAD_REQUEST.value(), CommonMessageCode.VALIDATION_ERROR.code(),
                        message, request.getRequestURI(), errors));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGeneric(Exception ex, HttpServletRequest request) {
        String name = ex.getClass().getSimpleName();
        if ("DataIntegrityViolationException".equals(name)) {
            log.warn("Data integrity conflict: {}", ex.getMessage());
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ErrorResponse.of(HttpStatus.CONFLICT.value(), CommonMessageCode.CONFLICT.code(),
                            resolveCode(CommonMessageCode.CONFLICT), request.getRequestURI(), null));
        }
        if ("AccessDeniedException".equals(name)) {
            log.warn("Access denied: {}", ex.getMessage());
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ErrorResponse.of(HttpStatus.FORBIDDEN.value(), CommonMessageCode.FORBIDDEN.code(),
                            resolveCode(CommonMessageCode.FORBIDDEN), request.getRequestURI(), null));
        }
        log.error("Unhandled internal error at {}: ", request.getRequestURI(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of(HttpStatus.INTERNAL_SERVER_ERROR.value(),
                        CommonMessageCode.INTERNAL_SERVER_ERROR.code(),
                        resolveCode(CommonMessageCode.INTERNAL_SERVER_ERROR), request.getRequestURI(), null));
    }

    private String resolveCode(CommonMessageCode code, Object... args) {
        if (messageResolver == null) {
            return code.code();
        }
        return messageResolver.resolve(code, args);
    }

    private String resolveMessage(String key, String defaultMessage, Object... args) {
        if (messageResolver == null || key == null || key.isBlank()) {
            return defaultMessage;
        }
        return messageResolver.resolveKey(key, defaultMessage, args);
    }
}
