package com.glassehr.display;

import com.glassehr.tenant.EnterImageService;
import com.glassehr.tenant.EnterImageService.Format;
import com.glassehr.tenant.EnterImageService.ImageException;
import java.awt.image.BufferedImage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 배경 사진(#391) 검사·다시 인코딩. 법인 이미지(#370 {@link EnterImageService})의 검사를 그대로 쓴다:
 * PNG·JPEG 만(매직 바이트로 판정), 픽셀을 풀기 전에 머리의 가로세로 확인, 메타데이터 없이 다시 인코딩.
 * <ol>
 *   <li>휴대폰 사진의 EXIF 회전값(Orientation)을 읽어 <b>먼저 픽셀에 적용</b>한다. 메타데이터를 먼저 지우면 회전값도 사라져
 *       세로 사진이 눕는다.</li>
 *   <li>그다음 픽셀만 JPEG 로 다시 써서 EXIF 전체(위치 정보 포함)를 버린다.</li>
 *   <li>큰 것(PC, 받은 크기 그대로 = 긴 변 상한 이하)·작은 것(휴대폰, 긴 변 {@link #SMALL_LONG_SIDE} 이하) 두 장.</li>
 * </ol>
 * 상한(glassehr.background-photo.*)은 법정 수치가 아니라 운영 값이다. 브라우저가 올리기 전에 긴 변 2560px 이하로 줄이므로
 * 서버는 같은 값을 다시 검사한다(줄이지 않은 요청 거부).
 */
@Component
public class BackgroundPhotoProcessor {

    /** 휴대폰용 작은 사진의 긴 변. 휴대폰 화면(세로 약 900~1000 CSS px, 고밀도 화면 고려)에 충분한 크기. 운영 값. */
    static final int SMALL_LONG_SIDE = 1280;
    /** 배경 사진 JPEG 품질. 화면 배경용이라 로고(0.92)보다 낮게 둔다. */
    private static final float JPEG_QUALITY = 0.85f;
    private static final String LABEL = "배경 사진";

    /** 다시 인코딩한 두 장. width·height 는 큰 것 기준(회전 적용 뒤). */
    public record Processed(byte[] large, byte[] small, int width, int height) {
    }

    private final long maxBytes;
    private final int maxLongSide;

    @Autowired
    public BackgroundPhotoProcessor(@Value("${glassehr.background-photo.max-bytes:8388608}") long maxBytes,
            @Value("${glassehr.background-photo.max-long-side:2560}") int maxLongSide) {
        this.maxBytes = maxBytes;
        this.maxLongSide = maxLongSide;
    }

    public long maxBytes() {
        return maxBytes;
    }

    public int maxLongSide() {
        return maxLongSide;
    }

    public Processed process(byte[] raw) {
        if (raw == null || raw.length == 0) {
            throw new ImageException(HttpStatus.BAD_REQUEST, "빈 파일은 올릴 수 없어요");
        }
        if (raw.length > maxBytes) {
            throw new ImageException(HttpStatus.PAYLOAD_TOO_LARGE,
                    LABEL + "은 " + (maxBytes / (1024 * 1024)) + "MB 이하만 올릴 수 있어요");
        }
        Format format = Format.detect(raw).orElseThrow(() -> new ImageException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                LABEL + "은 PNG·JPG 파일만 올릴 수 있어요"));
        // 회전값은 메타데이터를 버리기 전에(다시 인코딩 전에) 원본에서 읽는다.
        int orientation = format == Format.JPEG ? exifOrientation(raw) : 1;
        BufferedImage img = EnterImageService.decode(raw, format, (w, h) -> {
            if (Math.max(w, h) > maxLongSide) {
                throw new ImageException(HttpStatus.BAD_REQUEST, LABEL + "은 긴 변 " + maxLongSide
                        + "px 이하만 올릴 수 있어요(올린 사진 " + w + "×" + h + "px)");
            }
        }, () -> new ImageException(HttpStatus.BAD_REQUEST, LABEL + " 파일을 읽을 수 없어요. 다른 PNG·JPG 파일로 올려 주세요"));
        BufferedImage upright = orient(img, orientation);
        byte[] large = EnterImageService.encode(upright, Format.JPEG, JPEG_QUALITY);
        if (large.length > maxBytes) {
            throw new ImageException(HttpStatus.PAYLOAD_TOO_LARGE, LABEL + "이 다시 저장하면 너무 커요. 더 작은 사진으로 올려 주세요");
        }
        byte[] small = EnterImageService.encode(shrink(upright, SMALL_LONG_SIDE), Format.JPEG, JPEG_QUALITY);
        return new Processed(large, small, upright.getWidth(), upright.getHeight());
    }

    /**
     * JPEG 의 EXIF(APP1 "Exif\0\0" → TIFF IFD0) Orientation(태그 0x0112) 값. 없거나 깨졌으면 1(그대로).
     * 값 뜻은 EXIF 2.3 규격의 Orientation 정의를 따른다(1=그대로, 6=시계 방향 90° 돌려 보기 등).
     */
    static int exifOrientation(byte[] b) {
        int i = 2;
        while (i + 4 <= b.length) {
            if ((b[i] & 0xFF) != 0xFF) {
                return 1;
            }
            int marker = b[i + 1] & 0xFF;
            if (marker == 0xFF) {
                i++;
                continue;
            }
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                i += 2;
                continue;
            }
            if (marker == 0xDA || marker == 0xD9) {
                return 1; // 그림 데이터 시작: 그 앞에 EXIF 가 없었다.
            }
            int len = u16(b, i + 2, false);
            if (len < 2 || i + 2 + len > b.length) {
                return 1;
            }
            if (marker == 0xE1 && len >= 16 && b[i + 4] == 'E' && b[i + 5] == 'x' && b[i + 6] == 'i' && b[i + 7] == 'f'
                    && b[i + 8] == 0 && b[i + 9] == 0) {
                return tiffOrientation(b, i + 10, i + 2 + len);
            }
            i += 2 + len;
        }
        return 1;
    }

    private static int tiffOrientation(byte[] b, int start, int end) {
        boolean le;
        if (b[start] == 'I' && b[start + 1] == 'I') {
            le = true;
        } else if (b[start] == 'M' && b[start + 1] == 'M') {
            le = false;
        } else {
            return 1;
        }
        if (u16(b, start + 2, le) != 42) {
            return 1;
        }
        long ifd = u32(b, start + 4, le);
        if (ifd < 8 || start + ifd + 2 > end) {
            return 1;
        }
        int p = start + (int) ifd;
        int count = u16(b, p, le);
        for (int k = 0; k < count; k++) {
            int e = p + 2 + 12 * k;
            if (e + 12 > end) {
                return 1;
            }
            if (u16(b, e, le) == 0x0112) {
                int value = u16(b, e + 8, le); // SHORT 한 개는 값 칸 앞 2바이트에 들어 있다.
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }

    private static int u16(byte[] b, int i, boolean le) {
        int a = b[i] & 0xFF;
        int c = b[i + 1] & 0xFF;
        return le ? a | (c << 8) : (a << 8) | c;
    }

    private static long u32(byte[] b, int i, boolean le) {
        long hi = u16(b, le ? i + 2 : i, le);
        long lo = u16(b, le ? i : i + 2, le);
        return (hi << 16) | lo;
    }

    /** EXIF Orientation 을 픽셀에 적용해 바로 선 그림을 만든다. 5~8 은 가로세로가 바뀐다. */
    static BufferedImage orient(BufferedImage src, int orientation) {
        int w = src.getWidth();
        int h = src.getHeight();
        int[] in = src.getRGB(0, 0, w, h, null, 0, w);
        if (orientation <= 1 || orientation > 8) {
            BufferedImage same = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            same.setRGB(0, 0, w, h, in, 0, w);
            return same;
        }
        boolean swap = orientation >= 5;
        int dw = swap ? h : w;
        int dh = swap ? w : h;
        int[] out = new int[dw * dh];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int dx;
                int dy;
                switch (orientation) {
                    case 2 -> { dx = w - 1 - x; dy = y; }          // 좌우 뒤집기
                    case 3 -> { dx = w - 1 - x; dy = h - 1 - y; }  // 180°
                    case 4 -> { dx = x; dy = h - 1 - y; }          // 위아래 뒤집기
                    case 5 -> { dx = y; dy = x; }                  // 주대각선 뒤집기
                    case 6 -> { dx = h - 1 - y; dy = x; }          // 시계 방향 90°
                    case 7 -> { dx = h - 1 - y; dy = w - 1 - x; }  // 부대각선 뒤집기
                    default -> { dx = y; dy = w - 1 - x; }         // 8: 반시계 방향 90°
                }
                out[dy * dw + dx] = in[y * w + x];
            }
        }
        BufferedImage dst = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_RGB);
        dst.setRGB(0, 0, dw, dh, out, 0, dw);
        return dst;
    }

    /** 긴 변이 {@code longSide} 를 넘으면 상자 평균으로 줄인다(그래픽 환경 없이 픽셀 계산). */
    static BufferedImage shrink(BufferedImage src, int longSide) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        if (Math.max(sw, sh) <= longSide) {
            return src;
        }
        int dw = sw >= sh ? longSide : Math.max(1, (int) ((long) sw * longSide / sh));
        int dh = sh > sw ? longSide : Math.max(1, (int) ((long) sh * longSide / sw));
        int[] in = src.getRGB(0, 0, sw, sh, null, 0, sw);
        int[] out = new int[dw * dh];
        for (int dy = 0; dy < dh; dy++) {
            int y0 = (int) ((long) dy * sh / dh);
            int y1 = Math.max(y0 + 1, (int) ((long) (dy + 1) * sh / dh));
            for (int dx = 0; dx < dw; dx++) {
                int x0 = (int) ((long) dx * sw / dw);
                int x1 = Math.max(x0 + 1, (int) ((long) (dx + 1) * sw / dw));
                long r = 0;
                long g = 0;
                long bl = 0;
                for (int y = y0; y < y1; y++) {
                    for (int x = x0; x < x1; x++) {
                        int c = in[y * sw + x];
                        r += (c >> 16) & 0xFF;
                        g += (c >> 8) & 0xFF;
                        bl += c & 0xFF;
                    }
                }
                long n = (long) (y1 - y0) * (x1 - x0);
                out[dy * dw + dx] = (int) ((r / n) << 16 | (g / n) << 8 | (bl / n));
            }
        }
        BufferedImage dst = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_RGB);
        dst.setRGB(0, 0, dw, dh, out, 0, dw);
        return dst;
    }
}
