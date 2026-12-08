package org.losergrid.api.portal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PortalRoutesTest {

    private static final String HTML = "text/html,application/xhtml+xml,*/*;q=0.8";

    @Test
    void reroutesBrowserPageLoadsOfDeepLinks() {
        assertThat(PortalRoutes.isPageLoad("/portal/acme/eats/data", HTML)).isTrue();
        assertThat(PortalRoutes.isPageLoad("/portal/login", HTML)).isTrue();
    }

    @Test
    void leavesIndexAssetsAndScriptRequestsAlone() {
        assertThat(PortalRoutes.isPageLoad("/portal/", HTML)).isFalse();
        assertThat(PortalRoutes.isPageLoad("/portal/assets/index-abc.js", HTML)).isFalse();
        assertThat(PortalRoutes.isPageLoad("/portal/@vite/client", "*/*")).isFalse();
        assertThat(PortalRoutes.isPageLoad("/portal/acme", null)).isFalse();
        assertThat(PortalRoutes.isPageLoad("/acme/eats", HTML)).isFalse();
    }
}
