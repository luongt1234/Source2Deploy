package com.source2deploy.sourceservice.domain.model;

/**
 * Trạng thái thực thi của từng bước trong quá trình nhận mã nguồn.
 */
public enum FetchStepStatus {
    /** Chờ thực thi. */
    PENDING,
    /** Đang chạy. */
    RUNNING,
    /** Hoàn thành thành công. */
    SUCCEEDED,
    /** Thất bại tại bước này. */
    FAILED,
    /** Bỏ qua (VD: public repo nên bỏ qua bước lấy credential). */
    SKIPPED
}
