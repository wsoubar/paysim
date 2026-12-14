package com.paysim.shared.web;

import java.util.List;

/**
 * Envelope explícito de paginação, independente do tipo {@code Page} do
 * Spring Data (que não é um contrato público estável).
 */
public record PageResponse<T>(
        List<T> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext) {

    public static <T> PageResponse<T> of(
            List<T> items, int page, int size, long totalElements, int totalPages) {
        return new PageResponse<>(
                List.copyOf(items), page, size, totalElements, totalPages, page + 1 < totalPages);
    }
}
