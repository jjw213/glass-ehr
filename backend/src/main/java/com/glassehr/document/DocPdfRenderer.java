package com.glassehr.document;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder.FontStyle;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

/**
 * 치환된 양식 본문(XHTML 조각) → PDF(common-parts-design 6.3). openhtmltopdf(PDFBox) 를 쓴다.
 * <ul>
 *   <li>한글 글꼴: 클래스패스 {@code fonts/*.ttf} 와 설정 {@code glass.document.font-dir} 폴더의 TTF 를 글꼴 이름 GlassDoc 로 넣는다.
 *       굵기는 파일 이름으로 정한다(ExtraBold 800, Bold 700, Light 300, 나머지 400) — 같은 이름으로 굵기 없이 넣으면
 *       본문이 굵은 글꼴로 나올 수 있다. 글꼴이 없으면 한글이 빈 칸·# 로 나오므로 한글이 든 문서의 변환을 거부한다.
 *       저장소에는 나눔고딕(SIL OFL 1.1, {@code fonts/OFL.txt})이 들어 있다.</li>
 *   <li>외부 자원: data: 주소 말고는 읽지 않는다(양식 검사에서 막고, 변환기에서도 한 번 더 막는다 — 서버 요청 위조 방지).</li>
 * </ul>
 */
@Component
public class DocPdfRenderer {

    private static final Logger log = LoggerFactory.getLogger(DocPdfRenderer.class);
    static final String FONT_FAMILY = "GlassDoc";

    private static final String STYLE = "@page { size: A4; margin: 20mm; }"
            + " body { font-family: '" + FONT_FAMILY + "', sans-serif; font-size: 11pt; line-height: 1.5; }"
            + " table { border-collapse: collapse; width: 100%; }"
            + " .doc-sign { display: inline-block; min-width: 40mm; min-height: 15mm; vertical-align: middle; }"
            + " .doc-sign--empty { border-bottom: 1px solid #000; }"
            + " .doc-sign__img { max-height: 15mm; max-width: 40mm; }"
            + " .doc-sign__meta { display: block; font-size: 8pt; }"
            // 법인 로고·직인(#371). 빈 자리는 크기 0 이라 이미지가 없어도 줄·가운데 정렬이 그대로다.
            + " .doc-image { vertical-align: middle; }"
            + " .doc-image--logo { max-height: 15mm; max-width: 50mm; }"
            + " .doc-image--seal { max-height: 20mm; max-width: 20mm; margin-left: 2mm; }"
            + " .doc-image--empty { display: inline-block; width: 0; height: 0; margin: 0; }"
            + " .doc-head { min-height: 15mm; }";

    /** 글꼴 파일 하나: 내용과 굵기(CSS font-weight). */
    record DocFont(byte[] data, int weight) {
    }

    private final List<DocFont> fonts;

    @Autowired   // 생성자가 둘이라 스프링이 쓸 것을 지정(테스트용 생성자는 package-private)
    public DocPdfRenderer(@Value("${glass.document.font-dir:}") String fontDir) {
        this(loadFonts(fontDir));
    }

    /** 테스트용: 글꼴을 직접 넘긴다(빈 목록 = 글꼴 없는 서버). */
    DocPdfRenderer(List<DocFont> fonts) {
        this.fonts = List.copyOf(fonts);
        if (this.fonts.isEmpty()) {
            log.warn("문서 PDF 한글 글꼴(TTF)이 없어요. classpath:fonts/*.ttf 또는 glass.document.font-dir 에 넣어 주세요");
        }
    }

    public boolean hasFont() {
        return !fonts.isEmpty();
    }

    /** body: {@link DocTemplateEngine#render} 결과. title: PDF 문서 제목(이스케이프 전 값). */
    public byte[] render(String title, String body) {
        if (fonts.isEmpty() && containsKorean(body)) {
            throw new IllegalStateException(
                    "문서 PDF 한글 글꼴(TTF)이 없어요. classpath:fonts/*.ttf 또는 glass.document.font-dir 에 넣어 주세요");
        }
        String html = "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"/><title>"
                + DocTemplateEngine.escape(title) + "</title><style>" + STYLE + "</style></head><body>"
                + body + "</body></html>";
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PdfRendererBuilder b = new PdfRendererBuilder();
            b.useFastMode();
            for (DocFont font : fonts) {
                b.useFont(() -> new java.io.ByteArrayInputStream(font.data()), FONT_FAMILY, font.weight(),
                        FontStyle.NORMAL, true);
            }
            // data: 말고는 주소를 풀지 않는다(null = 읽지 않음).
            b.useUriResolver((base, uri) -> uri != null && uri.startsWith("data:") ? uri : null);
            b.withHtmlContent(html, null);
            b.toStream(out);
            b.run();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException("PDF 를 만들지 못했어요", e);
        }
    }

    private static boolean containsKorean(String value) {
        if (value == null) {
            return false;
        }
        return value.codePoints().anyMatch(c -> (c >= 0x1100 && c <= 0x11ff)
                || (c >= 0x3130 && c <= 0x318f) || (c >= 0xa960 && c <= 0xa97f)
                || (c >= 0xac00 && c <= 0xd7af) || (c >= 0xd7b0 && c <= 0xd7ff));
    }

    /** 파일 이름으로 굵기: ExtraBold·Heavy 800, Bold 700, Light 300, 나머지 400. */
    static int weightOf(String fileName) {
        String n = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
        if (n.contains("extrabold") || n.contains("heavy")) {
            return 800;
        }
        if (n.contains("bold")) {
            return 700;
        }
        if (n.contains("light")) {
            return 300;
        }
        return 400;
    }

    private static List<DocFont> loadFonts(String fontDir) {
        List<DocFont> list = new ArrayList<>();
        try {
            for (Resource r : new PathMatchingResourcePatternResolver().getResources("classpath*:fonts/*.ttf")) {
                try (InputStream in = r.getInputStream()) {
                    list.add(new DocFont(in.readAllBytes(), weightOf(r.getFilename())));
                }
            }
            if (fontDir != null && !fontDir.isBlank()) {
                try (Stream<Path> files = Files.list(Path.of(fontDir))) {
                    for (Path p : files.filter(p -> p.toString().toLowerCase().endsWith(".ttf")).sorted().toList()) {
                        list.add(new DocFont(Files.readAllBytes(p), weightOf(p.getFileName().toString())));
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("문서 PDF 글꼴을 읽지 못했어요", e);
        }
        return list;
    }
}
