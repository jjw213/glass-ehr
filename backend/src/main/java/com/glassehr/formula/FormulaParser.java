package com.glassehr.formula;

import com.glassehr.formula.FormulaException.Code;
import com.glassehr.formula.FormulaNode.Binary;
import com.glassehr.formula.FormulaNode.Call;
import com.glassehr.formula.FormulaNode.Compare;
import com.glassehr.formula.FormulaNode.Cond;
import com.glassehr.formula.FormulaNode.Function;
import com.glassehr.formula.FormulaNode.Literal;
import com.glassehr.formula.FormulaNode.Logic;
import com.glassehr.formula.FormulaNode.Negate;
import com.glassehr.formula.FormulaNode.Num;
import com.glassehr.formula.FormulaNode.Variable;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 계산식 재귀 하강 파서(설계 2.1 문법). 식을 코드로 실행하지 않고 트리만 만든다(설계 2.5).
 * 길이·중첩 깊이·숫자 자릿수·인수 개수에 상한을 두어 악의적 입력을 거부한다(설계 2.4).
 */
final class FormulaParser {

    static final int MAX_LENGTH = 1000;
    static final int MAX_DEPTH = 30;
    static final int MAX_ARGS = 50;
    static final int MAX_INTEGER_DIGITS = 20;
    static final int MAX_FRACTION_DIGITS = 10;
    static final int MAX_IDENT_LENGTH = 60;
    static final int MAX_ROUND_DIGITS = 10;

    private static final Map<String, Function> FUNCTIONS = Map.of(
            "if", Function.IF, "min", Function.MIN, "max", Function.MAX,
            "round", Function.ROUND, "floor", Function.FLOOR, "ceil", Function.CEIL);
    private static final Set<String> COMPARE_OPS = Set.of("=", "<>", "<", "<=", ">", ">=");

    private enum Kind { NUM, IDENT, OP, LPAREN, RPAREN, COMMA, EOF }

    private record Token(Kind kind, String text, int start, int end) {}

    private final String source;
    private final List<Token> tokens;
    private int pos;

    private FormulaParser(String source) {
        this.source = source;
        this.tokens = tokenize(source);
    }

    static Num parse(String source) {
        if (source == null || source.isBlank()) {
            throw new FormulaException(Code.SYNTAX, "계산식이 비어 있습니다");
        }
        if (source.length() > MAX_LENGTH) {
            throw new FormulaException(Code.TOO_LONG, "계산식은 " + MAX_LENGTH + "자까지 쓸 수 있습니다");
        }
        FormulaParser p = new FormulaParser(source);
        Num root = p.arith(0);
        Token t = p.peek();
        if (t.kind == Kind.OP && COMPARE_OPS.contains(t.text)) {
            throw p.error(Code.SYNTAX, "비교는 if 의 조건에서만 쓸 수 있습니다", t);
        }
        if (t.kind != Kind.EOF) {
            throw p.error(Code.SYNTAX, "예상하지 못한 '" + t.text + "'", t);
        }
        return root;
    }

    // ---- 문법 ----

    /** 산술 := 항 (('+' | '-') 항)* — 왼쪽 결합. */
    private Num arith(int depth) {
        Num left = term(depth);
        while (isOp("+") || isOp("-")) {
            char op = next().text.charAt(0);
            Num right = term(depth);
            left = new FormulaNode.Binary(op, left, right, left.start(), right.end());
        }
        return left;
    }

    /** 항 := 인수 (('*' | '/') 인수)* — 왼쪽 결합, 덧셈보다 먼저. */
    private Num term(int depth) {
        Num left = factor(depth);
        while (isOp("*") || isOp("/")) {
            char op = next().text.charAt(0);
            Num right = factor(depth);
            left = new FormulaNode.Binary(op, left, right, left.start(), right.end());
        }
        return left;
    }

    /** 인수 := 숫자 | 변수 | 함수 | '(' 식 ')' | '-' 인수 */
    private Num factor(int depth) {
        Token t = peek();
        if (depth > MAX_DEPTH) {
            throw error(Code.TOO_DEEP, "괄호·함수 중첩은 " + MAX_DEPTH + "단계까지 쓸 수 있습니다", t);
        }
        switch (t.kind) {
            case NUM -> {
                next();
                return new Literal(new BigDecimal(t.text), t.start, t.end);
            }
            case OP -> {
                if (t.text.equals("-")) {
                    next();
                    Num operand = factor(depth + 1);
                    return new Negate(operand, t.start, operand.end());
                }
                throw error(Code.SYNTAX, "예상하지 못한 '" + t.text + "'", t);
            }
            case LPAREN -> {
                Token open = next();
                Num inner = arith(depth + 1);
                Token close = expect(Kind.RPAREN, "')'");
                return withRange(inner, open.start, close.end);
            }
            case IDENT -> {
                next();
                return identifier(t, depth);
            }
            case EOF -> throw error(Code.SYNTAX, "식이 끝났습니다. 값이 더 필요합니다", t);
            default -> throw error(Code.SYNTAX, "예상하지 못한 '" + t.text + "'", t);
        }
    }

    /** 괄호 자체는 계산 노드가 아니지만, 상위 식의 계산 근거에는 괄호를 포함한 원문 범위를 넘긴다. */
    private Num withRange(Num node, int start, int end) {
        return switch (node) {
            case Literal n -> new Literal(n.value(), start, end);
            case Variable n -> new Variable(n.name(), start, end);
            case Negate n -> new Negate(n.operand(), start, end);
            case Binary n -> new Binary(n.op(), n.left(), n.right(), start, end);
            case Call n -> new Call(n.function(), n.condition(), n.args(), n.digits(), start, end);
        };
    }

    private Num identifier(Token t, int depth) {
        Function fn = FUNCTIONS.get(t.text);
        if (fn != null) {
            expect(Kind.LPAREN, "'('");
            return call(fn, t, depth + 1);
        }
        if (peek().kind == Kind.LPAREN) {
            throw error(Code.UNKNOWN_FUNCTION, "없는 함수입니다: " + t.text, t);
        }
        if (t.text.equals("and") || t.text.equals("or")) {
            throw error(Code.SYNTAX, "and·or 는 if 의 조건에서만 쓸 수 있습니다", t);
        }
        if (!t.text.matches("[A-Z][A-Z0-9_]*") || FormulaVariable.lookup(t.text).isEmpty()) {
            throw error(Code.UNKNOWN_VARIABLE, "등록되지 않은 변수입니다: " + t.text, t);
        }
        return new Variable(t.text, t.start, t.end);
    }

    private Num call(Function fn, Token name, int depth) {
        switch (fn) {
            case IF -> {
                Cond cond = condition(depth);
                expect(Kind.COMMA, "','");
                Num whenTrue = arith(depth);
                expect(Kind.COMMA, "','");
                Num whenFalse = arith(depth);
                Token close = expect(Kind.RPAREN, "')'");
                return new Call(fn, cond, List.of(whenTrue, whenFalse), 0, name.start, close.end);
            }
            case MIN, MAX -> {
                List<Num> args = new ArrayList<>();
                args.add(arith(depth));
                while (peek().kind == Kind.COMMA) {
                    next();
                    if (args.size() >= MAX_ARGS) {
                        throw error(Code.ARGUMENT, name.text + " 의 인수는 " + MAX_ARGS + "개까지입니다", peek());
                    }
                    args.add(arith(depth));
                }
                Token close = expect(Kind.RPAREN, "')'");
                if (args.size() < 2) {
                    throw error(Code.ARGUMENT, name.text + " 에는 값이 둘 이상 필요합니다", name);
                }
                return new Call(fn, null, List.copyOf(args), 0, name.start, close.end);
            }
            default -> {
                Num value = arith(depth);
                expect(Kind.COMMA, "','");
                int digits = roundDigits();
                Token close = expect(Kind.RPAREN, "')'");
                return new Call(fn, null, List.of(value), digits, name.start, close.end);
            }
        }
    }

    /** 자리 := 정수 상수(음수 허용). 0 = 원 단위, -1 = 10원 단위(설계 2.1). */
    private int roundDigits() {
        Token first = peek();
        boolean negative = false;
        if (isOp("-")) {
            next();
            negative = true;
        }
        Token t = peek();
        if (t.kind != Kind.NUM || t.text.contains(".")) {
            throw error(Code.ARGUMENT, "자리는 정수 상수로 적어 주세요 (예: 0, -1)", t);
        }
        next();
        BigDecimal v = new BigDecimal(t.text);
        if (v.compareTo(BigDecimal.valueOf(MAX_ROUND_DIGITS)) > 0) {
            throw error(Code.ARGUMENT, "자리는 -" + MAX_ROUND_DIGITS + "부터 " + MAX_ROUND_DIGITS + "까지입니다", first);
        }
        return negative ? -v.intValue() : v.intValue();
    }

    /** 조건 := 그리고 ('or' 그리고)* , 그리고 := 비교 ('and' 비교)* — and 가 or 보다 먼저. */
    private Cond condition(int depth) {
        List<Cond> ors = new ArrayList<>();
        ors.add(conjunction(depth));
        while (isKeyword("or")) {
            next();
            ors.add(conjunction(depth));
        }
        return ors.size() == 1 ? ors.get(0)
                : new Logic(false, List.copyOf(ors), ors.get(0).start(), ors.get(ors.size() - 1).end());
    }

    private Cond conjunction(int depth) {
        List<Cond> ands = new ArrayList<>();
        ands.add(comparison(depth));
        while (isKeyword("and")) {
            next();
            ands.add(comparison(depth));
        }
        return ands.size() == 1 ? ands.get(0)
                : new Logic(true, List.copyOf(ands), ands.get(0).start(), ands.get(ands.size() - 1).end());
    }

    private Cond comparison(int depth) {
        Num left = arith(depth);
        Token op = peek();
        if (op.kind != Kind.OP || !COMPARE_OPS.contains(op.text)) {
            throw error(Code.SYNTAX, "if 의 조건에는 비교(=, <>, <, <=, >, >=)가 필요합니다", op);
        }
        next();
        Num right = arith(depth);
        return new Compare(op.text, left, right, left.start(), right.end());
    }

    // ---- 토큰 ----

    private Token peek() {
        return tokens.get(pos);
    }

    private Token next() {
        return tokens.get(pos++);
    }

    private boolean isOp(String op) {
        Token t = peek();
        return t.kind == Kind.OP && t.text.equals(op);
    }

    private boolean isKeyword(String word) {
        Token t = peek();
        return t.kind == Kind.IDENT && t.text.equals(word);
    }

    private Token expect(Kind kind, String label) {
        Token t = peek();
        if (t.kind != kind) {
            throw error(Code.SYNTAX, label + " 이(가) 필요합니다", t);
        }
        return next();
    }

    private FormulaException error(Code code, String message, Token at) {
        return FormulaException.at(code, message, source, at.start);
    }

    private static List<Token> tokenize(String s) {
        List<Token> out = new ArrayList<>();
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                i++;
            } else if (c >= '0' && c <= '9') {
                int start = i;
                while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                    i++;
                }
                int intDigits = i - start;
                int fracDigits = 0;
                if (i < n && s.charAt(i) == '.') {
                    i++;
                    int fracStart = i;
                    while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
                        i++;
                    }
                    fracDigits = i - fracStart;
                    if (fracDigits == 0) {
                        throw FormulaException.at(Code.SYNTAX, "소수점 뒤에 숫자가 필요합니다", s, i);
                    }
                }
                if (intDigits > MAX_INTEGER_DIGITS || fracDigits > MAX_FRACTION_DIGITS) {
                    throw FormulaException.at(Code.TOO_LONG, "숫자가 너무 깁니다 (정수 " + MAX_INTEGER_DIGITS
                            + "자리, 소수 " + MAX_FRACTION_DIGITS + "자리까지)", s, start);
                }
                out.add(new Token(Kind.NUM, s.substring(start, i), start, i));
            } else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_') {
                int start = i;
                while (i < n && isIdentChar(s.charAt(i))) {
                    i++;
                }
                if (i - start > MAX_IDENT_LENGTH) {
                    throw FormulaException.at(Code.TOO_LONG, "이름이 너무 깁니다", s, start);
                }
                out.add(new Token(Kind.IDENT, s.substring(start, i), start, i));
            } else if (c == '(') {
                out.add(new Token(Kind.LPAREN, "(", i, ++i));
            } else if (c == ')') {
                out.add(new Token(Kind.RPAREN, ")", i, ++i));
            } else if (c == ',') {
                out.add(new Token(Kind.COMMA, ",", i, ++i));
            } else if (c == '+' || c == '-' || c == '*' || c == '/' || c == '=') {
                out.add(new Token(Kind.OP, String.valueOf(c), i, ++i));
            } else if (c == '<' || c == '>') {
                int start = i++;
                String op = String.valueOf(c);
                if (i < n && (s.charAt(i) == '=' || (c == '<' && s.charAt(i) == '>'))) {
                    op += s.charAt(i++);
                }
                out.add(new Token(Kind.OP, op, start, i));
            } else {
                throw FormulaException.at(Code.SYNTAX, "쓸 수 없는 문자 '" + c + "'", s, i);
            }
        }
        out.add(new Token(Kind.EOF, "끝", n, n));
        return out;
    }

    private static boolean isIdentChar(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
    }
}
