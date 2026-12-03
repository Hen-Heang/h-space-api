package com.henheang.financeapi.payload.report;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One category's expense total - Luyra's {@code CategoryAmount} (apps/web types/finance.ts), field
 * for field. {@code categoryId} is null for the "Uncategorized" bucket, and so are its icon, color
 * and spending class. {@code amountKrw} is whole won.
 */
public record CategoryAmountResponse(
        UUID categoryId,
        String categoryName,
        String categoryIcon,
        String categoryColor,
        String spendingClass,
        BigDecimal amountKrw) {}
