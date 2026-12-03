package com.henheang.financeapi.repository;

import com.henheang.financeapi.payload.report.CategoryAmountResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

// Read-only aggregates over the ledger. Every query starts from the caller's
// rows (user_id = :userId); a total is a SUM over finance_transactions with the
// same filters the transaction list uses, so reports always match the ledger.
@Repository
@RequiredArgsConstructor
public class FinanceReportRepository {

    // Luyra's sumExpenseByCategoryForRange (apps/web finance-transaction-repository).
    // Differences, both deliberate:
    //  * the category join also matches user_id. The composite FK already makes a
    //    cross-owner category impossible; matching it here keeps that true in the
    //    query itself and lets the join use (id, user_id);
    //  * ties are ordered by name, then category id, so the order is stable
    //    (Luyra orders by amount only).
    // Uncategorized expenses form one bucket (category_id NULL).
    private static final String EXPENSE_BY_CATEGORY =
            "SELECT t.category_id,"
                    + " COALESCE(c.name, 'Uncategorized') AS category_name,"
                    + " c.icon AS category_icon,"
                    + " c.color AS category_color,"
                    + " c.spending_class,"
                    + " SUM(t.amount_krw) AS amount_krw"
                    + " FROM finance_transactions t"
                    + " LEFT JOIN finance_categories c"
                    + "   ON c.id = t.category_id AND c.user_id = t.user_id"
                    + " WHERE t.user_id = :userId"
                    + "   AND t.type = 'expense'"
                    + "   AND t.date >= :start AND t.date < :end"
                    + " GROUP BY t.category_id, c.name, c.icon, c.color, c.spending_class"
                    + " ORDER BY amount_krw DESC, category_name ASC, t.category_id ASC NULLS LAST";

    private final NamedParameterJdbcTemplate jdbc;

    /** The caller's expenses in [start, end), summed per category, largest first. */
    public List<CategoryAmountResponse> sumExpenseByCategory(
            UUID userId, LocalDate start, LocalDate end) {
        MapSqlParameterSource params =
                new MapSqlParameterSource()
                        .addValue("userId", userId)
                        .addValue("start", start)
                        .addValue("end", end);
        return jdbc.query(
                EXPENSE_BY_CATEGORY,
                params,
                (rs, row) ->
                        new CategoryAmountResponse(
                                rs.getObject("category_id", UUID.class),
                                rs.getString("category_name"),
                                rs.getString("category_icon"),
                                rs.getString("category_color"),
                                rs.getString("spending_class"),
                                rs.getBigDecimal("amount_krw")));
    }
}
