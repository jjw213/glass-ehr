package com.glassehr.display;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.tenant.EnterImageService.ImageException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 배경 사진 처리(#391): EXIF 회전을 픽셀에 먼저 적용하고, 저장본에는 메타데이터(위치 정보)가 없다. */
class BackgroundPhotoProcessorTest {

    private static final int RED = 0xE01010;
    private static final int BLUE = 0x1010E0;

    private final BackgroundPhotoProcessor processor = new BackgroundPhotoProcessor(8 * 1024 * 1024, 2560);

    /** 왼쪽 절반 빨강, 오른쪽 절반 파랑인 가로 그림(카메라 센서 방향으로 저장된 세로 사진 흉내). */
    private static byte[] jpeg(int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, x < w / 2 ? RED : BLUE);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpeg", out);
        return out.toByteArray();
    }

    /** SOI 바로 뒤에 EXIF APP1(Orientation + GPS 위도, 가짜 좌표)을 끼운다. 휴대폰 사진과 같은 구조. */
    private static byte[] withExif(byte[] jpeg, int orientation) {
        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        writeAscii(tiff, "MM");
        u16(tiff, 42);
        u32(tiff, 8);
        // IFD0 (offset 8): 2 entries
        u16(tiff, 2);
        u16(tiff, 0x0112); u16(tiff, 3); u32(tiff, 1); u16(tiff, orientation); u16(tiff, 0);
        u16(tiff, 0x8825); u16(tiff, 4); u32(tiff, 1); u32(tiff, 38); // GPS IFD 포인터
        u32(tiff, 0);
        // GPS IFD (offset 38): GPSLatitude RATIONAL x3 at 56
        u16(tiff, 1);
        u16(tiff, 0x0002); u16(tiff, 5); u32(tiff, 3); u32(tiff, 56);
        u32(tiff, 0);
        u32(tiff, 12); u32(tiff, 1); u32(tiff, 34); u32(tiff, 1); u32(tiff, 56); u32(tiff, 1);
        writeAscii(tiff, "FAKE-GPS-MARK");
        byte[] t = tiff.toByteArray();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(jpeg, 0, 2);
        out.write(0xFF);
        out.write(0xE1);
        int len = 2 + 6 + t.length;
        out.write(len >> 8);
        out.write(len & 0xFF);
        writeAscii(out, "Exif");
        out.write(0);
        out.write(0);
        out.write(t, 0, t.length);
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream o, String s) {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        o.write(b, 0, b.length);
    }

    private static void u16(ByteArrayOutputStream o, int v) {
        o.write((v >> 8) & 0xFF);
        o.write(v & 0xFF);
    }

    private static void u32(ByteArrayOutputStream o, long v) {
        u16(o, (int) (v >> 16));
        u16(o, (int) (v & 0xFFFF));
    }

    private static boolean contains(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean reddish(int rgb) {
        return ((rgb >> 16) & 0xFF) > 150 && (rgb & 0xFF) < 100;
    }

    private static boolean bluish(int rgb) {
        return (rgb & 0xFF) > 150 && ((rgb >> 16) & 0xFF) < 100;
    }

    @Test
    void EXIF_회전값_6인_세로_사진은_바로_서고_저장본에_위치_정보가_없다() throws IOException {
        byte[] raw = withExif(jpeg(80, 40), 6);
        assertThat(BackgroundPhotoProcessor.exifOrientation(raw)).isEqualTo(6);
        assertThat(contains(raw, "FAKE-GPS-MARK".getBytes(StandardCharsets.US_ASCII))).isTrue();

        BackgroundPhotoProcessor.Processed p = processor.process(raw);

        // 시계 방향 90° → 가로 40, 세로 80. 원본 왼쪽(빨강)이 위, 오른쪽(파랑)이 아래.
        assertThat(p.width()).isEqualTo(40);
        assertThat(p.height()).isEqualTo(80);
        BufferedImage large = ImageIO.read(new ByteArrayInputStream(p.large()));
        assertThat(large.getWidth()).isEqualTo(40);
        assertThat(large.getHeight()).isEqualTo(80);
        assertThat(reddish(large.getRGB(20, 10))).isTrue();
        assertThat(bluish(large.getRGB(20, 70))).isTrue();
        for (byte[] saved : new byte[][] {p.large(), p.small()}) {
            assertThat(contains(saved, "Exif".getBytes(StandardCharsets.US_ASCII))).isFalse();
            assertThat(contains(saved, "FAKE-GPS-MARK".getBytes(StandardCharsets.US_ASCII))).isFalse();
            assertThat(contains(saved, new byte[] {(byte) 0xFF, (byte) 0xE1})).isFalse();
            assertThat(BackgroundPhotoProcessor.exifOrientation(saved)).isEqualTo(1);
        }
    }

    @Test
    void EXIF_회전값_8은_반시계_방향_3은_180도() throws IOException {
        BufferedImage ccw = ImageIO.read(new ByteArrayInputStream(processor.process(withExif(jpeg(80, 40), 8)).large()));
        assertThat(ccw.getWidth()).isEqualTo(40);
        assertThat(bluish(ccw.getRGB(20, 10))).isTrue();
        assertThat(reddish(ccw.getRGB(20, 70))).isTrue();

        BufferedImage flip = ImageIO.read(new ByteArrayInputStream(processor.process(withExif(jpeg(80, 40), 3)).large()));
        assertThat(flip.getWidth()).isEqualTo(80);
        assertThat(bluish(flip.getRGB(10, 20))).isTrue();
        assertThat(reddish(flip.getRGB(70, 20))).isTrue();
    }

    @Test
    void 회전값이_없으면_그대로() throws IOException {
        BackgroundPhotoProcessor.Processed p = processor.process(jpeg(80, 40));
        assertThat(p.width()).isEqualTo(80);
        assertThat(p.height()).isEqualTo(40);
    }

    @Test
    void 작은_것은_긴_변_1280_이하로_줄인다() throws IOException {
        BackgroundPhotoProcessor.Processed p = processor.process(jpeg(2000, 500));
        BufferedImage small = ImageIO.read(new ByteArrayInputStream(p.small()));
        assertThat(small.getWidth()).isEqualTo(BackgroundPhotoProcessor.SMALL_LONG_SIDE);
        assertThat(small.getHeight()).isEqualTo(320);
        assertThat(ImageIO.read(new ByteArrayInputStream(p.large())).getWidth()).isEqualTo(2000);
    }

    @Test
    void 긴_변_상한을_넘으면_픽셀을_풀기_전에_거부() throws IOException {
        BackgroundPhotoProcessor tight = new BackgroundPhotoProcessor(8 * 1024 * 1024, 100);
        assertThatThrownBy(() -> tight.process(jpeg(120, 10)))
                .isInstanceOfSatisfying(ImageException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getMessage()).contains("긴 변 100px");
                });
    }

    @Test
    void 용량_상한_PNG_JPEG가_아닌_파일_빈_파일은_거부() throws IOException {
        BackgroundPhotoProcessor tiny = new BackgroundPhotoProcessor(100, 2560);
        assertThatThrownBy(() -> tiny.process(jpeg(80, 40)))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE));
        ByteArrayOutputStream gif = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "gif", gif);
        assertThatThrownBy(() -> processor.process(gif.toByteArray()))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
        assertThatThrownBy(() -> processor.process("<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
        assertThatThrownBy(() -> processor.process(new byte[0]))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
