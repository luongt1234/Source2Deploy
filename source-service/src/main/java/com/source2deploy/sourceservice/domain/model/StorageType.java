package com.source2deploy.sourceservice.domain.model;

/**
 * Loại hình lưu trữ nơi chứa mã nguồn sau khi tải về.
 */
public enum StorageType {
    /** Lưu trên ổ đĩa cục bộ của container (chỉ phù hợp chạy đơn node/dev). */
    LOCAL,
    /** Lưu trên volume dùng chung giữa các service (Docker volume / AWS EFS). */
    SHARED_VOLUME,
    /** Lưu dưới dạng archive trên Object Storage (AWS S3 / MinIO). */
    S3
}
