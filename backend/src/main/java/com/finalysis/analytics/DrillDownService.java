package com.finalysis.analytics;

import com.finalysis.analytics.DrillDownResponse.Item;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The txns behind any total (for the Phase 7 drill-down, docs/plans/phase-5.md §5.2): same range defaults, same bucket
 * rule, bounded pages. Read-only, in one REPEATABLE READ transaction, so the page and its total agree.
 */
@Service
public class DrillDownService {

    private final CoverageQuery coverage;
    private final MonthRanges ranges;
    private final DrillDownQuery query;
    private final ReferenceQuery references;

    public DrillDownService(CoverageQuery coverage, MonthRanges ranges, DrillDownQuery query,
                            ReferenceQuery references) {
        this.coverage = coverage;
        this.ranges = ranges;
        this.query = query;
        this.references = references;
    }

    /**
     * The txns behind a total whose range the totals' own rules allow: what a tool reads, so a range it resolves from
     * one given end is bounded like every other tool's.
     *
     * @throws com.finalysis.api.InvalidRequestException for a reversed or too long range
     * @throws com.finalysis.api.NotFoundException       for an unknown account or category
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DrillDownResponse transactions(DrillDownFilter filter) {
        CoverageMap map = coverage.load();
        return transactions(filter, map, () -> ranges.resolve(filter.from(), filter.to(), map.latestMonth()));
    }

    /**
     * The same over a range of any length: the endpoint itself and a citation's drill-down (docs/plans/phase-10.md
     * §14). The page bounds the response, not the months, and what is listed is not always a total's range: a recurring
     * series is its first to its last charge, ten years on ten years of data. Refusing that range failed the chat turn
     * that cited the series and the Recurring tab's link to its charges.
     *
     * @throws com.finalysis.api.InvalidRequestException for a reversed range
     * @throws com.finalysis.api.NotFoundException       for an unknown account or category
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DrillDownResponse transactionsOverAnyRange(DrillDownFilter filter) {
        CoverageMap map = coverage.load();
        return transactions(filter, map,
                () -> ranges.resolveAnyLength(filter.from(), filter.to(), map.latestMonth()));
    }

    private DrillDownResponse transactions(DrillDownFilter filter, CoverageMap map,
                                           Supplier<Optional<MonthRange>> fromAndTo) {
        Optional<MonthRange> range = filter.month().map(m -> new MonthRange(m, m)).or(fromAndTo);
        filter.accountId().ifPresent(references::requireAccount);
        filter.categoryId().ifPresent(references::requireCategory);
        if (range.isEmpty() || map.isEmpty()) {
            return new DrillDownResponse(range.orElse(null), MoneyFlow.ZERO, filter.page(), filter.size(), 0,
                    List.of());
        }
        MoneyFlow total = query.total(range.get(), filter);
        Map<Long, CategoryRef> categories = references.categories();
        List<Item> items = query.page(range.get(), filter).stream()
                .map(row -> new Item(row.id(), row.accountId(), row.txnDate(), row.amount(), row.merchant(),
                        row.categoryId() == null ? null : categories.get(row.categoryId()), row.bucket(),
                        filter.receipt().isEmpty() ? null : row.hasReceipt()))
                .toList();
        int totalPages = (total.count() + filter.size() - 1) / filter.size();
        return new DrillDownResponse(range.get(), total, filter.page(), filter.size(), totalPages, items);
    }
}
