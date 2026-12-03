package com.henheang.hubapi.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

/**
 * SEC-05b: the route-group registry is the only place the Auth V2 chain's paths and assurance are
 * declared. These checks keep a new group from silently widening the chain (a catch-all pattern) or
 * quietly weakening a recorded decision (H12: the Inbox needs aal2).
 */
class HubRouteGroupTest {

    @Test
    void recordedAssurancePerGroup() {
        assertThat(HubRouteGroup.INBOX.requiresMfa()).isTrue(); // decision H12
        assertThat(HubRouteGroup.SESSION.requiresMfa()).isFalse(); // probe accepts aal1
        assertThat(HubRouteGroup.SESSION.method()).contains(HttpMethod.GET);
        assertThat(HubRouteGroup.INBOX.method()).isEmpty();
    }

    @Test
    void recordedPaths() {
        assertThat(HubRouteGroup.SESSION.paths()).containsExactly("/api/hub/session");
        assertThat(HubRouteGroup.INBOX.paths())
                .containsExactly("/api/hub/inbox-items", "/api/hub/inbox-items/**");
    }

    @Test
    void everyPathIsAConcreteHubRoute_neverACatchAll() {
        for (HubRouteGroup group : HubRouteGroup.values()) {
            assertThat(group.paths()).isNotEmpty();
            for (String path : group.paths()) {
                assertThat(path).startsWith("/api/hub/");
                // A wildcard may only follow a named resource, e.g. /api/hub/inbox-items/**.
                String base = path.replaceFirst("/\\*\\*$", "");
                assertThat(base).doesNotContain("*").isNotEqualTo("/api/hub");
            }
        }
    }

    @Test
    void groupsDontShareAPath_andAllPathsIsTheirUnion() {
        List<String> union = new ArrayList<>();
        for (HubRouteGroup group : HubRouteGroup.values()) {
            union.addAll(Arrays.asList(group.paths()));
        }
        assertThat(union).doesNotHaveDuplicates();
        assertThat(HubRouteGroup.allPaths()).containsExactlyInAnyOrderElementsOf(union);
    }

    @Test
    void pathsCantBeChangedThroughTheAccessor() {
        String[] paths = HubRouteGroup.INBOX.paths();
        paths[0] = "/";
        assertThat(HubRouteGroup.INBOX.paths()[0]).isEqualTo("/api/hub/inbox-items");
    }
}
