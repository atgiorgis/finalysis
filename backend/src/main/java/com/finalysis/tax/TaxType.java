package com.finalysis.tax;

/**
 * What a tax-deductible mark is for, chosen by the user (docs/plans/phase-10.md §18.1). The labels are written here
 * and nowhere else in Java; the export prints them, and the frontend's copy is held to them by a test.
 */
public enum TaxType {
    CHARITABLE_DONATION("Charitable donation"),
    MEDICAL("Medical"),
    BUSINESS_EXPENSE("Business expense"),
    HOME_AND_PROPERTY("Home and property"),
    EDUCATION("Education"),
    TAXES_PAID("Taxes paid"),
    OTHER("Other");

    private final String label;

    TaxType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
