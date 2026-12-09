package org.losergrid.tck;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns {@code docs/tutorial.md} into one bash script: every {@code ```sh} block, in order,
 * except blocks whose fence follows a {@code <!-- tutorial:skip -->} line. Other fenced blocks
 * (sample output, JSON, JavaScript) are ignored. Each block starts with an {@code echo} naming
 * its line in the Markdown file, so a failure points at the broken step.
 */
final class TutorialScript {

    static final String SKIP_MARKER = "<!-- tutorial:skip -->";

    private TutorialScript() {}

    static String from(String markdown) {
        List<String> out = new ArrayList<>();
        out.add("set -euo pipefail");
        String[] lines = markdown.split("\n", -1);
        boolean skipNext = false;
        boolean inShell = false;
        boolean inOther = false;
        boolean take = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.strip();
            if (inShell || inOther) {
                if (trimmed.equals("```")) {
                    inShell = false;
                    inOther = false;
                } else if (inShell && take) {
                    out.add(line);
                }
                continue;
            }
            if (trimmed.equals(SKIP_MARKER)) {
                skipNext = true;
            } else if (trimmed.equals("```sh")) {
                inShell = true;
                take = !skipNext;
                skipNext = false;
                if (take) {
                    out.add("echo '### docs/tutorial.md line " + (i + 1) + "'");
                }
            } else if (trimmed.startsWith("```")) {
                inOther = true;
                skipNext = false;
            } else if (!trimmed.isEmpty()) {
                skipNext = false;
            }
        }
        return String.join("\n", out) + "\n";
    }
}
