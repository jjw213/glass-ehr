package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.lingala.zip4j.exception.ZipException;
import net.lingala.zip4j.io.inputstream.ZipInputStream;
import net.lingala.zip4j.model.LocalFileHeader;
import org.junit.jupiter.api.Test;

/** 해지 고객사 내보내기·파기(#181) 중 DB 없이 볼 수 있는 부분: 지우는 순서, 고객사 행 조건, 암호 zip, CSV. */
class TenantTerminationUnitTest {

    private static TenantDataTables.ForeignKey fk(String name, String child, String parent, String... nullable) {
        return new TenantDataTables.ForeignKey(name, child, parent, List.of(nullable));
    }

    @Test
    void 자식_테이블을_부모보다_먼저_지운다() {
        List<TenantDataTables.Step> plan = TenantDataTables.deletePlan(List.of("ENTER_COMPANY", "EMPLOYEE", "EMP_RRN",
                "BIZ_SITE"), List.of(fk("FK_EMP_SITE", "EMPLOYEE", "BIZ_SITE"), fk("FK_RRN_EMP", "EMP_RRN", "EMPLOYEE"),
                        fk("FK_SITE_ENTER", "BIZ_SITE", "ENTER_COMPANY"), fk("FK_EMP_SELF", "EMPLOYEE", "EMPLOYEE")));
        List<String> order = plan.stream().map(TenantDataTables.Step::table).toList();
        assertThat(plan).allMatch(s -> s instanceof TenantDataTables.Delete);
        assertThat(order).containsExactly("EMP_RRN", "EMPLOYEE", "BIZ_SITE", "ENTER_COMPANY");
    }

    @Test
    void 순환_참조는_NULL_로_비울_수_있는_FK_를_먼저_비워_끊는다() {
        List<TenantDataTables.Step> plan = TenantDataTables.deletePlan(List.of("A", "B"),
                List.of(fk("FK_A_B", "A", "B"), fk("FK_B_A", "B", "A", "A_ID")));
        assertThat(plan.get(0)).isEqualTo(new TenantDataTables.Nullify("B", "FK_B_A", List.of("A_ID")));
        assertThat(plan.subList(1, 3).stream().map(TenantDataTables.Step::table)).containsExactly("A", "B");
    }

    @Test
    void 끊을_수_없는_순환_참조면_파기하지_않는다() {
        assertThatThrownBy(() -> TenantDataTables.deletePlan(List.of("A", "B"),
                List.of(fk("FK_A_B", "A", "B"), fk("FK_B_A", "B", "A")))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 고객사_행_조건은_그_고객사_법인과_고객사_ID_만_고른다() {
        TenantDataTables.Where both = TenantDataTables.where(new TenantDataTables.Table("X", true, true), "T9",
                List.of("C1", "C2"));
        assertThat(both.sql()).isEqualTo("(enter_cd IN (?, ?) OR tenant_id = ?)");
        assertThat(both.args()).containsExactly("C1", "C2", "T9");
        assertThat(TenantDataTables.where(new TenantDataTables.Table("Y", true, false), "T9", List.of("C1")).sql())
                .isEqualTo("enter_cd IN (?)");
        // 법인이 없으면 법인별 테이블은 건드리지 않는다(빈 IN 으로 전체를 고르지 않음).
        assertThat(TenantDataTables.where(new TenantDataTables.Table("Y", true, false), "T9", List.of())).isNull();
        assertThat(TenantDataTables.KEEP).contains("TENANT", "OPS_AUDIT_LOG", "TENANT_EXPORT", "TENANT_DESTRUCTION_CERT");
    }

    @Test
    void 내보내기_zip_은_암호가_있어야_열리고_항목은_AES_로_암호화된다() throws IOException {
        String pw = TenantExportZip.newPassword();
        assertThat(pw).hasSize(TenantExportZip.PASSWORD_LENGTH).doesNotContainPattern("[0O1lI]");
        byte[] zip;
        try (TenantExportZip z = new TenantExportZip(pw)) {
            z.putText("tables/employee.csv", "a,b\r\n1,2\r\n");
            z.put("attachments/x/1_a.pdf", new byte[] { 1, 2, 3 });
            zip = z.finish();
        }
        Map<String, byte[]> entries = unzip(zip, pw);
        assertThat(entries.keySet()).containsExactly("tables/employee.csv", "attachments/x/1_a.pdf");
        assertThat(new String(entries.get("tables/employee.csv"), StandardCharsets.UTF_8)).isEqualTo("a,b\r\n1,2\r\n");
        assertThat(entries.get("attachments/x/1_a.pdf")).containsExactly(1, 2, 3);
        assertThatThrownBy(() -> unzip(zip, "wrong-password-0000")).isInstanceOf(ZipException.class);
    }

    @Test
    void CSV_칸은_RFC4180_따옴표_규칙을_따르고_첨부_이름은_경로를_벗어나지_않는다() {
        assertThat(TenantExportZip.csvLine(java.util.Arrays.asList("a", null, "b,c", "d\"e", "f\ng")))
                .isEqualTo("a,,\"b,c\",\"d\"\"e\",\"f\ng\"\r\n");
        assertThat(TenantExportZip.safeFileName("../../etc/passwd")).doesNotContain("/").doesNotStartWith(".");
        assertThat(TenantExportZip.safeFileName(null)).isEqualTo("file");
    }

    @Test
    void 비밀_열은_내보내지_않는다() {
        assertThat(List.of("PASSWORD_HASH", "TOTP_SECRET", "RRN_HASH", "TOKEN_HASH"))
                .allMatch(c -> TenantTerminationService.SECRET_COLUMN.matcher(c).matches());
        assertThat(List.of("EMP_NAME", "FILE_NAME", "SHA256", "RRN_MASKED"))
                .noneMatch(c -> TenantTerminationService.SECRET_COLUMN.matcher(c).matches());
    }

    static Map<String, byte[]> unzip(byte[] zip, String password) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), password.toCharArray())) {
            LocalFileHeader h;
            while ((h = in.getNextEntry()) != null) {
                assertThat(h.isEncrypted()).isTrue();
                out.put(h.getFileName(), in.readAllBytes());
            }
        }
        return out;
    }
}
