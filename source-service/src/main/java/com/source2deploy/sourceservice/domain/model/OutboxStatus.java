package com.source2deploy.sourceservice.domain.model;

/**
 * Trạng thái gửi sự kiện trong bảng Outbox (Transactional Outbox Pattern).
 */
public enum OutboxStatus {
    /** Đã lưu trong DB cùng transaction nghiệp vụ, chờ worker đẩy lên Kafka. */
    PENDING,
    /** Đã đẩy lên Kafka thành công. */
    PUBLISHED,
    /** Đẩy lên Kafka thất bại sau số lần retry tối đa. */
    FAILED
}
