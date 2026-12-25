package com.glassehr.tenant;

import java.time.LocalDate;

/** 모듈을 해지했다가 다시 구독하기 전 비어 있던 기간 [from, to](#430, V137 tenant_module_gap). */
public record ModuleGap(LocalDate from, LocalDate to) {

    public boolean contains(LocalDate d) {
        return !d.isBefore(from) && !d.isAfter(to);
    }
}
