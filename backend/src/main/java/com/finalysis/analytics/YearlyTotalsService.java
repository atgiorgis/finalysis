package com.finalysis.analytics;

import com.finalysis.api.InvalidField;
import com.finalysis.api.InvalidRequestException;
import com.finalysis.analytics.YearlyTotalsResponse.Total;
import com.finalysis.analytics.YearlyTotalsResponse.Year;
import com.finalysis.tax.TaxFilter;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Totals by calendar year (docs/plans/phase-10.md §15.2 c): see {@link YearlyTotalsResponse}. Each figure is the
 * drill-down's own total over that year ({@link DrillDownQuery#total}), so a year's figure equals the rows
 * {@code GET /api/analytics/transactions} lists for it by construction, and the range's total is the same query over
 * the whole range. Read-only, in one REPEATABLE READ transaction, so the years and the total agree.
 */
@Service
public class YearlyTotalsService {

    /** The longest range of years one request may ask for, both ends included. */
    public static final int MAX_YEARS = 30;
    public static final int MIN_YEAR = 2000;
    public static final int MAX_YEAR = 2099;

    private final CoverageQuery coverage;
    private final DrillDownQuery query;
    private final ReferenceQuery references;

    YearlyTotalsService(CoverageQuery coverage, DrillDownQuery query, ReferenceQuery references) {
        this.coverage = coverage;
        this.query = query;
        this.references = references;
    }

    /**
     * The rows one side of a year's figures is the sum of: the drill-down filters, without the range. Shared with
     * the chat citations, which name the same rows ({@code OutboundProjector}).
     *
     * @param spent    the filters whose rows' net, negated, is {@code spent}
     * @param received the filters whose rows' net is {@code received}
     */
    public record Parts(List<DrillDownFilter> spent, List<DrillDownFilter> received) {
    }

    /** The most merchants one request may name. */
    public static final int MAX_MERCHANTS = 10;
    /** The most stored names all of a request's merchants may stand for together. */
    public static final int MAX_MERCHANT_NAMES = 200;

    /**
     * Which rows count, by the comparison's rules ({@link ComparisonService}): see {@link YearlyTotalsResponse}.
     * With merchants, one filter per stored name on each side, since a drill-down lists one merchant: their totals
     * add up to the one sum the service makes over all of them.
     */
    public static Parts parts(Optional<Long> accountId, Optional<Long> categoryId, List<String> merchants) {
        return parts(accountId, categoryId, merchants, TaxFilter.NONE);
    }

    /** The same rows, of which only those the tax filter keeps (docs/plans/phase-10.md §18.4). */
    public static Parts parts(Optional<Long> accountId, Optional<Long> categoryId, List<String> merchants,
                              TaxFilter tax) {
        Parts all = allParts(accountId, categoryId, merchants);
        return tax.isEmpty() ? all : new Parts(all.spent().stream().map(f -> f.withTax(tax)).toList(),
                all.received().stream().map(f -> f.withTax(tax)).toList());
    }

    private static Parts allParts(Optional<Long> accountId, Optional<Long> categoryId, List<String> merchants) {
        if (categoryId.isPresent()) {
            return new Parts(List.of(filter(accountId, categoryId, Optional.empty(), TxnBucket.EXPENSE, null)),
                    List.of(filter(accountId, categoryId, Optional.empty(), TxnBucket.INCOME, null),
                            filter(accountId, categoryId, Optional.empty(), TxnBucket.REFUND, null)));
        }
        if (merchants.isEmpty()) {
            return new Parts(List.of(filter(accountId, categoryId, Optional.empty(), null, TrendMeasure.SPENT)),
                    List.of(filter(accountId, categoryId, Optional.empty(), null, TrendMeasure.RECEIVED)));
        }
        return new Parts(
                merchants.stream().map(m -> filter(accountId, categoryId, Optional.of(m), null, TrendMeasure.SPENT))
                        .toList(),
                merchants.stream().map(m -> filter(accountId, categoryId, Optional.of(m), null,
                        TrendMeasure.RECEIVED)).toList());
    }

    private static DrillDownFilter filter(Optional<Long> accountId, Optional<Long> categoryId,
                                          Optional<String> merchant, TxnBucket bucket, TrendMeasure measure) {
        return new DrillDownFilter(Optional.empty(), Optional.empty(), Optional.empty(), Optional.ofNullable(bucket),
                Optional.ofNullable(measure), accountId, categoryId, merchant, false, 0, 1);
    }

    /**
     * @param fromYear   first year; default the year of the first month with data
     * @param toYear     last year; default the year of the latest month with data
     * @param accountId  only this account's txns
     * @param categoryId only this category's rows; not with {@code merchant}
     * @param merchants  only these merchants' rows, together: each entry is one merchant, as the cleaned names
     *                   (exactly as stored) that count as it; at most {@value #MAX_MERCHANTS}, none named twice
     * @throws InvalidRequestException a year outside {@value #MIN_YEAR} to {@value #MAX_YEAR}, {@code fromYear} after
     *                                 {@code toYear}, more than {@value #MAX_YEARS} years, a blank or repeated
     *                                 merchant, too many of them, or a category with a merchant
     * @throws com.finalysis.api.NotFoundException for an unknown account or category
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public YearlyTotalsResponse years(Optional<Integer> fromYear, Optional<Integer> toYear, Optional<Long> accountId,
                                      Optional<Long> categoryId, List<List<String>> merchants) {
        return years(fromYear, toYear, accountId, categoryId, merchants, TaxFilter.NONE);
    }

    /**
     * The same totals over only the rows the tax filter keeps (docs/plans/phase-10.md §18.4): the txns the user
     * marked tax deductible, of one type when one is given. The filter is part of every sum's query, so a year's
     * figure is still the drill-down's own total. The months with data are the data's, whatever is marked.
     *
     * @throws InvalidRequestException as above, or a tax type asked for among the unmarked rows
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public YearlyTotalsResponse years(Optional<Integer> fromYear, Optional<Integer> toYear, Optional<Long> accountId,
                                      Optional<Long> categoryId, List<List<String>> merchants, TaxFilter tax) {
        List<InvalidField> errors = new ArrayList<>();
        if (tax.contradicts()) {
            errors.add(new InvalidField("taxType", "can't be combined with taxDeductible=false"));
        }
        fromYear.filter(y -> y < MIN_YEAR || y > MAX_YEAR).ifPresent(y -> errors.add(yearBounds("fromYear")));
        toYear.filter(y -> y < MIN_YEAR || y > MAX_YEAR).ifPresent(y -> errors.add(yearBounds("toYear")));
        List<String> names = merchants.stream().flatMap(List::stream).toList();
        if (merchants.stream().anyMatch(List::isEmpty) || names.stream().anyMatch(String::isBlank)) {
            errors.add(new InvalidField("merchant", "must not be blank"));
        } else if (merchants.size() > MAX_MERCHANTS || names.size() > MAX_MERCHANT_NAMES) {
            errors.add(new InvalidField("merchant", "at most " + MAX_MERCHANTS + " merchants"));
        } else if (names.stream().distinct().count() != names.size()) {
            errors.add(new InvalidField("merchant", "names the same merchant twice"));
        }
        if (!merchants.isEmpty() && categoryId.isPresent()) {
            errors.add(new InvalidField("merchant", "can't be combined with categoryId"));
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        accountId.ifPresent(references::requireAccount);
        categoryId.ifPresent(references::requireCategory);
        CategoryRef category = categoryId.map(id -> references.categories().get(id)).orElse(null);

        CoverageMap map = coverage.load();
        Optional<Integer> first = fromYear.or(() -> map.earliestMonth().map(YearMonth::getYear));
        Optional<Integer> last = toYear.or(() -> map.latestMonth().map(YearMonth::getYear));
        if (first.isEmpty() || last.isEmpty()) {
            return new YearlyTotalsResponse(null, null, accountId.orElse(null), category, List.of(), List.of(), null,
                    null, null, List.of());
        }
        if (first.get() > last.get()) {
            throw new InvalidRequestException(List.of(new InvalidField("toYear", "must not be before fromYear")));
        }
        if (last.get() - first.get() + 1 > MAX_YEARS) {
            throw new InvalidRequestException(List.of(new InvalidField("toYear",
                    "the range must be at most " + MAX_YEARS + " years, both ends included")));
        }

        // without a merchant, or with them all in one sum: never one merchant's rows added to another's in Java
        Parts parts = parts(accountId, categoryId, List.of(), tax);
        List<Year> years = new ArrayList<>();
        List<Integer> partial = new ArrayList<>();
        for (int year = first.get(); year <= last.get(); year++) {
            MonthRange range = new MonthRange(YearMonth.of(year, 1), YearMonth.of(year, 12));
            Total total = total(range, parts, names);
            int months = 0;
            for (YearMonth month : range.months()) {
                if (MonthTotalsReader.coverage(map, month, accountId) != Coverage.NONE) {
                    months++;
                }
            }
            years.add(new Year(year, total.spent(), total.spentCount(), total.received(), total.receivedCount(),
                    total.net(), total.count(), months));
            if (months < 12) {
                partial.add(year);
            }
        }
        MonthRange whole = new MonthRange(YearMonth.of(first.get(), 1), YearMonth.of(last.get(), 12));
        Total total = total(whole, parts, names);
        List<YearlyTotalsResponse.Merchant> each = merchants.stream()
                .map(merchant -> new YearlyTotalsResponse.Merchant(merchant, total(whole, parts, merchant))).toList();
        return new YearlyTotalsResponse(first.get(), last.get(), accountId.orElse(null), category, each, years,
                total, highest(years, true), highest(years, false), partial);
    }

    /** One sum per side over the range: of every row the parts name, or only those of these merchants. */
    private Total total(MonthRange range, Parts parts, List<String> merchants) {
        MoneyFlow spent = MoneyFlow.ZERO;
        for (DrillDownFilter part : parts.spent()) {
            spent = spent.plus(query.total(range, part, merchants));
        }
        MoneyFlow received = MoneyFlow.ZERO;
        for (DrillDownFilter part : parts.received()) {
            received = received.plus(query.total(range, part, merchants));
        }
        return new Total(spent.net().negate(), spent.count(), received.net(), received.count(),
                received.net().add(spent.net()), spent.count() + received.count());
    }

    /** The full year with the largest positive amount, the earliest of equals; null when there is none. */
    private static Integer highest(List<Year> years, boolean spent) {
        Integer best = null;
        BigDecimal most = BigDecimal.ZERO;
        for (Year year : years) {
            BigDecimal amount = spent ? year.spent() : year.received();
            if (year.monthsWithData() == 12 && amount.compareTo(most) > 0) {
                best = year.year();
                most = amount;
            }
        }
        return best;
    }

    private static InvalidField yearBounds(String field) {
        return new InvalidField(field, "must be " + MIN_YEAR + " to " + MAX_YEAR);
    }
}
