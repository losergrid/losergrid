package org.losergrid.storage.cql;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Loads a classpath {@code .cql} script and splits it into individual statements.
 *
 * <p>Strips {@code --} line comments and splits on {@code ;}. Good enough for DDL
 * migrations; it does not handle semicolons inside string literals.
 */
public final class CqlScript {

    private final String resource;
    private final List<String> statements;

    private CqlScript(String resource, List<String> statements) {
        this.resource = resource;
        this.statements = List.copyOf(statements);
    }

    public static CqlScript fromClasspath(String resource) {
        try (InputStream in = CqlScript.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("CQL script not found on classpath: " + resource);
            }
            return parse(resource, new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to read " + resource, e);
        }
    }

    static CqlScript parse(String resource, String text) {
        StringBuilder withoutComments = new StringBuilder();
        for (String line : text.split("\\R")) {
            int comment = line.indexOf("--");
            withoutComments.append(comment >= 0 ? line.substring(0, comment) : line).append('\n');
        }
        List<String> statements = new ArrayList<>();
        for (String raw : withoutComments.toString().split(";")) {
            String stmt = raw.strip().replaceAll("\\s+", " ");
            if (!stmt.isEmpty()) {
                statements.add(stmt);
            }
        }
        return new CqlScript(resource, statements);
    }

    public String resource() {
        return resource;
    }

    public List<String> statements() {
        return statements;
    }
}
