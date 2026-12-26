package com.glassehr.dataimport;

import com.glassehr.employee.RequestActor;
import java.util.List;

/**
 * 가져오기 대상(사원 등) 하나. {@link DataImportService}가 파일 읽기·행 검사 순서·확정 트랜잭션·묶음 기록·되돌리기를 맡고,
 * 대상은 열 정의와 한 행의 검사·저장·되돌리기만 맡는다.
 *
 * @param <T> 검사를 통과한 한 행의 저장 요청
 */
public interface ImportTarget<T> {

    /** import_batch.target 에 남는 대상 이름(대문자). */
    String key();

    String templateFileName();

    List<ImportColumn> columns();

    /** 한 파일 최대 행 수(운영 값). 사원 × 날짜처럼 한 번에 올릴 양이 많은 대상만 늘린다(#356). */
    default int maxRows() {
        return DataImportService.MAX_ROWS;
    }

    /** 한 번 검사·확정에 쓰는 검사기. 파일 안 중복(같은 주민등록번호 등)을 보려고 실행마다 새로 만든다. */
    Checker<T> checker(String enterCd);

    /** 확정 트랜잭션에서 검사보다 먼저 잡을 잠금. */
    default void beforeConfirm() {
    }

    /** 한 행 저장. 검사 뒤 다른 변경과 엇갈려 실패하면 {@link DataImportException}. */
    Applied apply(String enterCd, T item, RequestActor actor);

    /**
     * 모든 행을 저장하고 묶음(import_batch)을 만든 뒤 같은 트랜잭션에서 한 번 부른다(#356). 저장한 건에 묶음 번호를 잇거나
     * 묶음 단위 후처리(다시 계산 등)가 필요한 대상이 재정의한다. rowNos 는 items 와 같은 순서의 파일 줄 번호.
     */
    default void afterConfirm(String enterCd, long batchId, List<T> items, List<Integer> rowNos, RequestActor actor) {
    }

    /** 묶음 되돌리기. 묶음 번호가 필요한 대상(#356)이 재정의한다. 기본은 {@link #undoBatch(String, List, RequestActor)}. */
    default void undoBatch(String enterCd, long batchId, List<UndoItem> items, RequestActor actor) {
        undoBatch(enterCd, items, actor);
    }

    /**
     * 저장한 한 건을 지운다(되돌리기). 가져온 뒤 다른 데이터가 그 건을 쓰고 있으면 {@link DataImportException}(409)을
     * 던져 묶음 전체를 되돌리지 않게 한다.
     */
    void undo(String enterCd, long refId, String refLabel, RequestActor actor);

    /**
     * 묶음 전체를 지우기. 대상이 행별 후처리보다 묶음 단위 후처리를 해야 하면 재정의한다.
     */
    default void undoBatch(String enterCd, List<UndoItem> items, RequestActor actor) {
        for (UndoItem item : items) {
            try {
                undo(enterCd, item.refId(), item.refLabel(), actor);
            } catch (DataImportException e) {
                throw new DataImportException(e.status(),
                        item.rowNo() + "행(" + item.refLabel() + "): " + e.getMessage());
            }
        }
    }

    interface Checker<T> {
        /** 오류는 row.error 로 넣는다. 오류가 있으면 반환값은 쓰지 않는다. */
        T check(ImportRow row);

        /**
         * 모든 행을 검사한 뒤 한 번 부른다. 여러 행을 함께 봐야 하는 검사(예: 한 사원의 마지막 발령 결과가 현재 정보와 같은지)는
         * 앞서 받은 행에 row.error 로 오류를 넣는다(#207).
         */
        default void finish() {
        }

        /** finish 뒤 미리보기에 따로 보여 줄 요약 문구(예: 일괄 발령의 '신규 사원 N명 생성', #447). 값(고유식별정보)은 넣지 않는다. */
        default List<String> summary() {
            return List.of();
        }
    }

    /**
     * 저장한 한 건: 되돌리기에 쓸 id, 사람이 알아볼 이름(사번 등, 고유식별정보 아님), 그 건의 사원(사원 화면 "가져온 기록", #207).
     */
    record Applied(long refId, String label, Long empId) {
        public Applied {
            // import_batch_item.ref_label은 VARCHAR2(100 CHAR). 원본 이름은 그대로 둔다.
            if (label != null && label.codePointCount(0, label.length()) > 100) {
                label = label.substring(0, label.offsetByCodePoints(0, 100));
            }
        }
    }

    record UndoItem(int rowNo, long refId, String refLabel) {
    }
}
