package com.source2deploy.common.web.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * Tham số phân trang & sắp xếp chuẩn dùng chung cho các API query danh sách.
 */
public record PageQuery(
        @Min(value = 0, message = "{common.validation.page.min}") Integer page,
        @Min(value = 1, message = "{common.validation.size.range}")
        @Max(value = 100, message = "{common.validation.size.range}") Integer size,
        String sortBy,
        String direction
) {
    public int resolvedPage() {
        return page != null && page >= 0 ? page : 0;
    }

    public int resolvedSize() {
        if (size == null) return 20;
        return Math.min(100, Math.max(1, size));
    }

    public String resolvedSortBy(String defaultField) {
        return (sortBy != null && !sortBy.isBlank()) ? sortBy.trim() : defaultField;
    }

    public boolean isAscending() {
        return "ASC".equalsIgnoreCase(direction);
    }
}
