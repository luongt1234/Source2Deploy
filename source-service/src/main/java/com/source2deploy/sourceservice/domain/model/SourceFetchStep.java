package com.source2deploy.sourceservice.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure Java Domain Entity - Đại diện cho một bước thực thi trong quá trình nhận mã nguồn của {@link SourceSnapshot}.
 */
public class SourceFetchStep {

    /** Khóa chính định danh bước thực thi. */
    private final UUID id;

    /** ID của phiên nhận mã nguồn cha ({@link SourceSnapshot}). */
    private final UUID sourceId;

    /** Tên bước thực thi (VALIDATE_URL, RESOLVE_CREDENTIAL, GIT_CLONE, ...). */
    private final FetchStepName stepName;

    /** Trạng thái của bước (PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED). */
    private FetchStepStatus status;

    /** Thời điểm bắt đầu bước. */
    private Instant startedAt;

    /** Thời điểm kết thúc bước. */
    private Instant completedAt;

    /** Thời gian chạy bước tính bằng mili-giây. */
    private Long durationMs;

    /** Thông điệp log hoặc chi tiết lỗi nếu bước thất bại. */
    private String message;

    public SourceFetchStep(UUID id,
                           UUID sourceId,
                           FetchStepName stepName,
                           FetchStepStatus status,
                           Instant startedAt,
                           Instant completedAt,
                           Long durationMs,
                           String message) {
        this.id = Objects.requireNonNull(id, "Step ID must not be null");
        this.sourceId = Objects.requireNonNull(sourceId, "Source ID must not be null");
        this.stepName = Objects.requireNonNull(stepName, "Step name must not be null");
        this.status = status != null ? status : FetchStepStatus.PENDING;
        this.startedAt = startedAt;
        this.completedAt = completedAt;
        this.durationMs = durationMs;
        this.message = message;
    }

    public static SourceFetchStep start(UUID sourceId, FetchStepName stepName) {
        return new SourceFetchStep(
                UUID.randomUUID(),
                sourceId,
                stepName,
                FetchStepStatus.RUNNING,
                Instant.now(),
                null,
                null,
                null
        );
    }

    public void succeed(String message) {
        this.status = FetchStepStatus.SUCCEEDED;
        this.completedAt = Instant.now();
        this.durationMs = computeDuration();
        this.message = message;
    }

    public void fail(String message) {
        this.status = FetchStepStatus.FAILED;
        this.completedAt = Instant.now();
        this.durationMs = computeDuration();
        this.message = message;
    }

    public void skip(String reason) {
        this.status = FetchStepStatus.SKIPPED;
        this.completedAt = Instant.now();
        this.durationMs = 0L;
        this.message = reason;
    }

    private Long computeDuration() {
        if (startedAt == null || completedAt == null) {
            return null;
        }
        return Math.max(0L, completedAt.toEpochMilli() - startedAt.toEpochMilli());
    }

    public UUID getId() { return id; }
    public UUID getSourceId() { return sourceId; }
    public FetchStepName getStepName() { return stepName; }
    public FetchStepStatus getStatus() { return status; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public Long getDurationMs() { return durationMs; }
    public String getMessage() { return message; }
}
