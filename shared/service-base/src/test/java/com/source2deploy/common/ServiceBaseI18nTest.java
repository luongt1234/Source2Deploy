package com.source2deploy.common;

import com.source2deploy.common.config.ServiceBaseI18nAutoConfiguration;
import com.source2deploy.common.exception.BaseGlobalExceptionHandler;
import com.source2deploy.common.exception.ResourceNotFoundException;
import com.source2deploy.common.i18n.CommonMessageCode;
import com.source2deploy.common.i18n.MessageResolver;
import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.common.web.response.ErrorResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ServiceBaseI18nTest {

    private MessageResolver messageResolver;
    private BaseGlobalExceptionHandler exceptionHandler;

    @BeforeEach
    void setUp() {
        ServiceBaseI18nAutoConfiguration cfg = new ServiceBaseI18nAutoConfiguration();
        MessageSource source = cfg.serviceBaseMessageSource(-1);
        this.messageResolver = cfg.messageResolver(source);
        this.exceptionHandler = new BaseGlobalExceptionHandler(messageResolver);
    }

    @AfterEach
    void tearDown() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void shouldResolveApiResponseInEnglishAndVietnamese() {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        ApiResponse<String> enResp = ApiResponse.ok("payload", CommonMessageCode.CREATED);
        assertEquals("COMMON_CREATED", enResp.code());
        assertEquals("Created successfully", enResp.message());

        LocaleContextHolder.setLocale(Locale.forLanguageTag("vi"));
        ApiResponse<String> viResp = ApiResponse.ok("payload", CommonMessageCode.CREATED);
        assertEquals("COMMON_CREATED", viResp.code());
        assertEquals("Tạo mới thành công", viResp.message());
    }

    @Test
    void shouldTranslateDomainExceptionWithArgsByLocale() {
        UUID id = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/items/" + id);
        ResourceNotFoundException ex = new ResourceNotFoundException("Item", id);

        LocaleContextHolder.setLocale(Locale.ENGLISH);
        ResponseEntity<ErrorResponse> en = exceptionHandler.handleDomain(ex, request);
        assertEquals(404, en.getStatusCode().value());
        assertEquals("NOT_FOUND", en.getBody().code());
        assertEquals("Item not found with id: " + id, en.getBody().message());

        LocaleContextHolder.setLocale(Locale.forLanguageTag("vi"));
        ResponseEntity<ErrorResponse> vi = exceptionHandler.handleDomain(ex, request);
        assertEquals(404, vi.getStatusCode().value());
        assertEquals("NOT_FOUND", vi.getBody().code());
        assertEquals("Không tìm thấy Item với mã: " + id, vi.getBody().message());
    }
}
