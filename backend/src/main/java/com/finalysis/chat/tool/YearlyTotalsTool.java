package com.finalysis.chat.tool;

import com.finalysis.analytics.YearlyTotalsService;
import com.finalysis.tax.TaxFilter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code get_yearly_totals} over {@code YearlyTotalsService.years} (docs/plans/phase-10.md §15.2 c): one row per
 * calendar year for any range of years, the range's total, and the highest full year, all computed by the service.
 * It is the one totals tool outside the {@value ToolParam#MAX_MONTHS}-month limit, because its result is one row a
 * year: a ten-year total or a best year is one call, where the monthly tools would need several results added up,
 * which the model may not do. With {@code taxDeductible} or {@code taxType} (step 10-13a, §18.4) the rows are only
 * the transactions the user marked. With several merchants (step 10-12a, §17.3) the rows and the total are those merchants
 * together, summed by the service in one query, so "rideshares over five years" is one call and one row a year.
 */
@Component
class YearlyTotalsTool implements ChatTool {

    static final ToolParam FROM_YEAR = ToolParam.optional("fromYear",
            new ToolParam.WholeNumber(YearlyTotalsService.MIN_YEAR, YearlyTotalsService.MAX_YEAR),
            "First calendar year: 2017. Default: the year the data starts.");
    static final ToolParam TO_YEAR = ToolParam.optional("toYear",
            new ToolParam.WholeNumber(YearlyTotalsService.MIN_YEAR, YearlyTotalsService.MAX_YEAR),
            "Last calendar year: 2025. Default: the latest year with data. At most " + YearlyTotalsService.MAX_YEARS
                    + " years.");
    static final ToolParam MERCHANTS = ToolParam.optional("merchants", new ToolParam.Merchants(),
            "Only these merchants, 1 to " + ToolParam.Merchants.MAX_MERCHANTS + " names, together. Not with category.");

    private final YearlyTotalsService years;

    YearlyTotalsTool(YearlyTotalsService years) {
        this.years = years;
    }

    @Override
    public ToolName name() {
        return ToolName.GET_YEARLY_TOTALS;
    }

    @Override
    public String description() {
        return "Totals per calendar year over any number of years, with the total over the range already added "
                + "up: spent and received (positive), each with its own count, net (signed) and count of both, for "
                + "everything, one category, account "
                + "or merchants together (merchants then gives each one's own total); transfers between the user's own "
                + "accounts never count. For anything longer than "
                + ToolParam.MAX_MONTHS + " months or by year. highestSpentYear and highestReceivedYear name the largest "
                + "full year; partialYears lists the years with under 12 monthsWithData, which they leave out.";
    }

    @Override
    public List<ToolParam> params() {
        return List.of(FROM_YEAR, TO_YEAR, Params.ACCOUNT, Params.CATEGORY, MERCHANTS, Params.TAX_DEDUCTIBLE,
                Params.TAX_TYPE);
    }

    @Override
    public List<FieldProblem> check(ToolArguments arguments) {
        List<FieldProblem> problems = new ArrayList<>(arguments.conflict("merchants", "category"));
        problems.addAll(Params.taxProblems(arguments));
        if (arguments.has("fromYear") && arguments.has("toYear")) {
            int from = arguments.number("fromYear");
            int to = arguments.number("toYear");
            if (from > to) {
                problems.add(new FieldProblem("fromYear", ToolProblem.REVERSED_YEARS));
            } else if (to - from + 1 > YearlyTotalsService.MAX_YEARS) {
                problems.add(new FieldProblem("toYear", ToolProblem.TOO_MANY_YEARS));
            }
        }
        return problems;
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ToolRead read(ToolArguments arguments) {
        TaxFilter tax = Params.tax(arguments);
        return new ToolRead.YearlyTotals(years.years(year(arguments, "fromYear"), year(arguments, "toYear"),
                arguments.id("account"), arguments.id("category"), !arguments.has("merchants") ? List.of()
                        : arguments.merchants("merchants").stream().map(MerchantGroup::stored).toList(), tax), tax);
    }

    private static Optional<Integer> year(ToolArguments arguments, String name) {
        return arguments.has(name) ? Optional.of(arguments.number(name)) : Optional.empty();
    }
}
