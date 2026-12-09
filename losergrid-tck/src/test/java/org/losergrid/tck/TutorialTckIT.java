package org.losergrid.tck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * Runs every shell step of {@code docs/tutorial.md} against the server under test, so the
 * tutorial cannot drift from the API. Needs {@code bash}, {@code curl} and {@code jq}; the test
 * is skipped, with a message, where they are missing.
 */
class TutorialTckIT extends TckSupport {

    @Test
    void tutorialRunsEndToEnd() throws Exception {
        for (String tool : new String[] {"bash", "curl", "jq"}) {
            assumeTrue(onPath(tool), "TutorialTckIT needs '" + tool + "' on the PATH");
        }
        Path tutorial = Path.of(System.getProperty("losergrid.tck.tutorial", "../docs/tutorial.md"));
        String script = TutorialScript.from(Files.readString(tutorial));

        Path work = Files.createTempDirectory("losergrid-tutorial");
        Path scriptFile = work.resolve("tutorial.sh");
        Files.writeString(scriptFile, script);
        Path log = work.resolve("tutorial.log");

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        ProcessBuilder pb = new ProcessBuilder("bash", scriptFile.toString())
                .directory(work.toFile())
                .redirectErrorStream(true)
                .redirectOutput(log.toFile());
        pb.environment().put("LG", LoserGridServer.baseUrl());
        pb.environment().put("ORG", "tut-" + suffix);
        pb.environment().put("APP", "eats");
        pb.environment().put("ADMIN", "tutadmin-" + suffix);
        pb.environment().put("SUPERUSER_PASSWORD", LoserGridServer.SUPERUSER_PASSWORD);

        Process process = pb.start();
        boolean finished = process.waitFor(5, TimeUnit.MINUTES);
        if (!finished) {
            process.destroyForcibly();
        }
        String output = Files.readString(log, StandardCharsets.UTF_8);
        assertThat(finished && process.exitValue() == 0)
                .as("docs/tutorial.md failed (%s). Last output:%n%s",
                        finished ? "exit " + process.exitValue() : "timed out", tail(output, 40))
                .isTrue();
    }

    private static boolean onPath(String tool) {
        try {
            Process p = new ProcessBuilder("bash", "-c", "command -v " + tool).start();
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static String tail(String text, int lines) {
        String[] all = text.split("\n");
        int from = Math.max(0, all.length - lines);
        return String.join("\n", java.util.Arrays.copyOfRange(all, from, all.length));
    }
}
