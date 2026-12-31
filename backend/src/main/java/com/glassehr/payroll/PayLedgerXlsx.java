package com.glassehr.payroll;

import com.glassehr.payroll.PayLedgerComparison.Amounts;
import com.glassehr.payroll.PayLedgerComparison.Person;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.web.util.HtmlUtils;

/** CSV와 같은 열의 단일 시트. 사번·사용자 입력은 수식으로 해석하지 않는 inlineStr로 둔다. */
final class PayLedgerXlsx {
    private static final java.util.regex.Pattern CONTROL = java.util.regex.Pattern.compile("[\\p{Cc}&&[^\\t\\n\\r]]");
    private static final String REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String SHEET = "http://schemas.openxmlformats.org/spreadsheetml/2006/main";

    static byte[] render(PayLedgerService.Ledger ledger) throws IOException {
        return render("급여대장", 8, out -> PayLedgerService.exportRows(ledger, out::accept, v -> v == null ? "" : v));
    }

    static byte[] render(String title, int firstAmount,
            java.util.function.Consumer<java.util.function.Consumer<List<String>>> rows) throws IOException {
        return workbook(title, xml -> rows.accept(row -> append(xml, row, firstAmount, row.size() - 1)));
    }

    static byte[] comparison(PayLedgerComparison report, long id, long baseId) throws IOException {
        return workbook("급여대장", xml -> {
            append(xml, List.of("현재 사번", "현재 성명", "현재 부서", "비교 사번", "비교 성명", "비교 부서",
                    "사원 구분", "항목 구분", "코드", "현재 항목", "비교 항목", "상태",
                    "현재 차수 #" + id, "비교 차수 #" + baseId, "증감"), 12, 15);
            for (var row : report.rows()) {
                Person c = row.current(), b = row.base();
                var prefix = java.util.Arrays.asList(c == null ? "" : c.empNo(), c == null ? "" : c.empName(),
                        c == null ? "" : c.deptName(), b == null ? "" : b.empNo(), b == null ? "" : b.empName(),
                        b == null ? "" : b.deptName(), status(c, b));
                summary(xml, prefix, c == null ? null : c.amounts(), b == null ? null : b.amounts(), row.delta());
                for (var item : row.items()) {
                    var cells = new java.util.ArrayList<>(prefix);
                    cells.addAll(java.util.Arrays.asList("PAY".equals(item.kind()) ? "지급" : "공제", item.itemCode(),
                            item.currentName(), item.baseName(), status(item.current(), item.base()),
                            number(item.current()), number(item.base()), Long.toString(item.delta())));
                    append(xml, cells, 12, 15);
                }
            }
            summary(xml, List.of("전체", "", "", "", "", "", report.reconciled() ? "대사 일치" : "대사 불일치"),
                    report.current(), report.base(), report.delta());
        });
    }

    private static String number(Long value) {
        return value == null ? "" : value.toString();
    }

    private static String status(Object current, Object base) {
        return current == null ? "제외" : base == null ? "신규" : "공통";
    }

    private static void summary(StringBuilder xml, List<String> prefix, Amounts current, Amounts base, Amounts delta) {
        totals(xml, prefix, "지급 합계", current, base, delta, Amounts::gross);
        totals(xml, prefix, "공제 합계", current, base, delta, Amounts::deduction);
        totals(xml, prefix, "실지급", current, base, delta, Amounts::net);
    }

    private static void totals(StringBuilder xml, List<String> prefix, String label, Amounts current, Amounts base,
            Amounts delta, java.util.function.ToLongFunction<Amounts> value) {
        var cells = new java.util.ArrayList<>(prefix);
        cells.addAll(List.of(label, "", "", "", "", current == null ? "" : Long.toString(value.applyAsLong(current)),
                base == null ? "" : Long.toString(value.applyAsLong(base)), Long.toString(value.applyAsLong(delta))));
        append(xml, cells, 12, 15);
    }

    private static byte[] workbook(String title, java.util.function.Consumer<StringBuilder> write) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            part(zip, "[Content_Types].xml", """
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                      <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                    </Types>""");
            part(zip, "_rels/.rels", relation("officeDocument", "xl/workbook.xml"));
            part(zip, "xl/_rels/workbook.xml.rels", relation("worksheet", "worksheets/sheet1.xml"));
            part(zip, "xl/workbook.xml", """
                    <workbook xmlns="%s" xmlns:r="%s"><sheets>
                      <sheet name="%s" sheetId="1" r:id="rId1"/>
                    </sheets></workbook>""".formatted(SHEET, REL, title));
            var xml = new StringBuilder("<worksheet xmlns=\"" + SHEET + "\"><sheetData>");
            write.accept(xml);
            part(zip, "xl/worksheets/sheet1.xml", xml.append("</sheetData></worksheet>").toString());
        }
        return bytes.toByteArray();
    }

    private static void append(StringBuilder xml, List<String> row, int start, int end) {
        boolean header = xml.indexOf("<row>") < 0;
        xml.append("<row>");
        for (int i = 0; i < row.size(); i++) {
            String value = java.util.Objects.toString(row.get(i), "");
            if (!header && i >= start && i < end && !value.isEmpty()) {
                xml.append("<c><v>").append(value).append("</v></c>");
            } else {
                xml.append("<c t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        .append(HtmlUtils.htmlEscape(CONTROL.matcher(value).replaceAll(""), "UTF-8"))
                        .append("</t></is></c>");
            }
        }
        xml.append("</row>");
    }

    private static String relation(String type, String target) {
        return """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="%s/%s" Target="%s"/>
                </Relationships>""".formatted(REL, type, target);
    }

    private static void part(ZipOutputStream zip, String path, String xml) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(xml.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
