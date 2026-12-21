package com.finalysis.analytics;

import com.finalysis.tax.TaxFilter;
import com.finalysis.tax.TaxType;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Read-only analytics (docs/plans/phase-5.md §5). Maps HTTP onto the services, which hold the validation, defaults
 * and bounds, so Phase 6's tools get the same rules. Months are {@code yyyy-MM}.
 */
@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {

    private final MonthlyTotalsService months;
    private final CategoryTotalsService categories;
    private final AccountTotalsService accounts;
    private final CoverageService coverage;
    private final MerchantTotalsService merchants;
    private final TrendsService trends;
    private final DrillDownService drillDown;
    private final RecurringChargesService recurring;
    private final YearlyTotalsService years;

    public AnalyticsController(MonthlyTotalsService months, CategoryTotalsService categories,
                               AccountTotalsService accounts, CoverageService coverage,
                               MerchantTotalsService merchants, TrendsService trends, DrillDownService drillDown,
                               RecurringChargesService recurring, YearlyTotalsService years) {
        this.months = months;
        this.categories = categories;
        this.accounts = accounts;
        this.coverage = coverage;
        this.merchants = merchants;
        this.trends = trends;
        this.drillDown = drillDown;
        this.recurring = recurring;
        this.years = years;
    }

    @GetMapping("/months")
    public MonthlyTotalsResponse months(@RequestParam(required = false) YearMonth from,
                                        @RequestParam(required = false) YearMonth to,
                                        @RequestParam(required = false) Long accountId) {
        return months.months(Optional.ofNullable(from), Optional.ofNullable(to), Optional.ofNullable(accountId));
    }

    /**
     * Totals by calendar year over any range of years, and the range's total (docs/plans/phase-10.md §15.2 c): not
     * under the {@code max-months} bound, since the result is one row a year. {@code merchant} may be given more than
     * once: the rows are then those merchants together, and each one's own total is listed (§17.3). With
     * {@code taxDeductible} or {@code taxType}, only the rows the user marked that way count (§18.4).
     */
    @GetMapping("/years")
    public YearlyTotalsResponse years(@RequestParam(required = false) Integer fromYear,
                                      @RequestParam(required = false) Integer toYear,
                                      @RequestParam(required = false) Long accountId,
                                      @RequestParam(required = false) Long categoryId,
                                      @RequestParam(required = false) List<String> merchant,
                                      @RequestParam(required = false) Boolean taxDeductible,
                                      @RequestParam(required = false) TaxType taxType) {
        return years.years(Optional.ofNullable(fromYear), Optional.ofNullable(toYear), Optional.ofNullable(accountId),
                Optional.ofNullable(categoryId),
                merchant == null ? List.of() : merchant.stream().map(List::of).toList(),
                TaxFilter.of(taxDeductible, taxType));
    }

    @GetMapping("/categories")
    public CategoryTotalsResponse categories(@RequestParam(required = false) YearMonth from,
                                             @RequestParam(required = false) YearMonth to,
                                             @RequestParam(required = false) Long accountId,
                                             @RequestParam(required = false) Long categoryId,
                                             @RequestParam(defaultValue = "false") boolean uncategorized) {
        return categories.categories(Optional.ofNullable(from), Optional.ofNullable(to),
                Optional.ofNullable(accountId), Optional.ofNullable(categoryId), uncategorized);
    }

    @GetMapping("/accounts")
    public AccountTotalsResponse accounts(@RequestParam(required = false) YearMonth from,
                                          @RequestParam(required = false) YearMonth to) {
        return accounts.accounts(Optional.ofNullable(from), Optional.ofNullable(to));
    }

    @GetMapping("/coverage")
    public CoverageResponse coverage() {
        return coverage.coverage();
    }

    /**
     * Every month with data and its coverage, for the month picker (docs/plans/phase-10.md §16.1): not under the
     * {@code max-months} bound, since it is one small row a month and no totals.
     */
    @GetMapping("/coverage/months")
    public CoverageMonthsResponse coverageMonths() {
        return coverage.months();
    }

    @GetMapping("/merchants")
    public MerchantTotalsResponse merchants(@RequestParam(required = false) YearMonth from,
                                            @RequestParam(required = false) YearMonth to,
                                            @RequestParam(required = false) Long accountId,
                                            @RequestParam(required = false) Long categoryId,
                                            @RequestParam(defaultValue = "" + MerchantTotalsService.DEFAULT_LIMIT)
                                            int limit) {
        return merchants.merchants(Optional.ofNullable(from), Optional.ofNullable(to),
                Optional.ofNullable(accountId), Optional.ofNullable(categoryId), limit);
    }

    @GetMapping("/trends")
    public TrendsResponse trends(@RequestParam(required = false) YearMonth month,
                                 @RequestParam(required = false) Long accountId,
                                 @RequestParam(required = false) Long categoryId) {
        return trends.trends(Optional.ofNullable(month), Optional.ofNullable(accountId),
                Optional.ofNullable(categoryId));
    }

    /**
     * The txns behind a total; see {@link DrillDownFilter} for the filters. The one endpoint without the
     * {@code max-months} bound: a page bounds it, and a recurring series' charges span more months than a total may.
     */
    @GetMapping("/transactions")
    public DrillDownResponse transactions(@RequestParam(required = false) YearMonth month,
                                          @RequestParam(required = false) YearMonth from,
                                          @RequestParam(required = false) YearMonth to,
                                          @RequestParam(required = false) TxnBucket bucket,
                                          @RequestParam(required = false) TrendMeasure measure,
                                          @RequestParam(required = false) Long accountId,
                                          @RequestParam(required = false) Long categoryId,
                                          @RequestParam(required = false) String merchant,
                                          @RequestParam(defaultValue = "false") boolean noMerchant,
                                          @RequestParam(required = false) Boolean taxDeductible,
                                          @RequestParam(required = false) TaxType taxType,
                                          @RequestParam(required = false) Boolean hasReceipt,
                                          @RequestParam(required = false) String receiptWords,
                                          @RequestParam(defaultValue = "0") int page,
                                          @RequestParam(defaultValue = "" + DrillDownFilter.DEFAULT_SIZE) int size) {
        return drillDown.transactionsOverAnyRange(new DrillDownFilter(Optional.ofNullable(month), Optional.ofNullable(from),
                Optional.ofNullable(to), Optional.ofNullable(bucket), Optional.ofNullable(measure),
                Optional.ofNullable(accountId), Optional.ofNullable(categoryId), Optional.ofNullable(merchant),
                noMerchant, TaxFilter.of(taxDeductible, taxType), ReceiptFilter.of(hasReceipt, receiptWords), page,
                size));
    }

    @GetMapping("/recurring")
    public RecurringChargesResponse recurring(@RequestParam(required = false) Long accountId,
                                              @RequestParam(defaultValue = "ACTIVE") RecurringStatusFilter status,
                                              @RequestParam(defaultValue = "" + RecurringChargesService.DEFAULT_LIMIT)
                                              int limit,
                                              @RequestParam(required = false) String merchant) {
        return recurring.recurring(Optional.ofNullable(accountId), status, limit,
                merchant == null ? List.of() : List.of(merchant));
    }
}
