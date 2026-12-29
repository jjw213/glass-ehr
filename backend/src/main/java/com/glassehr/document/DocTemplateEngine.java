package com.glassehr.document;

import java.io.StringReader;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;

/**
 * 문서 양식의 로직 없는 치환(common-parts-design 6.2). 할 수 있는 것은 셋뿐이다.
 * <ul>
 *   <li>값 넣기 {@code {{employee.name}}} — 값은 HTML 이스케이프한다.</li>
 *   <li>반복 {@code {{#each payslip.items}} ... {{item.name}} ... {{/each}}} — 한 단계만.</li>
 *   <li>있을 때만 보이기 {@code {{#if employee.retireDate}} ... {{/if}}}.</li>
 * </ul>
 * 서명 칸 {@code {{sign.employee}}}·{@code {{sign.employer}}}(6.4)은 서명 전 빈 칸, 서명 후 서명 이미지·일시·방식으로 바뀐다.
 * 법인 이미지 칸 {@code {{company.logo}}}·{@code {{company.seal}}}(#371)은 서버가 검증한 PNG·JPEG data URI {@code <img>} 로만
 * 바뀌고, 이미지가 없으면(등록 안 됨·법인 설정에서 끔) 빈 자리로 그린다.
 * 템플릿 안에서 코드를 실행하지 않는다(2.5와 같은 원칙). 양식 본문은 PDF 변환을 위해 올바른 XHTML 조각이어야 하고,
 * 스크립트·외부 자원(이미지·글꼴·CSS 주소)은 받지 않는다(이미지는 data: 주소만).
 */
public final class DocTemplateEngine {

    private DocTemplateEngine() {
    }

    /**
     * 문서 종류별 필드 등록.
     *
     * @param fields    값 필드 경로(예: employee.name)
     * @param lists     반복 표 경로 → 항목 필드 이름(템플릿에서는 {@code item.이름})
     * @param required  양식에 꼭 있어야 하는 필드(법정 기재 사항 등). 저장할 때 없으면 거부한다.
     * @param signSlots 서명 칸 이름(employee·employer)
     * @param imageSlots 법인 이미지 칸 이름(logo·seal, 템플릿에서는 {@code company.이름})
     */
    public record FieldSpec(Set<String> fields, Map<String, Set<String>> lists, Set<String> required,
            Set<String> signSlots, Set<String> imageSlots) {

        public FieldSpec(Set<String> fields, Map<String, Set<String>> lists, Set<String> required,
                Set<String> signSlots) {
            this(fields, lists, required, signSlots, Set.of());
        }
    }

    /** 서명 칸에 들어갈 서명. imagePngBase64 는 PNG 를 base64 로 인코딩한 값(머리 없이). */
    public record SignMark(String imagePngBase64, LocalDateTime signedAt, String method) {
    }

    /** 법인 이미지 칸에 들어갈 이미지. mimeType 은 image/png·image/jpeg 만, base64 는 머리 없는 값. */
    public record ImageMark(String mimeType, String base64) {
    }

    /** 이미지 칸 이름 → 대체 글. */
    private static final Map<String, String> IMAGE_ALT = Map.of("logo", "회사 로고", "seal", "직인");
    private static final Set<String> IMAGE_MIME = Set.of("image/png", "image/jpeg");

    /** 양식 문법·필드·안전 검사 실패. 메시지는 화면에 그대로 보인다. */
    public static class TemplateException extends RuntimeException {
        public TemplateException(String message) {
            super(message);
        }
    }

    public static final int MAX_BODY_LENGTH = 200_000;

    private static final Pattern PATH = Pattern.compile("[a-z][a-zA-Z0-9]*(\\.[a-z][a-zA-Z0-9]*)+");
    private static final Pattern FORBIDDEN_TAG = Pattern.compile(
            "<\\s*/?\\s*(script|iframe|object|embed|link|meta|base|form|input|frame|frameset|svg|math)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EVENT_ATTR = Pattern.compile("\\son[a-z]+\\s*=", Pattern.CASE_INSENSITIVE);
    /** src·href 값은 data: 이나 문서 안 #앵커만. */
    private static final Pattern EXTERNAL_ATTR = Pattern.compile(
            "\\b(src|href|xlink:href|background)\\s*=\\s*+[\"']?+\\s*+(?!data:|#)", Pattern.CASE_INSENSITIVE);
    /** CSS url(...)은 data: 만, @import 금지. */
    private static final Pattern EXTERNAL_CSS = Pattern.compile(
            "url\\s*\\(\\s*+[\"']?+\\s*+(?!data:)|@import", Pattern.CASE_INSENSITIVE);
    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/=]+");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    // ---------------------------------------------------------------- 구문 트리

    private sealed interface Node permits Text, Var, Sign, Img, Each, If {
    }

    private record Text(String text) implements Node {
    }

    private record Var(String path) implements Node {
    }

    private record Sign(String slot) implements Node {
    }

    private record Img(String slot) implements Node {
    }

    private record Each(String path, List<Node> children) implements Node {
    }

    private record If(String path, List<Node> children) implements Node {
    }

    /** 본문을 구문 트리로 바꾼다. 닫히지 않은 블록·모르는 태그는 거부. */
    static List<Node> parse(String body) {
        if (body == null || body.isBlank()) {
            throw new TemplateException("양식 본문이 비어 있어요");
        }
        if (body.length() > MAX_BODY_LENGTH) {
            throw new TemplateException("양식 본문이 너무 길어요(최대 " + MAX_BODY_LENGTH + "자)");
        }
        List<Node> root = new ArrayList<>();
        List<List<Node>> stack = new ArrayList<>();
        List<String> openKinds = new ArrayList<>();
        List<String> openPaths = new ArrayList<>();
        stack.add(root);
        int pos = 0;
        while (pos < body.length()) {
            int open = body.indexOf("{{", pos);
            if (open < 0) {
                current(stack).add(new Text(body.substring(pos)));
                break;
            }
            if (open > pos) {
                current(stack).add(new Text(body.substring(pos, open)));
            }
            int close = body.indexOf("}}", open + 2);
            if (close < 0) {
                throw new TemplateException("닫히지 않은 치환 필드가 있어요: " + snippet(body, open));
            }
            String tag = body.substring(open + 2, close).strip();
            pos = close + 2;
            if (tag.startsWith("#each ") || tag.startsWith("#if ")) {
                String kind = tag.startsWith("#each ") ? "each" : "if";
                String path = tag.substring(kind.length() + 1).strip();
                requirePath(path);
                if ("each".equals(kind) && openKinds.contains("each")) {
                    throw new TemplateException("반복({{#each}}) 안에 반복을 넣을 수 없어요");
                }
                List<Node> children = new ArrayList<>();
                current(stack).add("each".equals(kind) ? new Each(path, children) : new If(path, children));
                stack.add(children);
                openKinds.add(kind);
                openPaths.add(path);
            } else if (tag.equals("/each") || tag.equals("/if")) {
                String kind = tag.substring(1);
                if (openKinds.isEmpty() || !openKinds.get(openKinds.size() - 1).equals(kind)) {
                    throw new TemplateException("{{" + tag + "}} 와 짝이 맞는 여는 블록이 없어요");
                }
                stack.remove(stack.size() - 1);
                openKinds.remove(openKinds.size() - 1);
                openPaths.remove(openPaths.size() - 1);
            } else {
                requirePath(tag);
                Node node = tag.startsWith("sign.") ? new Sign(tag.substring(5))
                        : tag.startsWith("company.") ? new Img(tag.substring(8)) : new Var(tag);
                current(stack).add(node);
            }
        }
        if (!openKinds.isEmpty()) {
            throw new TemplateException("{{#" + openKinds.get(openKinds.size() - 1) + " "
                    + openPaths.get(openPaths.size() - 1) + "}} 블록이 닫히지 않았어요");
        }
        return root;
    }

    private static List<Node> current(List<List<Node>> stack) {
        return stack.get(stack.size() - 1);
    }

    private static void requirePath(String path) {
        if (!PATH.matcher(path).matches()) {
            throw new TemplateException("치환 필드 이름이 올바르지 않아요: {{" + path + "}}");
        }
    }

    private static String snippet(String body, int at) {
        return body.substring(at, Math.min(body.length(), at + 30));
    }

    // ---------------------------------------------------------------- 검사

    /**
     * 저장 전 검사: 문법, 등록된 필드만 쓰는지, 필수 필드가 다 있는지, 스크립트·외부 자원이 없는지, 올바른 XHTML 인지.
     * 필수 필드는 반복·조건 블록 밖에 있어야 한다(값이 없을 때 빠지면 안 되므로).
     */
    public static void validate(String body, FieldSpec spec) {
        List<Node> nodes = parse(body);
        if (FORBIDDEN_TAG.matcher(body).find()) {
            throw new TemplateException("양식에 쓸 수 없는 태그가 있어요(script·iframe·link·form 등)");
        }
        if (EVENT_ATTR.matcher(body).find()) {
            throw new TemplateException("양식에 이벤트 속성(on...)을 쓸 수 없어요");
        }
        if (EXTERNAL_ATTR.matcher(body).find() || EXTERNAL_CSS.matcher(body).find()) {
            throw new TemplateException("외부 주소는 쓸 수 없어요. 이미지·로고는 data: 주소로 넣어 주세요");
        }
        Set<String> topLevel = new LinkedHashSet<>();
        checkFields(nodes, spec, null, topLevel);
        for (String req : spec.required()) {
            if (!topLevel.contains(req)) {
                throw new TemplateException("꼭 넣어야 하는 필드가 빠졌어요: {{" + req + "}}");
            }
        }
        Map<String, Object> sample = sampleData(spec);
        checkXhtml(render(nodes, sample, Map.of(), Map.of(), null));
        checkXhtml(render(nodes, Map.of(), Map.of(), Map.of(), null));
        checkBlockXhtml(nodes, sample);
    }

    /** 블록이 통째로 빠져도 XHTML 태그가 블록 경계를 가로지르지 않게 각 블록을 독립 조각으로 검사한다. */
    private static void checkBlockXhtml(List<Node> nodes, Map<String, ?> sample) {
        for (Node node : nodes) {
            List<Node> children = switch (node) {
                case If i -> i.children();
                case Each e -> e.children();
                default -> null;
            };
            if (children != null) {
                checkXhtml(render(children, sample, Map.of(), Map.of(), sample));
                checkXhtml(render(children, Map.of(), Map.of(), Map.of(), Map.of()));
                checkBlockXhtml(children, sample);
            }
        }
    }

    private static void checkFields(List<Node> nodes, FieldSpec spec, String inList, Set<String> topLevel) {
        for (Node n : nodes) {
            switch (n) {
                case Text t -> {
                }
                case Var v -> {
                    checkValuePath(v.path(), spec, inList);
                    if (inList == null) {
                        topLevel.add(v.path());
                    } else if (v.path().startsWith("item.")) {
                        topLevel.add(inList + "." + v.path());
                    }
                }
                case Sign s -> {
                    if (!spec.signSlots().contains(s.slot())) {
                        throw new TemplateException("이 문서 종류에 없는 서명 칸이에요: {{sign." + s.slot() + "}}");
                    }
                }
                case Img i -> {
                    if (!spec.imageSlots().contains(i.slot())) {
                        throw new TemplateException("이 문서 종류에 없는 이미지 칸이에요: {{company." + i.slot() + "}}");
                    }
                }
                case Each e -> {
                    if (!spec.lists().containsKey(e.path())) {
                        throw new TemplateException("이 문서 종류에 없는 반복 표예요: {{#each " + e.path() + "}}");
                    }
                    if (inList == null) {
                        topLevel.add(e.path()); // 반복 표도 필수로 둘 수 있다(사용증명서 cert.rows, #222)
                    }
                    // 필수 반복 열은 해당 표에 직접 있어야 한다. 조건 블록 안의 열은 아래에서 제외한다.
                    checkFields(e.children(), spec, e.path(), inList == null ? topLevel : new LinkedHashSet<>());
                }
                case If i -> {
                    checkValuePath(i.path(), spec, inList);
                    checkFields(i.children(), spec, inList, new LinkedHashSet<>());
                }
            }
        }
    }

    private static void checkValuePath(String path, FieldSpec spec, String inList) {
        if (path.startsWith("item.")) {
            if (inList == null || !spec.lists().get(inList).contains(path.substring(5))) {
                throw new TemplateException("반복 표 밖이거나 없는 항목 필드예요: {{" + path + "}}");
            }
            return;
        }
        if (!spec.fields().contains(path) && !spec.lists().containsKey(path)) {
            throw new TemplateException("이 문서 종류에 없는 필드예요: {{" + path + "}}");
        }
    }

    private static Map<String, Object> sampleData(FieldSpec spec) {
        Map<String, Object> data = new HashMap<>();
        spec.fields().forEach(f -> data.put(f, "x"));
        spec.lists().forEach((list, itemFields) -> {
            Map<String, Object> item = new HashMap<>();
            itemFields.forEach(f -> item.put(f, "x"));
            data.put(list, List.of(item));
        });
        return data;
    }

    /** 치환 결과가 XML 로 읽히는지(PDF 변환기는 XHTML 만 받는다). DTD·외부 엔티티는 막는다. */
    static void checkXhtml(String fragment) {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setExpandEntityReferences(false);
            f.newDocumentBuilder().parse(new InputSource(new StringReader("<div>" + fragment + "</div>")));
        } catch (Exception e) {
            throw new TemplateException("양식이 올바른 XHTML 이 아니에요(태그를 모두 닫고, &nbsp; 대신 &#160; 를 써 주세요): "
                    + e.getMessage());
        }
    }

    // ---------------------------------------------------------------- 치환

    /**
     * 본문을 치환한다. data 는 필드 경로 → 값(문자열·날짜·숫자), 반복 표 경로 → 항목 목록(항목 필드 이름 → 값).
     * 없는 값은 빈 문자열. signs 에 없는 서명 칸은 빈 칸으로 그린다.
     */
    public static String render(String body, Map<String, ?> data, Map<String, SignMark> signs) {
        return render(body, data, signs, Map.of());
    }

    /** images 는 이미지 칸 이름(logo·seal) → 이미지. 없는 칸은 빈 자리로 그린다. */
    public static String render(String body, Map<String, ?> data, Map<String, SignMark> signs,
            Map<String, ImageMark> images) {
        return render(parse(body), data, signs, images, null);
    }

    private static String render(List<Node> nodes, Map<String, ?> data, Map<String, SignMark> signs,
            Map<String, ImageMark> images, Map<String, ?> item) {
        StringBuilder out = new StringBuilder();
        for (Node n : nodes) {
            switch (n) {
                case Text t -> out.append(t.text());
                case Var v -> out.append(escape(format(value(v.path(), data, item))));
                case Sign s -> out.append(sign(signs.get(s.slot())));
                case Img i -> out.append(image(i.slot(), images.get(i.slot())));
                case Each e -> {
                    if (value(e.path(), data, item) instanceof Collection<?> rows) {
                        for (Object row : rows) {
                            out.append(render(e.children(), data, signs, images,
                                    row instanceof Map<?, ?> m ? asMap(m) : Map.of()));
                        }
                    }
                }
                case If i -> {
                    if (present(value(i.path(), data, item))) {
                        out.append(render(i.children(), data, signs, images, item));
                    }
                }
            }
        }
        return out.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, ?> asMap(Map<?, ?> m) {
        return (Map<String, ?>) m;
    }

    private static Object value(String path, Map<String, ?> data, Map<String, ?> item) {
        if (path.startsWith("item.")) {
            return item == null ? null : item.get(path.substring(5));
        }
        return data.get(path);
    }

    private static boolean present(Object v) {
        if (v == null) {
            return false;
        }
        if (v instanceof CharSequence s) {
            return !s.toString().isBlank();
        }
        if (v instanceof Collection<?> c) {
            return !c.isEmpty();
        }
        return true;
    }

    private static String format(Object v) {
        if (v == null) {
            return "";
        }
        if (v instanceof LocalDate d) {
            return DATE.format(d);
        }
        if (v instanceof LocalDateTime t) {
            return DATE_TIME.format(t);
        }
        return v.toString();
    }

    private static String sign(SignMark mark) {
        if (mark == null) {
            return "<span class=\"doc-sign doc-sign--empty\"></span>";
        }
        String img = mark.imagePngBase64();
        if (img == null || !BASE64.matcher(img).matches()) {
            throw new TemplateException("서명 이미지가 올바르지 않아요");
        }
        return "<span class=\"doc-sign\"><img class=\"doc-sign__img\" alt=\"서명\" src=\"data:image/png;base64," + img
                + "\"/><span class=\"doc-sign__meta\">" + escape(format(mark.signedAt())) + " "
                + escape(mark.method()) + "</span></span>";
    }

    /**
     * 법인 이미지 칸. 형식(PNG·JPEG)과 base64 글자만 확인한 data URI 로만 그리고, 양식 쪽 주소는 받지 않는다.
     * 없으면 같은 클래스의 빈 자리(span)를 그려 양식 모양이 깨지지 않게 한다.
     */
    private static String image(String slot, ImageMark mark) {
        String cls = "doc-image doc-image--" + slot;
        if (mark == null) {
            return "<span class=\"" + cls + " doc-image--empty\"></span>";
        }
        if (mark.mimeType() == null || !IMAGE_MIME.contains(mark.mimeType()) || mark.base64() == null
                || mark.base64().isEmpty() || !BASE64.matcher(mark.base64()).matches()) {
            throw new TemplateException("법인 이미지가 올바르지 않아요");
        }
        return "<img class=\"" + cls + "\" alt=\"" + escape(IMAGE_ALT.getOrDefault(slot, slot)) + "\" src=\"data:"
                + mark.mimeType() + ";base64," + mark.base64() + "\"/>";
    }

    /** HTML·XML 이스케이프. */
    public static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                case '\'' -> b.append("&#39;");
                default -> {
                    // XML 1.0 에서 쓸 수 없는 제어 문자는 뺀다(PDF 변환 실패 방지).
                    if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') {
                        b.append(c);
                    }
                }
            }
        }
        return b.toString();
    }
}
