package com.glassehr.payroll;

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
            rows.accept(row -> append(xml, row, firstAmount));
            part(zip, "xl/worksheets/sheet1.xml", xml.append("</sheetData></worksheet>").toString());
        }
        return bytes.toByteArray();
    }

    private static void append(StringBuilder xml, List<String> row, int firstAmount) {
        boolean header = xml.indexOf("<row>") < 0;
        xml.append("<row>");
        for (int i = 0; i < row.size(); i++) {
            String value = row.get(i);
            if (!header && i >= firstAmount && i < row.size() - 1 && !value.isEmpty()) {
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
