package com.glassehr.dataimport;

import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.dataimport.ImportBatchStore.Item;
import com.glassehr.employee.RequestActor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 데이터 가져오기 공통 부품(#206). 다른 시스템에서 옮겨 오는 고객이 엑셀(CSV)로 데이터를 올린다.
 *
 * <ol>
 *   <li>{@link #template}: 대상별 열·설명·예시가 든 양식.</li>
 *   <li>{@link #preview}: 파일을 읽어 행마다 대상의 검사를 하고 오류 행·이유를 돌려준다. 저장하지 않는다.</li>
 *   <li>{@link #confirm}: 같은 파일을 다시 받아 처음부터 다시 검사한다. 오류가 한 행이라도 있으면 아무것도 저장하지 않고 422.
 *       오류가 없으면 한 트랜잭션에서 모두 저장하고 가져오기 묶음(import_batch)으로 남긴다(중간에 실패하면 전부 되돌림).</li>
 *   <li>{@link #undo}: 묶음 단위로 만든 건을 모두 지운다. 한 건이라도 지울 수 없으면(가져온 뒤 다른 데이터가 생김) 아무것도 지우지 않는다.</li>
 * </ol>
 * 미리보기 결과를 서버에 보관하지 않으므로, 미리보기와 확정 사이에 코드 등이 바뀌어도 확정 때 다시 막힌다.
 * 응답·오류 메시지에는 칸 값을 넣지 않고, 대상이 {@link ImportColumn#shown()}으로 정한 열만 행 확인용으로 보여 준다.
 */
@Service
@Transactional(readOnly = true)
public class DataImportService {

    /** 한 파일에 받는 최대 행 수. 법령 기준값이 아니라 한 번에 검증·저장하는 양을 제한하는 운영 값이다. */
    public static final int MAX_ROWS = 1000;

    /** 묶음 목록에 보여 주는 최근 묶음 수(운영 값). */
    static final int RECENT_BATCHES = 20;

    private final ImportBatchStore batches;

    public DataImportService(ImportBatchStore batches) {
        this.batches = batches;
    }

    /** 한 행 검사 결과. rowNo 는 파일의 줄 번호(머리글이 1행). values 는 보여 줄 열(머리글 이름 → 칸 글자)만. */
    public record RowResult(int rowNo, Map<String, String> values, List<String> errors, List<String> warnings) {
        public RowResult(int rowNo, Map<String, String> values, List<String> errors) {
            this(rowNo, values, errors, List.of());
        }
    }

    /**
     * 미리보기. fileErrors(머리글·행 수 등)나 행 오류가 하나라도 있으면 확정할 수 없다.
     * summary 는 대상이 따로 알릴 요약(예: 일괄 발령의 '신규 사원 N명 생성', #447).
     */
    public record Preview(int totalRows, int errorRows, boolean confirmable, List<String> fileErrors,
            List<String> shownColumns, List<RowResult> rows, List<String> summary) {
        public Preview(int totalRows, int errorRows, boolean confirmable, List<String> fileErrors,
                List<String> shownColumns, List<RowResult> rows) {
            this(totalRows, errorRows, confirmable, fileErrors, shownColumns, rows, List.of());
        }
    }

    /** 확정 결과. 만든 건의 이름(사번 등, 파일 행 순서)과 되돌리기에 쓰는 묶음 번호. */
    public record Confirmed(long batchId, int created, List<String> labels) {
    }

    /** 확정 거부(오류가 있는 파일). 미리보기 결과를 함께 돌려준다. */
    public static class NotConfirmableException extends RuntimeException {
        private final transient Preview preview;

        public NotConfirmableException(Preview preview) {
            super("오류가 있는 행이 있어 등록하지 않았어요");
            this.preview = preview;
        }

        public Preview preview() {
            return preview;
        }
    }

    private record Parsed<T>(Preview preview, List<T> items) {
    }

    public byte[] template(ImportTarget<?> target) {
        return ImportCsv.template(target.columns());
    }

    /** enterCd 는 로그인 세션의 현재 법인. */
    public <T> Preview preview(ImportTarget<T> target, String enterCd, byte[] file) {
        return parseAndCheck(target, enterCd, file).preview();
    }

    /** 검사에 사용한 이력으로 응답을 꾸민다. 원본 항목은 응답에 포함하지 않는다. */
    public <T> Preview preview(ImportTarget<T> target, String enterCd, byte[] file,
            BiFunction<Preview, List<T>, Preview> decorate) {
        Parsed<T> p = parseAndCheck(target, enterCd, file);
        return decorate.apply(p.preview(), p.items());
    }

    @Transactional
    public <T> Confirmed confirm(ImportTarget<T> target, String enterCd, byte[] file, String fileName,
            RequestActor actor) {
        return confirm(target, enterCd, file, fileName, actor, null);
    }

    @Transactional
    public <T> Confirmed confirm(ImportTarget<T> target, String enterCd, byte[] file, String fileName,
            RequestActor actor, List<Integer> selectedRows) {
        target.beforeConfirm();
        Parsed<T> p = parseAndCheck(target, enterCd, file);
        if (selectedRows != null && p.preview().fileErrors().isEmpty()) {
            // 파일 전체의 중복 검사 결과와 원래 행 번호를 유지한다. 미선택 행 오류만 무시한다.
            Set<Integer> wanted = new HashSet<>(selectedRows);
            List<RowResult> selected = new ArrayList<>();
            List<T> valid = new ArrayList<>();
            for (int i = 0; i < p.items().size(); i++) {
                RowResult row = p.preview().rows().get(i);
                if (wanted.remove(row.rowNo())) {
                    if (!row.errors().isEmpty() || p.items().get(i) == null) {
                        throw new NotConfirmableException(p.preview());
                    }
                    selected.add(row);
                    valid.add(p.items().get(i));
                }
            }
            if (selected.isEmpty() || selected.size() != selectedRows.size()) {
                throw new DataImportException(HttpStatus.BAD_REQUEST, "반영할 행 번호를 다시 확인해 주세요");
            }
            return save(target, enterCd, fileName, actor, selected, valid);
        }
        if (!p.preview().confirmable()) {
            throw new NotConfirmableException(p.preview());
        }
        return save(target, enterCd, fileName, actor, p.preview().rows(), p.items());
    }

    private <T> Confirmed save(ImportTarget<T> target, String enterCd, String fileName, RequestActor actor,
            List<RowResult> rows, List<T> checked) {
        List<Item> items = new ArrayList<>();
        for (int i = 0; i < checked.size(); i++) {
            int rowNo = rows.get(i).rowNo();
            try {
                ImportTarget.Applied a = target.apply(enterCd, checked.get(i), actor);
                items.add(new Item(rowNo, a.refId(), a.label(), a.empId()));
            } catch (DataImportException e) {
                // 검사 뒤 다른 변경과 엇갈린 경우. 예외가 트랜잭션 밖으로 나가므로 앞 행 저장도 모두 되돌린다.
                throw new DataImportException(e.status(), rowNo + "행: " + e.getMessage()
                        + " (아무 행도 등록하지 않았어요)");
            }
        }
        long batchId = batches.create(enterCd, target.key(), fileName(fileName), items.size(), actor.actorId());
        batches.addItems(enterCd, batchId, items);
        try {
            target.afterConfirm(enterCd, batchId, checked, rows.stream().map(RowResult::rowNo).toList(), actor);
        } catch (DataImportException e) {
            throw new DataImportException(e.status(), e.getMessage() + " (아무 행도 등록하지 않았어요)");
        }
        return new Confirmed(batchId, items.size(), items.stream().map(Item::refLabel).toList());
    }

    /** 사원 화면 "가져온 기록"(#207): 이 법인에서 그 사원에 대해 가져온 건(되돌리지 않은 묶음만, 최근 것부터). */
    public List<ImportBatchStore.ImportedRecord> importedRecords(String enterCd, long empId) {
        return batches.byEmployee(enterCd, empId);
    }

    /** 이 법인·대상의 최근 가져오기 묶음. */
    public List<BatchView> batches(ImportTarget<?> target, String enterCd) {
        return batches.list(enterCd, target.key(), RECENT_BATCHES);
    }

    /**
     * 묶음 되돌리기. 다른 법인(다른 고객사 포함)·다른 대상의 묶음은 404, 이미 되돌린 묶음은 409.
     * 나중에 만든 건부터 지우고, 한 건이라도 못 지우면 예외로 트랜잭션 전체를 되돌린다.
     */
    @Transactional
    public BatchView undo(ImportTarget<?> target, String enterCd, long batchId, RequestActor actor) {
        String status = batches.lockStatus(enterCd, target.key(), batchId)
                .orElseThrow(() -> new DataImportException(HttpStatus.NOT_FOUND, "가져오기 기록이 없어요"));
        if (!"APPLIED".equals(status)) {
            throw new DataImportException(HttpStatus.CONFLICT, "이미 되돌린 가져오기예요");
        }
        List<Item> items = batches.items(enterCd, batchId);
        try {
            target.undoBatch(enterCd, batchId, items.stream()
                    .map(it -> new ImportTarget.UndoItem(it.rowNo(), it.refId(), it.refLabel())).toList(), actor);
        } catch (DataImportException e) {
            throw new DataImportException(e.status(), e.getMessage() + " (아무것도 되돌리지 않았어요)");
        }
        batches.markUndone(enterCd, batchId, actor.actorId());
        return batches.find(enterCd, target.key(), batchId).orElseThrow();
    }

    // ---------------------------------------------------------------- 검사

    private static String fileName(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String n = name.strip();
        return n.length() > 200 ? n.substring(0, 200) : n;
    }

    private static <T> Parsed<T> fail(List<String> fileErrors, int total, List<String> shown) {
        return new Parsed<>(new Preview(total, 0, false, fileErrors, shown, List.of()), List.of());
    }

    private <T> Parsed<T> parseAndCheck(ImportTarget<T> target, String enterCd, byte[] file) {
        List<ImportColumn> columns = target.columns();
        List<String> shown = columns.stream().filter(ImportColumn::shown).map(ImportColumn::label).toList();
        List<String> fileErrors = new ArrayList<>();
        if (file == null || file.length == 0) {
            fileErrors.add("파일이 비어 있어요");
            return fail(fileErrors, 0, shown);
        }
        List<List<String>> table;
        try {
            table = ImportCsv.parse(ImportCsv.decode(file));
        } catch (ImportCsv.MalformedCsvException e) {
            fileErrors.add(e.getMessage());
            return fail(fileErrors, 0, shown);
        }
        if (table.isEmpty()) {
            fileErrors.add("머리글 행이 없어요. 양식을 내려받아 써 주세요");
            return fail(fileErrors, 0, shown);
        }

        Map<ImportColumn, Integer> index = new HashMap<>();
        List<String> header = table.get(0);
        for (int i = 0; i < header.size(); i++) {
            String h = header.get(i);
            if (h.isBlank()) {
                continue;
            }
            ImportColumn c = ImportCsv.columnOf(columns, h);
            if (c == null) {
                fileErrors.add("모르는 열이에요: " + h.strip());
            } else if (index.putIfAbsent(c, i) != null) {
                fileErrors.add("같은 열이 두 번 있어요: " + c.label());
            }
        }
        for (ImportColumn c : columns) {
            if (c.required() && !index.containsKey(c)) {
                fileErrors.add("필수 열이 없어요: " + c.label());
            }
        }

        List<Integer> dataRows = new ArrayList<>();
        for (int r = 1; r < table.size(); r++) {
            List<String> cells = table.get(r);
            if (!ImportCsv.isComment(cells) && cells.stream().anyMatch(s -> !s.isBlank())) {
                dataRows.add(r);
            }
        }
        if (dataRows.isEmpty() && fileErrors.isEmpty()) {
            fileErrors.add("등록할 행이 없어요");
        }
        if (dataRows.size() > target.maxRows()) {
            fileErrors.add("한 번에 " + target.maxRows() + "행까지 올릴 수 있어요(지금 " + dataRows.size() + "행). 파일을 나눠 주세요");
        }
        if (!fileErrors.isEmpty()) {
            return fail(fileErrors, dataRows.size(), shown);
        }

        Set<Integer> mapped = new HashSet<>(index.values());
        ImportTarget.Checker<T> checker = target.checker(enterCd);
        List<ImportRow> checked = new ArrayList<>();
        List<T> items = new ArrayList<>();
        for (int r : dataRows) {
            List<String> cells = table.get(r);
            ImportRow row = new ImportRow(r + 1, cells, index);
            // 머리글이 없는 칸(머리글보다 긴 행, 빈 머리글 열)에 값이 있으면 조용히 버리지 않고 오류로 알린다.
            // 값에 고유식별정보가 섞일 수 있어 메시지에는 칸 위치만 넣는다.
            for (int i = 0; i < cells.size(); i++) {
                if (!mapped.contains(i) && !cells.get(i).isBlank()) {
                    row.error((i + 1) + "번째 칸에 값이 있지만 머리글이 없어요. 쉼표가 들어간 값은 따옴표로 감싸 주세요");
                }
            }
            items.add(checker.check(row));
            checked.add(row);
        }
        // 여러 행을 함께 보는 검사(#207). 앞 행에 오류를 더할 수 있어 결과는 그 뒤에 만든다.
        checker.finish();
        List<RowResult> results = new ArrayList<>();
        int errorRows = 0;
        for (ImportRow row : checked) {
            if (!row.errors().isEmpty()) {
                errorRows++;
            }
            Map<String, String> values = new LinkedHashMap<>();
            for (ImportColumn c : columns) {
                if (c.shown()) {
                    values.put(c.label(), row.text(c));
                }
            }
            results.add(new RowResult(row.rowNo(), values, List.copyOf(row.errors()), List.copyOf(row.warnings())));
        }
        return new Parsed<>(new Preview(dataRows.size(), errorRows, errorRows == 0, fileErrors, shown, results,
                List.copyOf(checker.summary())), items);
    }
}
