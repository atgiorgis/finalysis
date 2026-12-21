package com.finalysis.chat.tool;

import com.finalysis.analytics.ReceiptFilter;
import com.finalysis.tax.TaxFilter;
import com.finalysis.tax.TaxType;
import java.util.List;
import java.util.Optional;

/** The parameters several tools share, with one wording (docs/plans/phase-6.md §3.2). */
final class Params {

    /** One month instead of a range (step 8b: models reached for {@code month} on tools that only had a range). */
    static final ToolParam MONTH = ToolParam.optional("month", new ToolParam.Month(),
            "One month, yyyy-MM (\"2026-08\"). Not with from or to.");
    static final ToolParam FROM = ToolParam.optional("from", new ToolParam.Month(),
            "First month, yyyy-MM. Default: 6 months ending at `to`; give it to be sure.");
    /**
     * {@code from} on the tools whose question usually has no period (alerts since step 8b; search and merchant totals
     * since step 8c): without it they cover every month with data, as {@link DataMonths} works it out.
     */
    static final ToolParam ALL_DATA_FROM = ToolParam.optional("from", new ToolParam.Month(),
            "First month, yyyy-MM. Default: the first month with data, at most " + ToolParam.MAX_MONTHS + " months before `to`; "
                    + "earlierDataFrom in the result then says when the data starts.");
    static final ToolParam TO = ToolParam.optional("to", new ToolParam.Month(),
            "Last month, yyyy-MM. Default: latestMonth of the context block. At most " + ToolParam.MAX_MONTHS + " months from "
                    + "`from`, both included.");
    static final ToolParam ACCOUNT = ToolParam.optional("account", new ToolParam.Alias(),
            "Only this account, by its alias (CHECKING-1).");
    static final ToolParam CATEGORY = ToolParam.optional("category", new ToolParam.Category(),
            "Only this category, exactly as listed.");

    /**
     * The user's tax-deductible marks (docs/plans/phase-10.md §18.4), on the two tools that list rows and total
     * years. The description is where the model learns what a mark is: the user's own, never a judgment to give.
     */
    static final ToolParam TAX_DEDUCTIBLE = ToolParam.optional("taxDeductible", new ToolParam.Flag(),
            "true: only transactions the user marked tax deductible. Report the user's marks; never say what "
                    + "is or is not deductible.");
    static final ToolParam TAX_TYPE = ToolParam.optional("taxType", new ToolParam.Choice(TaxType.class),
            "Only marks of this type (CHARITABLE_DONATION for charity). Not with taxDeductible false.");

    /**
     * The receipt filter of {@code list_transactions} (docs/plans/phase-10.md §26.3). The descriptions are where the
     * model learns the rule: it gets transactions, never what is on a receipt.
     */
    static final ToolParam RECEIPT_WORDS = ToolParam.optional("receiptWords", new ToolParam.ReceiptWords(),
            "Only transactions with a receipt whose text has these words (an item, a shop; close spellings "
                    + "match). You get the transactions, never the receipt's text.");
    static final ToolParam HAS_RECEIPT = ToolParam.optional("hasReceipt", new ToolParam.Flag(),
            "true: only transactions with a receipt attached; false: only those without.");

    private Params() {
    }

    /** The receipt filter a call asked for; words alone mean "with a receipt". */
    static ReceiptFilter receipt(ToolArguments arguments) {
        return new ReceiptFilter(arguments.has("hasReceipt")
                ? Optional.of(arguments.flag("hasReceipt", true)) : Optional.empty(),
                arguments.text("receiptWords"));
    }

    /** Words asked for among the transactions without a receipt. */
    static List<FieldProblem> receiptProblems(ToolArguments arguments) {
        return arguments.has("receiptWords") && !arguments.flag("hasReceipt", true)
                ? List.of(new FieldProblem("receiptWords", ToolProblem.CONFLICT, "hasReceipt")) : List.of();
    }

    /** The tax filter a call asked for; a type alone means marked. */
    static TaxFilter tax(ToolArguments arguments) {
        return new TaxFilter(arguments.has("taxDeductible")
                ? Optional.of(arguments.flag("taxDeductible", true)) : Optional.empty(),
                arguments.choice("taxType", TaxType.class));
    }

    /** A type asked for among the unmarked rows. */
    static List<FieldProblem> taxProblems(ToolArguments arguments) {
        return arguments.has("taxType") && !arguments.flag("taxDeductible", true)
                ? List.of(new FieldProblem("taxType", ToolProblem.CONFLICT, "taxDeductible")) : List.of();
    }

    static ToolParam limit(int max) {
        return ToolParam.required("limit", new ToolParam.WholeNumber(1, max), "Rows to return.");
    }
}
