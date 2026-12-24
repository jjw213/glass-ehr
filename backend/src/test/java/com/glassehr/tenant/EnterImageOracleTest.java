package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.tenant.EnterImageService.ImageException;
import com.glassehr.tenant.EnterImageService.LogView;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * V114(#370): 법인 이미지(로고·직인)를 Oracle 실DB에서 검증한다. 올리기·바꾸기·지우기와 기록(누가·언제), 법인 A(C001)
 * 세션이 법인 B(ZZIT1) 이미지·기록을 보지도 바꾸지도 못함을 본다. 실행 조건: {@code ORACLE_IT=true}. 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class EnterImageOracleTest {

    private static final String A = "C001";
    private static final String B = "ZZIT1";

    @Autowired
    private EnterImageService service;

    @Autowired
    private JdbcTemplate jdbc;

    private static byte[] png(int w, int h, int rgb) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, rgb);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @BeforeEach
    void 법인_B와_B의_직인을_넣는다() throws IOException {
        TenantIsolationTest.insertT002Company(jdbc, B, "IT 법인 가(예시)", "0000000094");
        service.upload(B, "SEAL", png(40, 40, 0x0000FF), "it-b", "198.51.100.2");
    }

    @Test
    void 올리고_바꾸고_지우면_현재_한_장과_직인_기록이_남는다() throws IOException {
        service.upload(A, "SEAL", png(30, 30, 0xFF0000), "it-a", "198.51.100.1");
        service.upload(A, "SEAL", png(50, 20, 0x00FF00), "it-a2", "198.51.100.1");

        assertThat(service.overview(A).images()).filteredOn(v -> v.kind().equals("SEAL")).singleElement()
                .satisfies(v -> {
                    assertThat(v.present()).isTrue();
                    assertThat(v.width()).isEqualTo(50);
                    assertThat(v.uploadedBy()).isEqualTo("it-a2");
                });
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(service.content(A, "SEAL").bytes()));
        assertThat(back.getRGB(0, 0) & 0xFFFFFF).isEqualTo(0x00FF00);

        service.delete(A, "SEAL", "it-a3", "198.51.100.1");
        assertThatThrownBy(() -> service.content(A, "SEAL")).isInstanceOfSatisfying(ImageException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));

        assertThat(service.overview(A).history()).filteredOn(l -> l.actedBy().startsWith("it-a"))
                .extracting(LogView::action, LogView::actedBy)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("DELETE", "it-a3"),
                        org.assertj.core.groups.Tuple.tuple("REPLACE", "it-a2"),
                        org.assertj.core.groups.Tuple.tuple("UPLOAD", "it-a"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM enter_image_log WHERE enter_cd = ? AND image_kind = 'SEAL'"
                + " AND client_ip = '198.51.100.1'", Integer.class, A)).isEqualTo(3);
    }

    /** 실제 로고 크기(수백 KB): 픽셀이 제각각이라 PNG 가 거의 압축되지 않는다. 작은 단색 그림만으로는 못 잡던 500(2026-12-24). */
    private static byte[] noisyPng(int w, int h, long seed) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        java.util.Random r = new java.util.Random(seed);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, r.nextInt(0x1000000));
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    @Test
    void 수백_KB_이미지도_올리고_바꿀_수_있다() throws IOException {
        byte[] first = noisyPng(400, 400, 1);
        byte[] second = noisyPng(380, 380, 2);
        assertThat(first.length).isGreaterThan(100_000);
        service.upload(A, "LOGO", first, "it-big", "198.51.100.1");
        service.upload(A, "LOGO", second, "it-big2", "198.51.100.1");

        byte[] back = service.content(A, "LOGO").bytes();
        assertThat(back.length).isGreaterThan(100_000);
        assertThat(ImageIO.read(new ByteArrayInputStream(back)).getWidth()).isEqualTo(380);
    }

    @Test
    void 법인_A_세션은_법인_B_이미지와_기록을_보지도_지우지도_못한다() throws IOException {
        jdbc.update("DELETE FROM enter_image WHERE enter_cd = ?", A);

        assertThatThrownBy(() -> service.content(A, "SEAL")).isInstanceOf(ImageException.class);
        assertThat(service.overview(A).images()).noneMatch(v -> v.present());
        assertThat(service.overview(A).history()).noneMatch(l -> l.actedBy().equals("it-b"));
        assertThatThrownBy(() -> service.delete(A, "SEAL", "it-a", null)).isInstanceOf(ImageException.class);

        // 법인 A 의 올리기는 A 행만 바꾼다.
        service.upload(A, "SEAL", png(10, 10, 0xFF0000), "it-a", null);
        BufferedImage b = ImageIO.read(new ByteArrayInputStream(service.content(B, "SEAL").bytes()));
        assertThat(b.getRGB(0, 0) & 0xFFFFFF).isEqualTo(0x0000FF);
        assertThat(service.overview(B).history()).extracting(LogView::actedBy).containsExactly("it-b");
    }

    @Test
    void DB는_없는_법인과_PNG_JPEG_밖의_형식을_거부한다() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO enter_image (enter_cd, image_kind, content, mime_type, width_px,"
                + " height_px, byte_size, sha256, uploaded_by, uploaded_at) VALUES ('ZZIT9', 'LOGO', HEXTORAW('00'),"
                + " 'image/png', 1, 1, 1, 'x', 'x', SYSTIMESTAMP)")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO enter_image (enter_cd, image_kind, content, mime_type, width_px,"
                + " height_px, byte_size, sha256, uploaded_by, uploaded_at) VALUES (?, 'LOGO', HEXTORAW('00'),"
                + " 'image/svg+xml', 1, 1, 1, 'x', 'x', SYSTIMESTAMP)", A))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
