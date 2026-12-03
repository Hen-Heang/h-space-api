package com.henheang.financeapi.service.impl;

import com.henheang.financeapi.payload.report.CategoryAmountResponse;
import com.henheang.financeapi.payload.report.CategorySpendingResponse;
import com.henheang.financeapi.repository.FinanceReportRepository;
import com.henheang.financeapi.service.FinanceAnalyticsService;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FinanceAnalyticsServiceImpl implements FinanceAnalyticsService {

    private final FinanceReportRepository reportRepository;

    @Override
    @Transactional(readOnly = true)
    public CategorySpendingResponse categorySpending(UUID userId, YearMonth month) {
        // A month is the half-open range [first day, first day of the next month).
        // Transaction dates are Seoul calendar dates already (DATE column), so no
        // time zone conversion happens here.
        List<CategoryAmountResponse> categories =
                reportRepository.sumExpenseByCategory(
                        userId, month.atDay(1), month.plusMonths(1).atDay(1));
        BigDecimal total =
                categories.stream()
                        .map(CategoryAmountResponse::amountKrw)
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new CategorySpendingResponse(month.toString(), total, categories);
    }
}
