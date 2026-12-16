package com.source2deploy.common;

import com.source2deploy.common.exception.BaseGlobalExceptionHandler;
import com.source2deploy.common.exception.ConflictException;
import com.source2deploy.common.exception.ResourceNotFoundException;
import com.source2deploy.common.web.filter.CorrelationIdContext;
import com.source2deploy.common.web.filter.CorrelationIdFilter;
import com.source2deploy.common.web.request.PageQuery;
import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.common.web.response.ErrorResponse;
import com.source2deploy.common.web.response.PageResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ServiceBaseWebTest {

    @Test
    void shouldPropagateAndCleanUpCorrelationIdInFilter() throws Exception {
        CorrelationIdFilter filter = new CorrelationIdFilter();
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader(CorrelationIdContext.HEADER_NAME, "corr-abc-123");
        MockHttpServletResponse res = new MockHttpServletResponse();
        AtomicReference<String> insideMdc = new AtomicReference<>();

        filter.doFilter(req, res, (request, response) -> {
            insideMdc.set(CorrelationIdContext.current());
            ApiResponse<String> body = ApiResponse.ok("payload");
            assertEquals("corr-abc-123", body.correlationId());
        });

        assertEquals("corr-abc-123", insideMdc.get());
        assertEquals("corr-abc-123", res.getHeader(CorrelationIdContext.HEADER_NAME));
        assertNull(CorrelationIdContext.current());
    }

    @Test
    void shouldGenerateCorrelationIdWhenHeaderMissing() throws Exception {
        CorrelationIdFilter filter = new CorrelationIdFilter();
        MockHttpServletRequest req = new MockHttpServletRequest();
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(req, res, new MockFilterChain());

        assertNotNull(res.getHeader(CorrelationIdContext.HEADER_NAME));
        assertFalse(res.getHeader(CorrelationIdContext.HEADER_NAME).isBlank());
    }

    @Test
    void shouldMapDomainExceptionsInBaseGlobalExceptionHandler() {
        BaseGlobalExceptionHandler handler = new BaseGlobalExceptionHandler();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/v1/items/1");

        ResponseEntity<ErrorResponse> notFound = handler.handleDomain(
                new ResourceNotFoundException("Item", 1), req);
        assertEquals(404, notFound.getStatusCode().value());
        assertEquals("NOT_FOUND", notFound.getBody().code());

        ResponseEntity<ErrorResponse> conflict = handler.handleDomain(
                new ConflictException("Already exists"), req);
        assertEquals(409, conflict.getStatusCode().value());
        assertEquals("CONFLICT", conflict.getBody().code());
    }

    @Test
    void shouldComputePageResponseAndPageQueryDefaults() {
        PageQuery query = new PageQuery(null, null, null, "asc");
        assertEquals(0, query.resolvedPage());
        assertEquals(20, query.resolvedSize());
        assertEquals("createdAt", query.resolvedSortBy("createdAt"));
        assertTrue(query.isAscending());

        PageResponse<String> page = PageResponse.of(List.of("a", "b"), 0, 2, 5);
        assertEquals(3, page.totalPages());
        assertTrue(page.hasNext());
        assertFalse(page.hasPrevious());
    }
}
