package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.tenant.EnterImageService.ImageException;
import com.glassehr.tenant.EnterImageService.ImageView;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** 법인 이미지(#370): 형식(매직 바이트)·크기·가로세로 검증, 다시 인코딩(메타데이터 제거), 올리기·바꾸기·지우기 기록. */
class EnterImageServiceTest {

    private static final String A = "C001";
    private static final String ACTOR = "admin01";
    private static final String IP = "203.0.113.7";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2099-06-01T00:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDateTime NOW = LocalDateTime.of(2099, 6, 1, 9, 0);

    private final EnterImageStore store = mock(EnterImageStore.class);
    private final EnterImageService service = new EnterImageService(store, 200_000, 400, 300, CLOCK);

    private static byte[] image(String format, int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h / 2; y++) {
            for (int x = 0; x < w / 2; x++) {
                img.setRGB(x, y, 0xFF0000);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }

    /** PNG 의 IEND 앞에 tEXt 청크(메타데이터)를 끼워 넣는다. */
    private static byte[] withTextChunk(byte[] png, String text) {
        byte[] type = "tEXt".getBytes(StandardCharsets.US_ASCII);
        byte[] data = ("Comment\0" + text).getBytes(StandardCharsets.ISO_8859_1);
        CRC32 crc = new CRC32();
        crc.update(type);
        crc.update(data);
        ByteBuffer chunk = ByteBuffer.allocate(12 + data.length);
        chunk.putInt(data.length).put(type).put(data).putInt((int) crc.getValue());
        int iend = png.length - 12;
        byte[] out = new byte[png.length + chunk.capacity()];
        System.arraycopy(png, 0, out, 0, iend);
        System.arraycopy(chunk.array(), 0, out, iend, chunk.capacity());
        System.arraycopy(png, iend, out, iend + chunk.capacity(), 12);
        return out;
    }

    private static boolean contains(byte[] hay, byte[] needle) {
        for (int i = 0; i + needle.length <= hay.length; i++) {
            if (Arrays.equals(hay, i, i + needle.length, needle, 0, needle.length)) {
                return true;
            }
        }
        return false;
    }

    private static void assertRejected(Runnable r, HttpStatus status, String message) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(ImageException.class, e -> {
            assertThat(e.status()).isEqualTo(status);
            assertThat(e.getMessage()).contains(message);
        });
    }

    @Test
    void PNG_로고를_처음_올리면_다시_인코딩해_저장하고_UPLOAD_기록() throws IOException {
        byte[] raw = withTextChunk(image("png", 120, 60), "fake-secret-gps");
        assertThat(ImageIO.read(new ByteArrayInputStream(raw))).isNotNull();

        ImageView v = service.upload(A, "logo", raw, ACTOR, IP);

        assertThat(v.kind()).isEqualTo("LOGO");
        assertThat(v.mimeType()).isEqualTo("image/png");
        assertThat(v.width()).isEqualTo(120);
        assertThat(v.height()).isEqualTo(60);
        assertThat(v.uploadedAt()).isEqualTo(NOW);
        ArgumentCaptor<byte[]> saved = ArgumentCaptor.forClass(byte[].class);
        verify(store).upsert(eq(A), eq("LOGO"), eq("image/png"), eq(120), eq(60), saved.capture(), anyString(),
                eq(ACTOR), eq(NOW));
        byte[] clean = saved.getValue();
        // 메타데이터(tEXt)는 버려지고 그림은 그대로
        assertThat(contains(clean, "fake-secret-gps".getBytes(StandardCharsets.ISO_8859_1))).isFalse();
        BufferedImage back = ImageIO.read(new ByteArrayInputStream(clean));
        assertThat(back.getRGB(10, 10) & 0xFFFFFF).isEqualTo(0xFF0000);
        verify(store).insertLog(eq(A), eq("LOGO"), eq("UPLOAD"), eq(EnterImageService.sha256(clean)),
                eq((long) clean.length), eq(ACTOR), eq(NOW), eq(IP));
    }

    @Test
    void 이미_있는_직인을_JPEG로_바꾸면_REPLACE_기록() throws IOException {
        when(store.lockExisting(A, "SEAL")).thenReturn(true);
        ImageView v = service.upload(A, "SEAL", image("jpeg", 80, 80), ACTOR, IP);

        assertThat(v.mimeType()).isEqualTo("image/jpeg");
        verify(store).upsert(eq(A), eq("SEAL"), eq("image/jpeg"), eq(80), eq(80), any(), anyString(), eq(ACTOR),
                eq(NOW));
        verify(store).insertLog(eq(A), eq("SEAL"), eq("REPLACE"), anyString(), anyLong(), eq(ACTOR), eq(NOW), eq(IP));
    }

    @Test
    void SVG는_거부() {
        byte[] svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><script>alert(1)</script></svg>"
                .getBytes(StandardCharsets.UTF_8);
        assertRejected(() -> service.upload(A, "LOGO", svg, ACTOR, IP), HttpStatus.UNSUPPORTED_MEDIA_TYPE, "PNG·JPG");
        verify(store, never()).upsert(anyString(), anyString(), anyString(), anyInt(), anyInt(), any(), anyString(),
                anyString(), any());
    }

    @Test
    void GIF처럼_PNG_JPEG가_아닌_그림은_파일_이름과_상관없이_거부() throws IOException {
        byte[] gif = image("gif", 10, 10);
        assertRejected(() -> service.upload(A, "LOGO", gif, ACTOR, IP), HttpStatus.UNSUPPORTED_MEDIA_TYPE, "PNG·JPG");
    }

    @Test
    void 머리만_PNG이고_몸통이_깨진_파일은_거부() {
        byte[] fake = Arrays.copyOf(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}, 64);
        assertRejected(() -> service.upload(A, "LOGO", fake, ACTOR, IP), HttpStatus.BAD_REQUEST, "읽을 수 없어요");
    }

    @Test
    void 크기_상한을_넘으면_거부() throws IOException {
        byte[] big = Arrays.copyOf(image("png", 10, 10), 200_001);
        assertRejected(() -> service.upload(A, "SEAL", big, ACTOR, IP), HttpStatus.PAYLOAD_TOO_LARGE, "직인");
    }

    @Test
    void 가로_세로_상한을_넘으면_거부() throws IOException {
        byte[] wide = image("png", 401, 10);
        byte[] tall = image("png", 10, 301);
        assertRejected(() -> service.upload(A, "LOGO", wide, ACTOR, IP), HttpStatus.BAD_REQUEST, "401×10px");
        assertRejected(() -> service.upload(A, "LOGO", tall, ACTOR, IP), HttpStatus.BAD_REQUEST, "10×301px");
        assertThat(service.upload(A, "LOGO", image("png", 400, 300), ACTOR, IP).width()).isEqualTo(400);
    }

    @Test
    void 빈_파일과_없는_종류는_거부() {
        assertRejected(() -> service.upload(A, "LOGO", new byte[0], ACTOR, IP), HttpStatus.BAD_REQUEST, "빈 파일");
        assertRejected(() -> service.upload(A, "STAMP", new byte[] {1}, ACTOR, IP), HttpStatus.NOT_FOUND, "STAMP");
    }

    @Test
    void 지우면_DELETE_기록_없으면_404() {
        when(store.delete(A, "SEAL")).thenReturn(1);
        service.delete(A, "seal", ACTOR, IP);
        verify(store).insertLog(eq(A), eq("SEAL"), eq("DELETE"), isNull(), isNull(), eq(ACTOR), eq(NOW), eq(IP));

        when(store.delete(A, "LOGO")).thenReturn(0);
        assertRejected(() -> service.delete(A, "LOGO", ACTOR, IP), HttpStatus.NOT_FOUND, "로고");
        verify(store, never()).insertLog(eq(A), eq("LOGO"), anyString(), any(), any(), anyString(), any(), any());
    }

    @Test
    void 본문_조회는_그_법인_것만_찾는다() {
        when(store.content(A, "LOGO")).thenReturn(java.util.Optional.empty());
        assertRejected(() -> service.content(A, "LOGO"), HttpStatus.NOT_FOUND, "로고");
        verify(store).content(A, "LOGO");
    }
}
