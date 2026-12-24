package com.glassehr.tenant;

import com.glassehr.tenant.EnterImageStore.Content;
import com.glassehr.tenant.EnterImageStore.LogRow;
import com.glassehr.tenant.EnterImageStore.Meta;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 법인 이미지(회사 로고·직인) 올리기·바꾸기·지우기·조회(#370).
 * <ul>
 *   <li>받는 형식은 PNG·JPEG 뿐이다. 올린 쪽이 보낸 Content-Type·파일 이름은 믿지 않고 파일 머리(매직 바이트)로 판정한다.
 *       SVG 는 스크립트가 들어갈 수 있어 받지 않는다(매직 바이트가 없어 자연히 거부된다).</li>
 *   <li>크기·가로세로 상한(운영 설정 glassehr.enter-image.*)을 넘으면 거부한다. 가로세로는 픽셀을 풀기 전에
 *       머리만 읽어 확인한다(작은 파일이 거대한 그림으로 풀리는 압축 폭탄 방지).</li>
 *   <li>저장 전에 같은 형식으로 다시 인코딩한다. 원본의 메타데이터(EXIF 위치·텍스트 청크·ICC 등)는 버려진다.</li>
 *   <li>올리기·바꾸기·지우기는 enter_image_log 에 누가·언제 남긴다. 직인은 위변조에 쓰일 수 있어 감사 기록이 필요하다.</li>
 * </ul>
 * 법인은 언제나 부르는 쪽이 세션에서 꺼낸 값이다(다른 법인 이미지는 볼 수도 바꿀 수도 없다).
 */
@Service
public class EnterImageService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 화면에 보이는 기록 건수(최근 것부터). */
    static final int LOG_LIMIT = 50;
    /** JPEG 다시 인코딩 품질. 인쇄용 로고·직인이 뭉개지지 않을 정도로 높게 둔다. */
    private static final float JPEG_QUALITY = 0.92f;

    /** 이미지 종류. 화면·DB 값과 같다. */
    public enum Kind {
        LOGO("로고"), SEAL("직인");

        final String label;

        Kind(String label) {
            this.label = label;
        }

        static Kind parse(String value) {
            try {
                return Kind.valueOf(value.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException | NullPointerException e) {
                throw new ImageException(HttpStatus.NOT_FOUND, "없는 이미지 종류예요: " + value);
            }
        }
    }

    /** 받는 형식. 매직 바이트로만 판정한다. */
    public enum Format {
        PNG("image/png", "png", new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A}),
        JPEG("image/jpeg", "jpeg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF});

        public final String mimeType;
        final String imageIoName;
        private final byte[] magic;

        Format(String mimeType, String imageIoName, byte[] magic) {
            this.mimeType = mimeType;
            this.imageIoName = imageIoName;
            this.magic = magic;
        }

        public static Optional<Format> detect(byte[] b) {
            for (Format f : values()) {
                if (b.length >= f.magic.length && Arrays.equals(b, 0, f.magic.length, f.magic, 0, f.magic.length)) {
                    return Optional.of(f);
                }
            }
            return Optional.empty();
        }
    }

    public static class ImageException extends RuntimeException {
        private final HttpStatus status;

        public ImageException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    /** 종류별 현재 상태. 없으면 present=false 이고 나머지는 null. */
    public record ImageView(String kind, String label, boolean present, String mimeType, Integer width, Integer height,
            Long byteSize, String uploadedBy, LocalDateTime uploadedAt) {
    }

    public record LogView(long logId, String kind, String label, String action, Long byteSize, String actedBy,
            LocalDateTime actedAt) {
    }

    public record Overview(List<ImageView> images, List<LogView> history, long maxBytes, int maxWidth, int maxHeight) {
    }

    private final EnterImageStore store;
    private final long maxBytes;
    private final int maxWidth;
    private final int maxHeight;
    private final Clock clock;

    @Autowired
    public EnterImageService(EnterImageStore store,
            @Value("${glassehr.enter-image.max-bytes:1048576}") long maxBytes,
            @Value("${glassehr.enter-image.max-width:2000}") int maxWidth,
            @Value("${glassehr.enter-image.max-height:2000}") int maxHeight) {
        this(store, maxBytes, maxWidth, maxHeight, Clock.system(SEOUL));
    }

    EnterImageService(EnterImageStore store, long maxBytes, int maxWidth, int maxHeight, Clock clock) {
        this.store = store;
        this.maxBytes = maxBytes;
        this.maxWidth = maxWidth;
        this.maxHeight = maxHeight;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Overview overview(String enterCd) {
        List<Meta> metas = store.list(enterCd);
        List<ImageView> images = Arrays.stream(Kind.values()).map(k -> metas.stream()
                .filter(m -> m.kind().equals(k.name())).findFirst()
                .map(m -> new ImageView(k.name(), k.label, true, m.mimeType(), m.width(), m.height(), m.byteSize(),
                        m.uploadedBy(), m.uploadedAt()))
                .orElseGet(() -> new ImageView(k.name(), k.label, false, null, null, null, null, null, null)))
                .toList();
        List<LogView> history = store.logs(enterCd, LOG_LIMIT).stream().map(this::logView).toList();
        return new Overview(images, history, maxBytes, maxWidth, maxHeight);
    }

    /**
     * 현재 이미지 본문. 화면 미리보기(관리 권한)와 문서 출력(재직·경력증명서 등, 서버 안에서 직접 부름)이 쓴다.
     * 없으면 404.
     */
    @Transactional(readOnly = true)
    public Content content(String enterCd, String kind) {
        Kind k = Kind.parse(kind);
        return store.content(enterCd, k.name())
                .orElseThrow(() -> new ImageException(HttpStatus.NOT_FOUND, "등록된 " + k.label + " 이미지가 없어요"));
    }

    /** 문서 출력용(#371): 현재 이미지 본문, 없으면 빈 값(빈 자리로 출력한다). */
    @Transactional(readOnly = true)
    public Optional<Content> find(String enterCd, Kind kind) {
        return store.content(enterCd, kind.name());
    }

    @Transactional
    public ImageView upload(String enterCd, String kind, byte[] raw, String actor, String clientIp) {
        Kind k = Kind.parse(kind);
        if (raw == null || raw.length == 0) {
            throw new ImageException(HttpStatus.BAD_REQUEST, "빈 파일은 올릴 수 없어요");
        }
        if (raw.length > maxBytes) {
            throw new ImageException(HttpStatus.PAYLOAD_TOO_LARGE, k.label + " 이미지는 " + sizeText(maxBytes) + " 이하만 올릴 수 있어요");
        }
        Format format = Format.detect(raw).orElseThrow(() -> new ImageException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                k.label + " 이미지는 PNG·JPG 파일만 올릴 수 있어요"));
        Encoded enc = reencode(raw, format, k);
        byte[] clean = enc.bytes();
        String sha = sha256(clean);
        LocalDateTime now = LocalDateTime.now(clock);
        boolean existed = store.lockExisting(enterCd, k.name());
        store.upsert(enterCd, k.name(), format.mimeType, enc.width(), enc.height(), clean, sha, actor, now);
        store.insertLog(enterCd, k.name(), existed ? "REPLACE" : "UPLOAD", sha, (long) clean.length, actor, now, clientIp);
        return new ImageView(k.name(), k.label, true, format.mimeType, enc.width(), enc.height(),
                (long) clean.length, actor, now);
    }

    @Transactional
    public void delete(String enterCd, String kind, String actor, String clientIp) {
        Kind k = Kind.parse(kind);
        if (store.delete(enterCd, k.name()) == 0) {
            throw new ImageException(HttpStatus.NOT_FOUND, "등록된 " + k.label + " 이미지가 없어요");
        }
        store.insertLog(enterCd, k.name(), "DELETE", null, null, actor, LocalDateTime.now(clock), clientIp);
    }

    private record Encoded(byte[] bytes, int width, int height) {
    }

    /** 픽셀을 풀기 전 머리에서 읽은 가로세로 검사. 넘으면 {@link ImageException} 을 던진다. */
    @FunctionalInterface
    public interface HeaderCheck {
        void check(int width, int height);
    }

    /**
     * 머리에서 가로세로를 먼저 읽어 {@code check} 로 확인한 뒤에만 픽셀을 푼다(압축 폭탄 방지).
     * 배경 사진(#391)도 이 검사를 함께 쓴다. 못 읽으면 {@code unreadable} 이 만든 예외를 던진다.
     */
    public static BufferedImage decode(byte[] raw, Format format, HeaderCheck check,
            java.util.function.Supplier<ImageException> unreadable) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format.imageIoName);
            if (in == null || !readers.hasNext()) {
                throw unreadable.get();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                check.check(reader.getWidth(0), reader.getHeight(0));
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            if (e instanceof ImageException ie) {
                throw ie;
            }
            // 머리만 맞고 몸통이 깨진 파일, ImageIO 가 못 읽는 CMYK JPEG 등
            throw unreadable.get();
        }
    }

    /**
     * 픽셀만 새 그림(PNG 는 ARGB, JPEG 는 RGB)에 옮겨 메타데이터 없이 다시 쓴다. 원본의 EXIF(위치 정보 포함)·텍스트 청크·ICC 는
     * 옮기지 않는다. Graphics2D 대신 픽셀 복사: 그래픽 환경(폰트 라이브러리 등)이 없는 서버에서도 돈다.
     */
    public static byte[] encode(BufferedImage img, Format format, float jpegQuality) {
        // PNG 는 투명도를 살리고, JPEG 는 RGB 로 맞춘다(팔레트·회색조 등 원본 색 모델에 기대지 않음).
        BufferedImage target = new BufferedImage(img.getWidth(), img.getHeight(),
                format == Format.PNG ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        int w = img.getWidth();
        int h = img.getHeight();
        target.setRGB(0, 0, w, h, img.getRGB(0, 0, w, h, null, 0, w), 0, w);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName(format.imageIoName).next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (format == Format.JPEG) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(jpegQuality);
            }
            // 메타데이터 null = 원본 메타데이터를 옮기지 않는다.
            writer.write(null, new IIOImage(target, null, null), param);
        } catch (IOException e) {
            throw new IllegalStateException("이미지를 다시 인코딩하지 못했어요", e);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /** 머리에서 가로세로를 먼저 확인하고, 픽셀을 풀어 같은 형식으로 다시 쓴다(메타데이터 없이). */
    private Encoded reencode(byte[] raw, Format format, Kind k) {
        BufferedImage img = decode(raw, format, (w, h) -> {
            if (w > maxWidth || h > maxHeight) {
                throw new ImageException(HttpStatus.BAD_REQUEST, k.label + " 이미지는 가로 " + maxWidth + "px, 세로 "
                        + maxHeight + "px 이하만 올릴 수 있어요(올린 이미지 " + w + "×" + h + "px)");
            }
        }, () -> unreadable(k));
        BufferedImage target = img;
        byte[] clean = encode(img, format, JPEG_QUALITY);
        if (clean.length > maxBytes) {
            // 다시 인코딩하면서 커진 경우(예: 강하게 압축된 JPEG). 상한은 저장 크기에도 지킨다.
            throw new ImageException(HttpStatus.PAYLOAD_TOO_LARGE, k.label + " 이미지가 다시 저장하면 "
                    + sizeText(maxBytes) + "를 넘어요. 더 작은 이미지로 올려 주세요");
        }
        return new Encoded(clean, target.getWidth(), target.getHeight());
    }

    private static ImageException unreadable(Kind k) {
        return new ImageException(HttpStatus.BAD_REQUEST, k.label + " 이미지 파일을 읽을 수 없어요. 다른 PNG·JPG 파일로 올려 주세요");
    }

    private static String sizeText(long bytes) {
        return bytes % (1024 * 1024) == 0 ? (bytes / (1024 * 1024)) + "MB" : (bytes / 1024) + "KB";
    }

    private LogView logView(LogRow r) {
        String label = Arrays.stream(Kind.values()).filter(k -> k.name().equals(r.kind())).findFirst()
                .map(k -> k.label).orElse(r.kind());
        return new LogView(r.logId(), r.kind(), label, r.action(), r.byteSize(), r.actedBy(), r.actedAt());
    }

    public static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
