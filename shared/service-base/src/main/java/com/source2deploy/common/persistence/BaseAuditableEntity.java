package com.source2deploy.common.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;

import java.time.Instant;
import java.util.UUID;

/**
 * Mở rộng {@link BaseJpaEntity} bổ sung thông tin người tạo và người cập nhật (audit trail).
 */
@MappedSuperclass
public abstract class BaseAuditableEntity extends BaseJpaEntity {

    @Column(name = "created_by", length = 128, updatable = false)
    private String createdBy;

    @Column(name = "updated_by", length = 128)
    private String updatedBy;

    protected BaseAuditableEntity() {}

    protected BaseAuditableEntity(UUID id, Instant createdAt, Instant updatedAt, Long version,
                                  String createdBy, String updatedBy) {
        super(id, createdAt, updatedAt, version);
        this.createdBy = createdBy;
        this.updatedBy = updatedBy;
    }

    public String getCreatedBy() { return createdBy; }
    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
}
