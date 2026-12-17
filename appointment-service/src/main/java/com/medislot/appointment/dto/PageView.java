package com.medislot.appointment.dto;

import java.util.List;
import org.springframework.data.domain.Page;

public record PageView<T>(List<T> items, int page, int size, long totalElements) {
    public static <T> PageView<T> from(Page<T> page) {
        return new PageView<>(page.getContent(), page.getNumber(), page.getSize(), page.getTotalElements());
    }
}
