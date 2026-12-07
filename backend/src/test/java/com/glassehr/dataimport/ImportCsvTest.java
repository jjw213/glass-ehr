package com.glassehr.dataimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 가져오기 CSV 읽기(#20 의 EmployeeImportCsv 를 #206 공통 부품으로 옮김). */
class ImportCsvTest {

    @Test
    void CSV_따옴표_안의_쉼표와_줄바꿈() {
        List<List<String>> t = ImportCsv.parse("a,\"b,\"\"c\"\"\nd\",e\r\nf\rg");
        assertThat(t).containsExactly(List.of("a", "b,\"c\"\nd", "e"), List.of("f"), List.of("g"));
    }

    @Test
    void 닫히지_않은_따옴표는_파일_오류() {
        assertThatThrownBy(() -> ImportCsv.parse("a,\"b\r\nc,d\r\n"))
                .isInstanceOf(ImportCsv.MalformedCsvException.class);
    }
}
