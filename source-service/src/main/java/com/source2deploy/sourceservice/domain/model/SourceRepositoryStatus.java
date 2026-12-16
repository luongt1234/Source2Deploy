package com.source2deploy.sourceservice.domain.model;

/**
 * Trạng thái quản lý của một repository trong source-service.
 */
public enum SourceRepositoryStatus {
    /** Repository đang hoạt động và có thể sync/clone. */
    ACTIVE,
    /** Mất kết nối hoặc bị thu hồi quyền truy cập (token/deploy key không hợp lệ). */
    DISCONNECTED,
    /** Project/repository đã lưu trữ, không nhận snapshot mới. */
    ARCHIVED
}
