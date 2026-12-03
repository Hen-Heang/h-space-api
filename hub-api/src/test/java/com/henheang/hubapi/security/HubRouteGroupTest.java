package com.henheang.hubapi.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.henheang.hubapi.config.HubSupabaseAuthProperties;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * SEC-05b / SEC-06: the route-group registry is the only place the Auth V2 chain's paths and
 * assurance are declared. These checks keep a new group from silently widening the chain (a
 * catch-all pattern), quietly weakening a recorded decision (H12: the Inbox needs aal2; SEC-06:
 * Finance needs aal2 if enrolled), or moving Finance without its own flag.
 */
class HubRouteGroupTest {

    @Test
    void recordedAssurancePerGroup() {
        assertThat(HubRouteGroup.INBOX.requiresMfa()).isTrue(); // decision H12
        assertThat(HubRouteGroup.SESSION.requiresMfa()).isFalse(); // probe accepts aal1
        assertThat(HubRouteGroup.FINANCE.assurance())
                .isEqualTo(HubRouteGroup.Assurance.AAL2_IF_ENROLLED); // SEC-06, 2026-12-03
        assertThat(HubRouteGroup.FINANCE.requiresMfa()).isFalse();
        assertThat(HubRouteGroup.SESSION.method()).contains(HttpMethod.GET);
        assertThat(HubRouteGroup.INBOX.method()).isEmpty();
        assertThat(HubRouteGroup.FINANCE.method()).isEmpty();
    }

    @Test
    void recordedPaths() {
        assertThat(HubRouteGroup.SESSION.paths()).containsExactly("/api/hub/session");
        assertThat(HubRouteGroup.INBOX.paths())
                .containsExactly("/api/hub/inbox-items", "/api/hub/inbox-items/**");
        assertThat(HubRouteGroup.FINANCE.paths())
                .containsExactly("/api/finance", "/api/finance/**");
    }

    // A wildcard may only follow a named hub resource (/api/hub/inbox-items/**) or the Finance
    // area (/api/finance/**), which holds nothing but com.henheang.financeapi's controllers (next
    // tests); never /api/hub/** or a bare /**.
    @Test
    void everyPathIsANamedResourceOrArea_neverACatchAll() {
        for (HubRouteGroup group : HubRouteGroup.values()) {
            assertThat(group.paths()).isNotEmpty();
            for (String path : group.paths()) {
                String base = path.replaceFirst("/\\*\\*$", "");
                assertThat(base).doesNotContain("*");
                assertThat(base.equals("/api/finance") || base.startsWith("/api/hub/"))
                        .as(path)
                        .isTrue();
            }
        }
    }

    @Test
    void financeArea_isExactlyTheFinanceControllers() {
        JavaClasses production =
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages("com.henheang");
        List<String> financeControllers = new ArrayList<>();
        for (JavaClass type : production) {
            if (!type.isAnnotatedWith(RestController.class)) {
                continue;
            }
            List<String> mappings =
                    type.tryGetAnnotationOfType(RequestMapping.class)
                            .map(m -> Arrays.asList(m.value()))
                            .orElse(List.of());
            boolean finance = type.getPackageName().startsWith("com.henheang.financeapi");
            for (String mapping : mappings) {
                // Finance code only under /api/finance/, and nothing else there.
                assertThat(mapping.startsWith("/api/finance/") || mapping.equals("/api/finance"))
                        .as(type.getName() + " " + mapping)
                        .isEqualTo(finance);
            }
            if (finance) {
                assertThat(mappings).as(type.getName() + " must declare its path").isNotEmpty();
                financeControllers.add(type.getSimpleName());
            }
        }
        assertThat(financeControllers)
                .contains(
                        "FinanceCategoryController",
                        "FinancePaymentMethodController",
                        "FinanceTransactionController",
                        "FinanceAnalyticsController");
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

    // ---- ownership: which groups the chain takes, per configuration -----------------------

    @Test
    void pilotOff_ownsNothing_evenWithTheFinanceFlag() {
        assertThat(HubRouteGroup.owned(config(false, false))).isEmpty();
        assertThat(HubRouteGroup.owned(config(false, true))).isEmpty();
    }

    @Test
    void pilotOn_ownsSessionAndInbox_financeOnlyWithItsOwnFlag() {
        assertThat(HubRouteGroup.owned(config(true, false)))
                .containsExactly(HubRouteGroup.SESSION, HubRouteGroup.INBOX);
        assertThat(HubRouteGroup.owned(config(true, true)))
                .containsExactly(HubRouteGroup.SESSION, HubRouteGroup.INBOX, HubRouteGroup.FINANCE);
        assertThat(HubRouteGroup.pathsOf(HubRouteGroup.owned(config(true, false))))
                .doesNotContain("/api/finance", "/api/finance/**");
    }

    @Test
    void pathsCantBeChangedThroughTheAccessor() {
        String[] paths = HubRouteGroup.INBOX.paths();
        paths[0] = "/";
        assertThat(HubRouteGroup.INBOX.paths()[0]).isEqualTo("/api/hub/inbox-items");
    }

    static HubSupabaseAuthProperties config(boolean pilot, boolean finance) {
        return new HubSupabaseAuthProperties(
                pilot,
                "https://example-ref.supabase.co",
                "sb_publishable_synthetic_test_only",
                "authenticated",
                Duration.ofSeconds(3),
                finance);
    }
}
