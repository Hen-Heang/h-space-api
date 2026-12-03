package com.henheang.financeapi.service;

import com.henheang.financeapi.payload.report.CategorySpendingResponse;
import java.time.YearMonth;
import java.util.UUID;

// userId is always the caller's id from the JWT principal.
public interface FinanceAnalyticsService {

    /** The caller's expenses in the calendar month, summed per category, largest first. */
    CategorySpendingResponse categorySpending(UUID userId, YearMonth month);
}
