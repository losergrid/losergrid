package org.losergrid.ql;

import org.losergrid.core.exception.BadRequestException;

/** Thrown when a ql string cannot be parsed. Maps to HTTP 400 at the API layer. */
public class QlSyntaxException extends BadRequestException {

    private final int line;
    private final int column;

    public QlSyntaxException(String message, int line, int column) {
        super("ql_syntax_error", "ql syntax error at " + line + ":" + column + ": " + message);
        this.line = line;
        this.column = column;
    }

    public int line() {
        return line;
    }

    public int column() {
        return column;
    }
}
