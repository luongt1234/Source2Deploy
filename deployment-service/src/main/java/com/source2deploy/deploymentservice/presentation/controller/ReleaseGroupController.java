package com.source2deploy.deploymentservice.presentation.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.deploymentservice.application.service.ReleaseGroupService;
import com.source2deploy.deploymentservice.domain.exception.ReleaseException;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Details;
import com.source2deploy.deploymentservice.domain.model.RuntimeReport;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Receipt;
import com.source2deploy.deploymentservice.domain.model.ReleasePolicy.Approve;
import com.source2deploy.deploymentservice.domain.model.ReleasePolicy.Create;
import com.source2deploy.security.GatewayHop;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.io.IOException;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/release-groups")
public class ReleaseGroupController {
    private final ReleaseGroupService service;
    private final ObjectMapper json;

    public ReleaseGroupController(ReleaseGroupService service, ObjectMapper json) {
        this.service = service;
        this.json = json;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Receipt> create(@RequestHeader(GatewayHop.SUBJECT_HEADER) String subject,
            @RequestHeader("Idempotency-Key") String key, @RequestBody JsonNode body) throws IOException {
        return ApiResponse.ok(service.create(subject, key, parse(body, Create.class)));
    }

    @GetMapping("/{id}")
    public ApiResponse<Details> read(@PathVariable UUID id, @RequestHeader(GatewayHop.SUBJECT_HEADER) String subject) {
        return ApiResponse.ok(service.details(id, subject));
    }

    @GetMapping("/{id}/runtime")
    public ApiResponse<RuntimeReport> runtime(
            @PathVariable UUID id, @RequestHeader(GatewayHop.SUBJECT_HEADER) String subject,
            @RequestParam(required=false) String serviceKey, @RequestParam(defaultValue="10") int limit) {
        return ApiResponse.ok(service.runtime(id,subject,serviceKey,limit));
    }

    @PostMapping("/{id}/approve")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Receipt> approve(@PathVariable UUID id, @RequestHeader(GatewayHop.SUBJECT_HEADER) String subject,
            @RequestHeader("Idempotency-Key") String key, @RequestBody JsonNode body) throws IOException {
        return ApiResponse.ok(service.approve(id, subject, key, parse(body, Approve.class)));
    }

    @PostMapping("/{id}/cancel")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Receipt> cancel(@PathVariable UUID id, @RequestHeader(GatewayHop.SUBJECT_HEADER) String subject,
            @RequestHeader("Idempotency-Key") String key) {
        return ApiResponse.ok(service.cancel(id, subject, key));
    }

    @PostMapping("/{id}/rollout/retry-rollback")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Receipt> retryRollback(@PathVariable UUID id, @RequestHeader(GatewayHop.SUBJECT_HEADER) String subject,
            @RequestHeader("Idempotency-Key") String key, @RequestParam long revision) {
        return ApiResponse.ok(service.retryRollback(id,subject,key,revision));
    }

    @PostMapping("/{id}/services/{serviceKey}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<Receipt> retry(@PathVariable UUID id, @PathVariable String serviceKey,
            @RequestHeader(GatewayHop.SUBJECT_HEADER) String subject, @RequestHeader("Idempotency-Key") String key) {
        return ApiResponse.ok(service.retry(id, subject, key, serviceKey));
    }

    private <T> T parse(JsonNode body, Class<T> type) throws IOException {
        if (!body.isObject()) throw new IllegalArgumentException("Expected request object");
        return json.readerFor(type).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT).readValue(body);
    }

    @ExceptionHandler(ReleaseException.class)
    ResponseEntity<ApiResponse<Void>> rejected(ReleaseException ex) {
        return ResponseEntity.status(HttpStatus.valueOf(ex.reason().name())).body(ApiResponse.fail(ex.getMessage()));
    }

    @ExceptionHandler({IllegalArgumentException.class, MissingRequestHeaderException.class,
            MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
            JsonProcessingException.class, HttpMessageNotReadableException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    ApiResponse<Void> invalid() {
        return ApiResponse.fail("INVALID_RELEASE_REQUEST");
    }
}
