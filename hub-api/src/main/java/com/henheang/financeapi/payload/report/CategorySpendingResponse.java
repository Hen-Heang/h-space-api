package com.henheang.financeapi.payload.report;

import java.math.BigDecimal;
import java.util.List;

/**
 * The caller's spending by category for one month. {@code totalExpenseKrw} is the sum of {@code
 * categories}, so it always equals the month's expense total in the ledger.
 */
public record CategorySpendingResponse(
        String month, BigDecimal totalExpenseKrw, List<CategoryAmountResponse> categories) {}
