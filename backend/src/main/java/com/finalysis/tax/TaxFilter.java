package com.finalysis.tax;

import java.util.Optional;

/**
 * The tax-mark filter of a list or a total (docs/plans/phase-10.md §18.3, §18.4): only the rows the user marked tax
 * deductible, or only the unmarked ones, and among the marked only one type. A type alone means marked.
 *
 * @param deductible true: marked rows; false: unmarked rows; empty: both
 * @param type       only marks of this type; not with {@code deductible} false
 */
public record TaxFilter(Optional<Boolean> deductible, Optional<TaxType> type) {

    public static final TaxFilter NONE = new TaxFilter(Optional.empty(), Optional.empty());

    public TaxFilter {
        if (type.isPresent() && deductible.isEmpty()) {
            deductible = Optional.of(true);
        }
    }

    public static TaxFilter of(Boolean deductible, TaxType type) {
        return new TaxFilter(Optional.ofNullable(deductible), Optional.ofNullable(type));
    }

    public boolean isEmpty() {
        return deductible.isEmpty();
    }

    /** A type asked for among the unmarked rows, which have none. */
    public boolean contradicts() {
        return type.isPresent() && !deductible.orElse(true);
    }
}
