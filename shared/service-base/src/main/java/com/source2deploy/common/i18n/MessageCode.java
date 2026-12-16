package com.source2deploy.common.i18n;

/**
 * Chuẩn hóa mã thông điệp (code) trả về JSON và key tra cứu đa ngôn ngữ (i18n).
 * Mỗi microservice định nghĩa enum riêng implements interface này mà không cần sửa shared/service-base.
 */
public interface MessageCode {

    /** Mã ổn định dành cho Frontend / Machine (ví dụ: PROJECT_NOT_FOUND, DEPLOYMENT_INITIATED). */
    String code();

    /** Key tra cứu trong file properties (ví dụ: project.error.not_found). */
    String messageKey();
}
