package org.losergrid.tck;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TutorialScriptTest {

    @Test
    void keepsShellBlocksInOrderAndDropsSkippedAndOtherBlocks() {
        String md = """
                # Title

                ```sh
                echo one
                ```

                ```json
                {"not": "run"}
                ```

                <!-- tutorial:skip -->
                ```sh
                docker compose up
                ```

                ```js
                console.log('no')
                ```

                ```sh
                echo two
                ```
                """;
        String script = TutorialScript.from(md);
        assertThat(script).startsWith("set -euo pipefail\n");
        assertThat(script).contains("echo one").contains("echo two")
                .doesNotContain("docker compose").doesNotContain("not").doesNotContain("console.log");
        assertThat(script.indexOf("echo one")).isLessThan(script.indexOf("echo two"));
        assertThat(script).contains("### docs/tutorial.md line 3");
    }

    @Test
    void skipMarkerAppliesOnlyToTheNextFence() {
        String md = """
                <!-- tutorial:skip -->
                Some text in between.

                ```sh
                echo kept
                ```
                """;
        assertThat(TutorialScript.from(md)).contains("echo kept");
    }
}
