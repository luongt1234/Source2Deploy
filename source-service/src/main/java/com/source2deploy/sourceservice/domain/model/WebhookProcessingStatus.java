package com.source2deploy.sourceservice.domain.model;

/**
 * Trạng thái xử lý webhook nhận được từ Git provider.
 */
public enum WebhookProcessingStatus {
    /** Đã tiếp nhận webhook vào hệ thống, chưa xử lý xong. */
    RECEIVED,
    /** Đã xử lý thành công và kích hoạt snapshot/deploy. */
    PROCESSED,
    /** Bỏ qua có chủ đích (VD: event ping hoặc push vào nhánh không cấu hình). */
    IGNORED,
    /** Xử lý thất bại (sai chữ ký hoặc lỗi hệ thống). */
    FAILED
}
