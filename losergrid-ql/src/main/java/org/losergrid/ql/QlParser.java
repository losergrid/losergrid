package org.losergrid.ql;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.losergrid.ql.ast.QlQuery;
import org.losergrid.ql.grammar.UsergridQLLexer;
import org.losergrid.ql.grammar.UsergridQLParser;

/**
 * Entry point for parsing ql strings into an ANTLR parse tree or typed AST.
 */
public final class QlParser {

    private QlParser() {
    }

    /**
     * Parses a ql string into a typed {@link QlQuery} AST.
     *
     * @throws QlSyntaxException on the first lexer or parser error
     */
    public static QlQuery parseAst(String ql) {
        return new QlAstBuilder().build(parse(ql));
    }

    /**
     * Parses a ql string.
     *
     * @throws QlSyntaxException on the first lexer or parser error
     */
    public static UsergridQLParser.QueryContext parse(String ql) {
        UsergridQLLexer lexer = new UsergridQLLexer(CharStreams.fromString(ql == null ? "" : ql));
        lexer.removeErrorListeners();
        lexer.addErrorListener(ThrowingErrorListener.INSTANCE);

        UsergridQLParser parser = new UsergridQLParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(ThrowingErrorListener.INSTANCE);
        return parser.query();
    }

    private static final class ThrowingErrorListener extends BaseErrorListener {
        static final ThrowingErrorListener INSTANCE = new ThrowingErrorListener();

        @Override
        public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line,
                int charPositionInLine, String msg, RecognitionException e) {
            throw new QlSyntaxException(msg, line, charPositionInLine);
        }
    }
}
