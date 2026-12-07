package com.source2deploy.common.web.response;

import java.util.List;

/**
 * Chuẩn hóa kết quả phân trang dùng chung cho các endpoint danh sách.
 */
public record PageResponse<T>(
        List<T> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext,
        boolean hasPrevious
) {
    public static <T> PageResponse<T> of(List<T> items, int page, int size, long totalElements) {
        int safeSize = Math.max(1, size);
        int totalPages = (int) Math.ceil((double) totalElements / safeSize);
        return new PageResponse<>(
                items != null ? List.copyOf(items) : List.of(),
                page,
                safeSize,
                totalElements,
                totalPages,
                page + 1 < totalPages,
                page > 0
        );
    }
}
