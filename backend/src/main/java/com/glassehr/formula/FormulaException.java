package com.glassehr.formula;

/** 계산식 파싱·검증·평가 오류. 파싱 오류는 줄·칸(1부터)을 함께 준다. 위치가 없으면 0. */
public class FormulaException extends RuntimeException {

    public enum Code {
        SYNTAX,
        TOO_LONG,
        TOO_DEEP,
        UNKNOWN_VARIABLE,
        UNKNOWN_FUNCTION,
        ARGUMENT,
        CONSTANT_DIVISION_BY_ZERO,
        DIVISION_BY_ZERO,
        VARIABLE_UNAVAILABLE,
        ROUNDING_REQUIRED,
        NOT_WHOLE_NUMBER,
        UNKNOWN_ITEM,
        CYCLE
    }

    private final Code code;
    private final int line;
    private final int column;

    public FormulaException(Code code, String message) {
        this(code, message, 0, 0);
    }

    public FormulaException(Code code, String message, int line, int column) {
        super(line > 0 ? message + " (" + line + "줄 " + column + "칸)" : message);
        this.code = code;
        this.line = line;
        this.column = column;
    }

    static FormulaException at(Code code, String message, String source, int offset) {
        int line = 1;
        int column = 1;
        for (int i = 0; i < offset && i < source.length(); i++) {
            if (source.charAt(i) == '\n') {
                line++;
                column = 1;
            } else {
                column++;
            }
        }
        return new FormulaException(code, message, line, column);
    }

    public Code code() {
        return code;
    }

    public int line() {
        return line;
    }

    public int column() {
        return column;
    }
}
