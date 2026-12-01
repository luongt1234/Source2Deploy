package com.source2deploy.sourceservice.infrastructure.persistence.entity;

import com.source2deploy.sourceservice.domain.model.FetchStepName;
import com.source2deploy.sourceservice.domain.model.FetchStepStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Bảng {@code source_fetch_steps}: Lưu chi tiết từng bước thực thi của một phiên nhận mã nguồn
 * (validate, lấy credential, git clone, checkout, đóng gói, upload), phục vụ theo dõi tiến độ và debug lỗi.
 */
@Entity
@Table(name = "source_fetch_steps", indexes = {
        @Index(name = "idx_source_fetch_steps_source_id", columnList = "source_id")
})
@Getter
@Setter
@NoArgsConstructor
public class SourceFetchStepJpaEntity {

    /** Khóa chính định danh bước thực thi. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /** Quan hệ N-1 tới bảng cha sources (tự động xóa khi xóa SourceSnapshot). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "source_id", nullable = false)
    private SourceJpaEntity source;

    /** Tên bước thực thi (VALIDATE_URL, RESOLVE_CREDENTIAL, GIT_CLONE, ...). */
    @Enumerated(EnumType.STRING)
    @Column(name = "step_name", nullable = false, length = 50)
    private FetchStepName stepName;

    /** Trạng thái của bước (PENDING, RUNNING, SUCCEEDED, FAILED, SKIPPED). */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private FetchStepStatus status;

    /** Thời điểm bắt đầu chạy bước này. */
    @Column(name = "started_at")
    private Instant startedAt;

    /** Thời điểm hoàn thành bước này. */
    @Column(name = "completed_at")
    private Instant completedAt;

    /** Tổng thời gian thực thi bước tính bằng mili-giây. */
    @Column(name = "duration_ms")
    private Long durationMs;

    /** Log tóm tắt hoặc chi tiết lỗi tại bước thực thi. */
    @Column(name = "message", columnDefinition = "TEXT")
    private String message;

    public SourceFetchStepJpaEntity(UUID id,
                                    SourceJpaEntity source,
                                    FetchStepName stepName,
                                    FetchStepStatus status,
                                    Instant startedAt,
                                    Instant completedAt,
                                    Long durationMs,
                                    String message) {
        this.id = id;
        this.source = source;
        this.stepName = stepName;
        this.status = status;
        this.startedAt = startedAt;
        this.completedAt = completedAt;
        this.durationMs = durationMs;
        this.message = message;
    }
}
