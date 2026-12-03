package com.henheang.financeapi.controller;

import com.henheang.financeapi.payload.report.MonthQuery;
import com.henheang.financeapi.service.FinanceAnalyticsService;
import com.henheang.hubapi.security.HubCurrentUser;
import com.henheang.hubapi.security.HubRouteGroup;
import com.henheang.securityapi.controller.BaseController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.YearMonth;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Read-only aggregates. Same security as the other finance controllers: the
// caller comes from HubCurrentUser (route group FINANCE).
@RestController
@RequestMapping("/api/finance/analytics")
@RequiredArgsConstructor
@Tag(name = "Finance analytics", description = "Read-only spending summaries")
public class FinanceAnalyticsController extends BaseController {

    private final FinanceAnalyticsService analyticsService;
    private final HubCurrentUser currentUser;

    @Operation(
            summary = "Spending by category",
            description =
                    "The caller's expenses in month (YYYY-MM, required), summed per category,"
                            + " largest first; expenses without a category form one"
                            + " \"Uncategorized\" entry with a null categoryId. Income is not"
                            + " counted. totalExpenseKrw is the sum of the entries.")
    @GetMapping("/categories")
    public Object categories(Authentication caller, @Valid @ModelAttribute MonthQuery query) {
        return ok(
                analyticsService.categorySpending(
                        userId(caller), YearMonth.parse(query.getMonth())));
    }

    // The caller's id: security-api's JWT, or a Supabase session once Finance is on the
    // Auth V2 chain (HubRouteGroup.FINANCE) - one kind per configuration, never both.
    private UUID userId(Authentication caller) {
        return currentUser.requireUserId(caller, HubRouteGroup.FINANCE);
    }
}
