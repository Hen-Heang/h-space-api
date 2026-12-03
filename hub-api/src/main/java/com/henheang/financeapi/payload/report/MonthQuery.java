package com.henheang.financeapi.payload.report;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * {@code ?month=YYYY-MM}, required - Luyra's monthQuerySchema. Bound as a string and checked here
 * so a malformed value is a 400 with a field message, not a conversion error. The year must be
 * 1000-9999: Luyra accepts 0000, which PostgreSQL has no date for.
 */
@Getter
@Setter
@NoArgsConstructor
public class MonthQuery {

    public static final String MONTH = "^[1-9]\\d{3}-(0[1-9]|1[0-2])$";

    @NotBlank(message = "month is required")
    @Pattern(regexp = MONTH, message = "Expected a month like 2026-11")
    private String month;
}
