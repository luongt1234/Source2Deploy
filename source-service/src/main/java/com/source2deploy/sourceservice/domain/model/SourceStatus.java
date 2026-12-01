package com.source2deploy.sourceservice.domain.model;

/**
 * Trạng thái vòng đời của một phiên nhận mã nguồn ({@link SourceSnapshot}).
 */
public enum SourceStatus {
    /** Đã tiếp nhận yêu cầu, đang chờ worker xử lý. */
    PENDING,
    /** Đang thực hiện clone/fetch mã nguồn từ repository. */
    FETCHING,
    /** Đã tải mã nguồn và đóng gói/lưu trữ thành công, sẵn sàng cho analyzer/build. */
    READY,
    /** Quá trình nhận mã nguồn thất bại (lỗi auth, sai branch, timeout,...). */
    FAILED,
    /** Workspace/artifact đã hết hạn lưu trữ và bị dọn dẹp. */
    EXPIRED
}
