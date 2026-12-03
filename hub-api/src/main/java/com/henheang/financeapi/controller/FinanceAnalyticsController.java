package com.henheang.financeapi.controller;

import com.henheang.financeapi.payload.report.MonthQuery;
import com.henheang.financeapi.service.FinanceAnalyticsService;
import com.henheang.securityapi.controller.BaseController;
import com.henheang.securityapi.security.UserPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.YearMonth;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// Read-only aggregates. Same security as the other finance controllers for now
// (security-api's JWT, UserPrincipal); finance moves to HubCurrentUser as one
// unit when it gets its own route group, not route by route.
@RestController
@RequestMapping("/api/finance/analytics")
@RequiredArgsConstructor
@Tag(name = "Finance analytics", description = "Read-only spending summaries")
public class FinanceAnalyticsController extends BaseController {

    private final FinanceAnalyticsService analyticsService;

    @Operation(
            summary = "Spending by category",
            description =
                    "The caller's expenses in month (YYYY-MM, required), summed per category,"
                            + " largest first; expenses without a category form one"
                            + " \"Uncategorized\" entry with a null categoryId. Income is not"
                            + " counted. totalExpenseKrw is the sum of the entries.")
    @GetMapping("/categories")
    public Object categories(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @ModelAttribute MonthQuery query) {
        return ok(
                analyticsService.categorySpending(
                        principal.getId(), YearMonth.parse(query.getMonth())));
    }
}
