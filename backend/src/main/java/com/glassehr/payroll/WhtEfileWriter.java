package com.glassehr.payroll;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 원천징수이행상황신고서 홈택스 전자신고 파일(#559, docs/withholding-design.md 5장 7번).
 * <p>
 * 근거: 국세청 홈택스 자료실 #1249 「[전자신고]원천세이행상황신고서 전산매체 제출요령(2026.5.16)」(게시 2026-06-02,
 * 첨부 2.원천세이행상황신고서_전산매체제출요령(2026.5.16).doc, 전자신고 적용일 2026.5.16.) 수록요령 가~다,
 * 서식별 레코드 길이 1~4, 테이블 형식 1~4, 코드표. 승인된 정답 자료 tests/legal-fixtures/withholding-efile/
 * (c103900_20260516_records.csv·_cases.csv·c103900_applicability.csv)와 바이트 단위로 대조한다(WhtEfileWriterFixtureTest).
 * 신고 근거: 소득세법 제128조제1항·제2항, 같은 법 시행령 제185조제1항·제2항, 같은 법 시행규칙 별지 제21호서식(2026.5.22.).
 * <ul>
 *   <li>파일명: 작성일자 + C103900 + . + 신고구분상세코드(01 정기·02 수정·03 기한후). 문자 KSC-5601 완성형, 레코드마다 CR/LF.</li>
 *   <li>레코드: 21 Header(400바이트) → 22 환급세액 조정(200) → 23 원천징수 명세 및 납부세액(150, 소득별·전부 0인 행 제외)
 *       → 24 신고서 부표(150, 부표 작성 시 소득별·전부 0인 행 제외).</li>
 *   <li>문자(X)는 좌정렬·우측 공백, 숫자(9)는 우정렬·좌측 0(무값 0). 음수는 원문이 허용한 칸만 맨 앞 '-' 뒤에 0 채움.
 *       칸보다 길면 자르지 않고 막는다(한글 2바이트 경계를 깨지 않는다).</li>
 *   <li>이 판본의 다른 레코드(C103902 환급신청서 부표·C103903 기납부세액명세서·C103904 전월미환급세액 조정명세·
 *       C103905 차월이월환급세액 승계명세)는 원본 자료가 없어 만들지 않는다. 그 레코드가 필요한 신고(환급신청·승계·기납부
 *       명세 제출)는 막는다.</li>
 * </ul>
 * 그 밖의 판본(2026.5.15. 이전)은 미확인이라 파일을 만들지 않는다.
 */
final class WhtEfileWriter {
    private WhtEfileWriter() {
    }

    /** 판본 코드(출력 이력 edition_code). */
    static final String EDITION = "WHT_EFILE_C103900_20260516";
    static final String EDITION_LABEL = "원천세이행상황신고서 전산매체 제출요령(2026.5.16.)";
    /** 전자신고 적용일(c103900_applicability.csv 적용시작일). 종료일 미정. */
    static final LocalDate APPLIES_FROM = LocalDate.of(2026, 5, 16);

    static final String REGULAR = "01";
    static final String CORRECTION = "02";
    static final String LATE = "03";

    private static final Charset KSC5601 = Charset.forName("EUC-KR");
    private static final DateTimeFormatter YMD = DateTimeFormatter.BASIC_ISO_DATE;

    /** 막힘(파일을 만들지 않음). 메시지에 칸 이름만 넣고 값은 넣지 않는다. */
    static final class Rejected extends RuntimeException {
        Rejected(String message) {
            super(message);
        }
    }

    /**
     * @param detailCode 신고구분상세코드 01 정기·02 수정·03 기한후
     * @param cycleCode  원천신고구분 01 매월·02 반기(수정은 당초 구분)
     * @param writeDate  작성일자(파일 작성일)
     * @param cells      별지 제21호서식 칸코드 → 값(form21_20260522_fields.csv 칸코드, 정답 자료 cases.csv 입력값과 같은 키).
     *                   H1·H2·H5 등 기본사항, 02·03(yyyyMM), 01.x(○), 사용자ID·제출연월·세무프로그램코드, 12~21, A·C 행.
     */
    record Input(String detailCode, String cycleCode, LocalDate writeDate, Map<String, String> cells) {
    }

    record Efile(String fileName, byte[] content) {
    }

    /** 작성일자에 쓸 수 있는 판본인지(전자신고 적용일 2026.5.16. 이후). */
    static boolean appliesOn(LocalDate writeDate) {
        return !writeDate.isBefore(APPLIES_FROM);
    }

    // ---- 레코드 정의(테이블 형식 1~4: 항목명, 시작위치, 길이, 숫자 여부). WhtEfileWriterFixtureTest 가 정답 자료와 대조한다. ----

    record Field(String name, int start, int length, boolean numeric) {
    }

    private static Field x(String name, int start, int length) {
        return new Field(name, start, length, false);
    }

    private static Field n(String name, int start, int length) {
        return new Field(name, start, length, true);
    }

    /** 테이블 형식 1: C103900/21 Header(400). */
    static final List<Field> HEADER = List.of(x("자료구분", 1, 2), x("서식코드", 3, 7), x("납세자ID", 10, 13),
            x("세목코드", 23, 2), x("신고구분코드", 25, 2), x("신고구분상세코드", 27, 2), x("신고서종류코드", 29, 3),
            x("귀속연월", 32, 6), x("지급연월", 38, 6), x("제출연월", 44, 6), x("사용자ID", 50, 20),
            x("민원종류코드", 70, 5), x("세무대리인사업자번호", 75, 10), x("세무대리인성명", 85, 30),
            x("세무대리인관리번호", 115, 6), x("세무대리인전화번호", 121, 14), x("법인명(상호)", 135, 30),
            x("사업장소재지", 165, 70), x("사업장전화번호", 235, 14), x("전자메일주소", 249, 50),
            x("성명(대표자명)", 299, 30), x("원천신고구분", 329, 2), x("연말정산여부", 331, 1), x("소득처분여부", 332, 1),
            x("환급신청여부", 333, 1), x("일괄납부여부", 334, 1), x("사업자단위과세여부", 335, 1),
            x("신고서부표여부(신고서(뒤쪽)작성여부)", 336, 1), x("차월이월환급세액 승계명세여부", 337, 1),
            x("기납부세액명세서 제출여부", 338, 1), x("예입처(은행코드)", 339, 3), x("계좌번호", 342, 20),
            x("작성일자", 362, 8), x("세무프로그램코드", 370, 4), x("공란", 374, 27));

    /** 테이블 형식 2: C103900/22 환급세액 조정(200). 값 칸 순서 = 별지 제21호서식 ⑫~㉑. */
    static final List<Field> REFUND = List.of(x("자료구분", 1, 2), x("서식코드", 3, 7), n("(12)전월미환급세액", 10, 15),
            n("(13)기환급신청세액", 25, 15), n("(14)차감잔액", 40, 15), n("(15)일반환급세액", 55, 15),
            n("(16)신탁재산세액", 70, 15), n("(17)그밖의환급세액-금융회사 등", 85, 15), n("(17)그밖의환급세액-합병 등", 100, 15),
            n("(18)조정대상환급세액", 115, 15), n("(19)당월조정환급세액계", 130, 15), n("(20)차월이월환급세액", 145, 15),
            n("(21)환급신청액", 160, 15), n("승계대상합계 차월이월환급세액", 175, 15), x("공란", 190, 11));
    private static final List<String> REFUND_CELLS = List.of("12", "13", "14", "15", "16", "17.1", "17.2", "18", "19",
            "20", "21");

    /** 테이블 형식 3: C103900/23 원천징수 명세 및 납부세액(150). 값 칸 = 본표 행의 ④~⑪. */
    static final List<Field> DETAIL = List.of(x("자료구분", 1, 2), x("서식코드", 3, 7), x("원천징수소득코드", 10, 3),
            n("인원", 13, 15), n("총지급액", 28, 15), n("징수세액(소득세 등)", 43, 15), n("징수세액(농특세)", 58, 15),
            n("가산세", 73, 15), n("당월조정환급세액", 88, 15), n("납부세액(소득세 등)", 103, 15), n("납부세액(농특세)", 118, 15),
            x("공란", 133, 18));

    /** 테이블 형식 4: C103901/24 신고서 부표(150). */
    static final List<Field> ANNEX = List.of(x("자료구분", 1, 2), x("서식코드", 3, 7), x("원천징수소득코드", 10, 3),
            n("인원", 13, 15), n("총지급액", 28, 15), n("징수세액(소득세 등)", 43, 15), n("징수세액(농특세)", 58, 15),
            n("가산세", 73, 15), n("조정환급세액", 88, 15), n("납부세액(소득세 등)", 103, 15), n("납부세액(농특세)", 118, 15),
            x("공란", 133, 18));

    private static final List<String> ROW_COLS = List.of("04", "05", "06", "07", "08", "09", "10", "11");

    /** 테이블 형식 3 항목 6·7: 음수를 적을 수 있는 소득코드(맨 앞 - 뒤에 0 채움). 항목 9는 수정신고만. */
    private static final Set<String> NEG_TAX = Set.of("A02", "A04", "A06", "A20", "A26", "A28", "A46", "A90");
    private static final Set<String> NEG_RURAL = Set.of("A02", "A04", "A06", "A26", "A28", "A90");

    /**
     * 테이블 형식 3 항목 3 코드표(본표 A코드, 기재 순서). 지급연월로 시작월 포함·종료월 제외 비교.
     * 정답 자료 records.csv 의 코드값과 같은 문자열이다(대조 테스트).
     */
    static final String A_CODES = "A01[19900101,99991231) A02[19900101,99991231) A03[19900101,99991231) "
            + "A04[19900101,99991231) A05[20160216,99991231) A06[20160216,99991231) A10[19900101,99991231) "
            + "A21[20130211,99991231) A22[20130211,99991231) A20[19900101,99991231) A25[19900101,99991231) "
            + "A26[19900101,99991231) A27[20260130,99991231) A28[20260130,99991231) A30[19900101,99991231) "
            + "A41[20130211,99991231) A43[20180116,99991231) A44[20180116,99991231) A49[20210316,99991231) "
            + "A59[20240116,99991231) A42[20130211,99991231) A40[19900101,99991231) A48[20130211,99991231) "
            + "A45[19900101,99991231) A46[20080411,99991231) A47[20080411,99991231) A50[19900101,99991231) "
            + "A60[19900101,99991231) A71[20220318,20241230) A69[19900101,99991231) A70[20060411,99991231) "
            + "A80[19900101,99991231) A90[19900101,99991231) A99[19900101,99991231)";

    /** 테이블 형식 4 항목 3 코드표(부표 C코드, 기재 순서). 같은 코드가 기간별로 두 번 나오면 어느 한 기간에 들면 쓸 수 있다. */
    static final String C_CODES = "C01[20090411,99991231) C02[20090411,99991231) C03[20090411,99991231) "
            + "C04[20090411,20140313) C05[20090411,99991231) C06[20100411,99991231) C07[20100411,99991231) "
            + "C08[20100411,99991231) C09[20100411,20140313) C10[20100411,99991231) C17[20100411,20140313) "
            + "C20[20140314,99991231) C23[20140314,99991231) C27[20100411,20140313) C27[20190312,99991231) "
            + "C28[20100411,20170311) C35[20130223,20140313) C40[20130211,99991231) C60[20160616,99991231) "
            + "C19[20090411,99991231) C29[20090411,99991231) C11[20090411,99991231) C21[20090411,20140313) "
            + "C98[20260130,99991231) C99[20260130,99991231) C31[20100411,20170311) C31[20190312,99991231) "
            + "C32[20090411,20140313) C33[20090411,20170311) C34[20090411,20170311) C51[20120211,20140313) "
            + "C54[20140314,99991231) C55[20140314,99991231) C56[20140314,99991231) C57[20140314,99991231) "
            + "C93[20160616,99991231) C94[20200313,99991231) C12[20090411,99991231) C22[20090411,99991231) "
            + "C95[20210316,99991231) CA1[20260130,99991231) CA2[20260130,99991231) CA3[20260130,99991231) "
            + "CA4[20260130,99991231) CA6[20260516,99991231) C13[20090411,99991231) C18[20110311,99991231) "
            + "C36[20110311,20170311) C37[20110311,20170311) C38[20110311,20170311) C52[20120211,20170311) "
            + "C53[20120211,20140313) C58[20140314,99991231) CA5[20260130,99991231) C39[20110311,99991231) "
            + "C96[20210316,99991231) C14[20090411,99991231) C24[20090411,99991231) C91[20150411,99991231) "
            + "C92[20150411,99991231) C15[20090411,99991231) C25[20090411,99991231) C16[20090411,99991231) "
            + "C26[20090411,99991231) C30[20090411,99991231) C32[20230320,20241230) C33[20230320,20241230) "
            + "C34[20230320,20241230) C47[20230320,20241230) C35[20230320,20241230) C36[20230320,20241230) "
            + "C37[20230320,20241230) C78[20230320,20241230) C38[20230320,20241230) C79[20230320,20241230) "
            + "C80[20230320,20241230) C97[20230320,20241230) C59[20160716,99991231) C41[20090411,20190311) "
            + "C41[20190312,99991231) C42[20090411,99991231) C43[20090411,99991231) C44[20090411,99991231) "
            + "C45[20100411,99991231) C46[20140314,99991231) C48[20240116,99991231) CA7[20260516,99991231) "
            + "CA8[20260516,99991231) C50[20090411,99991231) C61[20090411,99991231) C62[20090411,99991231) "
            + "C63[20090411,99991231) C64[20090411,99991231) C65[20090411,99991231) C66[20090411,99991231) "
            + "C67[20090411,99991231) C68[20090411,20210315) C77[20210316,99991231) C68[20210316,99991231) "
            + "C69[20160716,99991231) C70[20090411,99991231) C71[20090411,99991231) C72[20090411,99991231) "
            + "C73[20090411,99991231) C74[20090411,99991231) C75[20090411,99991231) C76[20090411,99991231) "
            + "C81[20090411,99991231) C82[20090411,99991231) C83[20090411,99991231) C84[20090411,99991231) "
            + "C85[20090411,99991231) C86[20090411,99991231) C87[20090411,99991231) C88[20090411,20210315) "
            + "C89[20210316,99991231) C88[20210316,99991231) C90[20090411,99991231)";

    private static final Map<String, List<String[]>> A_TABLE = codeTable(A_CODES);
    private static final Map<String, List<String[]>> C_TABLE = codeTable(C_CODES);

    private static Map<String, List<String[]>> codeTable(String s) {
        Map<String, List<String[]>> out = new LinkedHashMap<>();
        Matcher m = Pattern.compile("(\\w{3})\\[(\\d{8}),(\\d{8})\\)").matcher(s);
        while (m.find()) {
            out.computeIfAbsent(m.group(1), k -> new ArrayList<>()).add(new String[] {m.group(2), m.group(3)});
        }
        return out;
    }

    /** 지급연월(yyyyMM)에 쓸 수 있는 코드인지: 시작월 포함·종료월 제외. */
    static boolean codeValid(Map<String, List<String[]>> table, String code, String paidMonth) {
        List<String[]> ranges = table.get(code);
        return ranges != null && ranges.stream()
                .anyMatch(r -> paidMonth.compareTo(r[0].substring(0, 6)) >= 0 && paidMonth.compareTo(r[1].substring(0, 6)) < 0);
    }

    static boolean aCodeValid(String code, String paidMonth) {
        return codeValid(A_TABLE, code, paidMonth);
    }

    static boolean cCodeValid(String code, String paidMonth) {
        return codeValid(C_TABLE, code, paidMonth);
    }

    // ---- 생성 ----

    static Efile write(Input in) {
        String detail = in.detailCode();
        if (!Set.of(REGULAR, CORRECTION, LATE).contains(detail)) {
            throw new Rejected("신고구분상세코드는 01 정기·02 수정·03 기한후만 써요.");
        }
        if (!Set.of("01", "02").contains(in.cycleCode())) {
            throw new Rejected("원천신고구분은 01 매월·02 반기만 써요.");
        }
        if (!appliesOn(in.writeDate())) {
            throw new Rejected("전자신고 파일 규격 " + EDITION_LABEL + "은 " + APPLIES_FROM
                    + " 작성분부터 써요. 그 전 판본은 미확인이라 파일을 만들지 않아요.");
        }
        Map<String, String> c = in.cells();
        // 이 판본의 C103902~C103905 레코드는 원본 자료가 없어 만들지 않는다 → 그 레코드가 필요한 신고는 막는다.
        if (flag(c, "H11")) {
            throw new Rejected("차월이월환급세액 승계명세(C103905)는 만들 자료가 없어 전자신고 파일을 만들 수 없어요.");
        }
        if (flag(c, "01.6") || amount(c, "21") != 0) {
            throw new Rejected("환급신청(원천징수세액환급신청서 부표 C103902·전월미환급세액 조정명세 C103904)은 만들 자료가 없어 "
                    + "전자신고 파일을 만들 수 없어요.");
        }
        if (flag(c, "기납부세액명세서")) {
            throw new Rejected("기납부세액명세서(C103903)는 만들 자료가 없어 전자신고 파일을 만들 수 없어요.");
        }
        String payMonth = month(c, "02", "귀속연월");
        String paidMonth = month(c, "03", "지급연월");
        String writeDate = in.writeDate().format(YMD);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // 테이블 형식 1 Header
        Map<String, String> h = new LinkedHashMap<>();
        h.put("자료구분", "21");
        h.put("서식코드", "C103900");
        h.put("납세자ID", required(c, "H5", "납세자ID(사업자등록번호)"));
        h.put("세목코드", "14");
        h.put("신고구분코드", "01");
        h.put("신고구분상세코드", detail);
        h.put("신고서종류코드", "F01");
        h.put("귀속연월", payMonth);
        h.put("지급연월", paidMonth);
        h.put("제출연월", month(c, "제출연월", "제출연월"));
        h.put("사용자ID", required(c, "사용자ID", "사용자ID(홈택스)"));
        // 항목 12: 정기·기한후 FF001, 수정 FF101
        h.put("민원종류코드", CORRECTION.equals(detail) ? "FF101" : "FF001");
        h.put("세무대리인사업자번호", c.get("H15"));
        h.put("세무대리인성명", c.get("H14"));
        h.put("세무대리인관리번호", c.get("세무대리인관리번호"));
        h.put("세무대리인전화번호", c.get("H16"));
        h.put("법인명(상호)", required(c, "H1", "법인명(상호)"));
        h.put("사업장소재지", c.get("H6"));
        h.put("사업장전화번호", c.get("H7"));
        h.put("전자메일주소", c.get("H8"));
        h.put("성명(대표자명)", required(c, "H2", "성명(대표자명)"));
        h.put("원천신고구분", in.cycleCode());
        h.put("연말정산여부", yn(c, "01.4"));
        h.put("소득처분여부", yn(c, "01.5"));
        h.put("환급신청여부", yn(c, "01.6"));
        h.put("일괄납부여부", yn(c, "H3"));
        h.put("사업자단위과세여부", yn(c, "H4"));
        boolean annex = flag(c, "H9");
        h.put("신고서부표여부(신고서(뒤쪽)작성여부)", annex ? "Y" : "N");
        h.put("차월이월환급세액 승계명세여부", "N");
        h.put("기납부세액명세서 제출여부", "N");
        h.put("작성일자", writeDate);
        String program = c.getOrDefault("세무프로그램코드", "");
        h.put("세무프로그램코드", program.isEmpty() ? "9000" : program); // 항목 34: 업체코드 없으면 9000
        record(out, HEADER, h);

        // 테이블 형식 2 환급세액 조정
        Map<String, String> r = new LinkedHashMap<>();
        r.put("자료구분", "22");
        r.put("서식코드", "C103900");
        for (int i = 0; i < REFUND_CELLS.size(); i++) {
            String cell = REFUND_CELLS.get(i);
            long v = amount(c, cell);
            if (v < 0) {
                throw new Rejected("환급세액 조정 칸(" + REFUND.get(i + 2).name() + ")에는 음수를 적을 수 없어요.");
            }
            // 항목 11: 수정신고에서 A99.09 가 음수면 0. 항목 13: 수정·기한후는 환급신청액 0(위에서 환급신청 자체를 막음).
            if ("19".equals(cell) && CORRECTION.equals(detail) && amount(c, "A99.09") < 0) {
                v = 0;
            }
            r.put(REFUND.get(i + 2).name(), Long.toString(v));
        }
        r.put("승계대상합계 차월이월환급세액", "0"); // C103905 승계액 합계 — 승계명세는 위에서 막음
        record(out, REFUND, r);

        // 테이블 형식 3 원천징수 명세: 실제 입력 소득별, 전부 0인 행 제외, 수정은 변경 후 전체만.
        for (String code : A_TABLE.keySet()) {
            long[] v = row(c, code);
            if (v == null) {
                continue;
            }
            if (!aCodeValid(code, paidMonth)) {
                throw new Rejected("소득코드 " + code + "는 지급연월 " + paidMonth + "에 쓸 수 없어요(코드표 유효기간).");
            }
            checkRow(code, v);
            for (int i = 0; i < v.length; i++) {
                boolean neg = switch (i) {
                    case 2 -> NEG_TAX.contains(code);
                    case 3 -> NEG_RURAL.contains(code);
                    case 5 -> CORRECTION.equals(detail);
                    default -> false;
                };
                if (v[i] < 0 && !neg) {
                    throw new Rejected(code + " " + DETAIL.get(i + 3).name() + "에는 음수를 적을 수 없어요.");
                }
            }
            record(out, DETAIL, rowMap("23", "C103900", code, v, DETAIL));
        }

        // 테이블 형식 4 신고서 부표: 부표 작성(H9) 시 실제 입력 소득별, 전부 0인 행 제외.
        int annexRows = 0;
        for (String code : C_TABLE.keySet()) {
            long[] v = row(c, code);
            if (v == null) {
                continue;
            }
            if (!annex) {
                throw new Rejected("부표 소득(" + code + ")이 있으면 신고서 부표 여부를 Y 로 적어야 해요.");
            }
            if (!cCodeValid(code, paidMonth)) {
                throw new Rejected("부표 코드 " + code + "는 지급연월 " + paidMonth + "에 쓸 수 없어요(코드표 유효기간).");
            }
            checkRow(code, v);
            for (long x : v) {
                if (x < 0) {
                    throw new Rejected("부표(" + code + ")에는 음수를 적을 수 없어요.");
                }
            }
            record(out, ANNEX, rowMap("24", "C103901", code, v, ANNEX));
            annexRows++;
        }
        if (annex && annexRows == 0) {
            throw new Rejected("신고서 부표 여부가 Y 인데 부표 소득이 없어요.");
        }
        // 정의되지 않은 소득코드 칸은 지어내지 않고 막는다.
        for (String key : c.keySet()) {
            if (key.matches("[AC][A-Z0-9]{2}\\.\\d{2}") && !A_TABLE.containsKey(key.substring(0, 3))
                    && !C_TABLE.containsKey(key.substring(0, 3))) {
                throw new Rejected("코드표에 없는 소득코드(" + key.substring(0, 3) + ")예요.");
            }
        }
        return new Efile(writeDate + "C103900." + detail, out.toByteArray());
    }

    /** 테이블 형식 3 항목 4·5 유효성: 인원 500000 미만, 총지급액 10조 미만, 1인당 1000억 미만. */
    private static void checkRow(String code, long[] v) {
        if (v[0] >= 500_000 || v[1] >= 10_000_000_000_000L || (v[0] > 0 && v[1] / v[0] >= 100_000_000_000L)) {
            throw new Rejected(code + " 인원·총지급액이 전자신고 파일 범위를 넘어요.");
        }
        if (v[0] < 0 || v[1] < 0) {
            throw new Rejected(code + " 인원·총지급액에는 음수를 적을 수 없어요.");
        }
    }

    /** 행 값 ④~⑪. 전부 0(무값 포함)이면 null. */
    private static long[] row(Map<String, String> c, String code) {
        long[] v = new long[ROW_COLS.size()];
        boolean any = false;
        for (int i = 0; i < v.length; i++) {
            v[i] = amount(c, code + "." + ROW_COLS.get(i));
            any |= v[i] != 0;
        }
        return any ? v : null;
    }

    private static Map<String, String> rowMap(String kind, String form, String code, long[] v, List<Field> fields) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("자료구분", kind);
        m.put("서식코드", form);
        m.put("원천징수소득코드", code);
        for (int i = 0; i < v.length; i++) {
            m.put(fields.get(i + 3).name(), Long.toString(v[i]));
        }
        return m;
    }

    private static void record(ByteArrayOutputStream out, List<Field> fields, Map<String, String> values) {
        for (Field f : fields) {
            String v = values.get(f.name());
            out.writeBytes(f.numeric() ? number(f, v == null ? 0 : Long.parseLong(v)) : text(f, v));
        }
        out.write('\r');
        out.write('\n');
    }

    /** 숫자(9): 우정렬·좌측 0, 무값 0. 음수는 맨 앞 '-' 뒤에 0 채움. */
    private static byte[] number(Field f, long v) {
        String digits = Long.toString(Math.abs(v));
        int width = v < 0 ? f.length() - 1 : f.length();
        if (digits.length() > width) {
            throw new Rejected(f.name() + " 값이 " + f.length() + "자리를 넘어요.");
        }
        String s = (v < 0 ? "-" : "") + "0".repeat(width - digits.length()) + digits;
        return s.getBytes(KSC5601);
    }

    /** 문자(X): 좌정렬·우측 공백. KSC-5601 로 바꿀 수 없는 글자나 칸보다 긴 값은 막는다. */
    private static byte[] text(Field f, String v) {
        byte[] b;
        try {
            CharsetEncoder enc = KSC5601.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            ByteBuffer buf = enc.encode(CharBuffer.wrap(v == null ? "" : v));
            b = new byte[buf.remaining()];
            buf.get(b);
        } catch (CharacterCodingException e) {
            throw new Rejected(f.name() + "에 KSC-5601 완성형으로 적을 수 없는 글자가 있어요.");
        }
        if (b.length > f.length()) {
            throw new Rejected(f.name() + "이(가) " + f.length() + "바이트(한글 2바이트)를 넘어요.");
        }
        byte[] out = new byte[f.length()];
        System.arraycopy(b, 0, out, 0, b.length);
        for (int i = b.length; i < out.length; i++) {
            out[i] = ' ';
        }
        return out;
    }

    private static String required(Map<String, String> c, String key, String label) {
        String v = c.get(key);
        if (v == null || v.isBlank()) {
            throw new Rejected(label + "이(가) 비어 있어 전자신고 파일을 만들 수 없어요.");
        }
        return v;
    }

    private static String month(Map<String, String> c, String key, String label) {
        String v = required(c, key, label).replace("-", "");
        if (!v.matches("\\d{4}(0[1-9]|1[0-2])")) {
            throw new Rejected(label + "은 yyyyMM 이어야 해요.");
        }
        return v;
    }

    /** ○·Y 는 예, 빈칸·N 은 아니오. */
    private static boolean flag(Map<String, String> c, String key) {
        String v = c.get(key);
        return "○".equals(v) || "Y".equals(v);
    }

    private static String yn(Map<String, String> c, String key) {
        return flag(c, key) ? "Y" : "N";
    }

    /** 금액·인원 칸. 빈칸 0, 환급 표시 △ 는 음수. */
    static long amount(Map<String, String> c, String key) {
        String v = c.get(key);
        if (v == null || v.isBlank()) {
            return 0;
        }
        v = v.trim();
        boolean neg = v.startsWith("△") || v.startsWith("-");
        String digits = neg ? v.substring(1) : v;
        if (!digits.matches("\\d{1,15}")) {
            throw new Rejected("칸 " + key + " 값이 숫자가 아니에요.");
        }
        long n = Long.parseLong(digits);
        return neg ? -n : n;
    }
}
