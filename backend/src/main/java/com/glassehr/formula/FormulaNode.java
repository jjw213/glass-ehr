package com.glassehr.formula;

import java.math.BigDecimal;
import java.util.List;

/** 계산식 구문 트리. start·end 는 원문 안 위치(end 제외)로, 계산 근거에 식 조각을 보여 줄 때 쓴다. */
sealed interface FormulaNode {

    int start();

    int end();

    /** 숫자 값을 내는 노드. */
    sealed interface Num extends FormulaNode {}

    /** 참·거짓을 내는 노드. if 의 첫 인수에서만 쓴다(설계 2.1). */
    sealed interface Cond extends FormulaNode {}

    record Literal(BigDecimal value, int start, int end) implements Num {}

    record Variable(String name, int start, int end) implements Num {}

    record Negate(Num operand, int start, int end) implements Num {}

    record Binary(char op, Num left, Num right, int start, int end) implements Num {}

    enum Function {
        IF, MIN, MAX, ROUND, FLOOR, CEIL
    }

    /** IF 는 condition 과 args(참·거짓 두 개), 나머지는 condition 이 null. ROUND·FLOOR·CEIL 은 digits 를 쓴다. */
    record Call(Function function, Cond condition, List<Num> args, int digits, int start, int end)
            implements Num {}

    record Compare(String op, Num left, Num right, int start, int end) implements Cond {}

    record Logic(boolean and, List<Cond> operands, int start, int end) implements Cond {}
}
