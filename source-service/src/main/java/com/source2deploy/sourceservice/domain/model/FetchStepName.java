package com.source2deploy.sourceservice.domain.model;

/**
 * Các bước chuẩn trong một lần nhận mã nguồn.
 */
public enum FetchStepName {
    /** Kiểm tra định dạng URL, branch và thông số đầu vào. */
    VALIDATE_URL,
    /** Lấy thông tin xác thực (OAuth token / deploy key) cho private repo. */
    RESOLVE_CREDENTIAL,
    /** Thực hiện git clone hoặc git fetch từ remote repository. */
    GIT_CLONE,
    /** Checkout đúng branch hoặc commit hash yêu cầu. */
    CHECKOUT_COMMIT,
    /** Đóng gói mã nguồn thành archive (.tar.gz) và tính checksum. */
    PACK_ARCHIVE,
    /** Đẩy archive/workspace lên nơi lưu trữ dùng chung (Shared Volume / S3). */
    UPLOAD_ARTIFACT
}
