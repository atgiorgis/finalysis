package com.finalysis.chat.tool;

import com.finalysis.analytics.DrillDownFilter;
import com.finalysis.analytics.DrillDownService;
import com.finalysis.analytics.MonthRange;
import com.finalysis.analytics.TxnBucket;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Which results get an {@link UncategorizedNote} (docs/plans/phase-10.md §17.4, part D2): every result that is a
 * category's figures (the yearly totals, the trends, the top merchants and the transaction list when given a category;
 * a comparison of a category, per side; the category totals, unless they are the Uncategorized row itself), when its
 * months hold uncategorized transactions. The count is the drill-down's own for the UNCATEGORIZED bucket over the
 * same months and account, read in the tool call's transaction: SQL counts, nothing here adds.
 */
@Component
public class UncategorizedNotesReader {

    private final DrillDownService drillDown;

    public UncategorizedNotesReader(DrillDownService drillDown) {
        this.drillDown = drillDown;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<UncategorizedNote> notes(ToolRead read) {
        List<UncategorizedNote> notes = new ArrayList<>();
        switch (read) {
            case ToolRead.YearlyTotals y when y.response().category() != null && y.response().fromYear() != null
                    && y.tax().isEmpty() ->
                    add(new MonthRange(YearMonth.of(y.response().fromYear(), 1),
                            YearMonth.of(y.response().toYear(), 12)), y.response().accountId(), notes);
            case ToolRead.CategoryTotals c when !c.response().uncategorized() ->
                    add(c.response().range(), c.response().accountId(), notes);
            case ToolRead.Trends t when t.response().categoryId() != null && t.response().month() != null ->
                    add(new MonthRange(t.response().month(), t.response().month()), t.response().accountId(), notes);
            case ToolRead.TopMerchants m when m.response().categoryId() != null ->
                    add(m.response().range(), m.response().accountId(), notes);
            case ToolRead.Transactions t when t.filter().categoryId().isPresent() && t.filter().tax().isEmpty()
                    && t.filter().receipt().isEmpty() ->
                    add(t.response().range(), t.accountId(), notes);
            case ToolRead.Comparison c when c.response().category() != null -> {
                add(c.response().a().range(), c.response().accountId(), notes);
                if (!c.response().b().range().equals(c.response().a().range())) {
                    add(c.response().b().range(), c.response().accountId(), notes);
                }
            }
            default -> { }
        }
        return List.copyOf(notes);
    }

    private void add(MonthRange range, Long accountId, List<UncategorizedNote> notes) {
        if (range == null) {
            return;
        }
        // page 0, one row: only the total's count is read, over a range of any length (a yearly total's)
        int count = drillDown.transactionsOverAnyRange(new DrillDownFilter(Optional.empty(), Optional.of(range.from()),
                Optional.of(range.to()), Optional.of(TxnBucket.UNCATEGORIZED), Optional.empty(),
                Optional.ofNullable(accountId), Optional.empty(), Optional.empty(), false, 0, 1)).total().count();
        if (count > 0) {
            notes.add(new UncategorizedNote(range, accountId, count));
        }
    }
}
