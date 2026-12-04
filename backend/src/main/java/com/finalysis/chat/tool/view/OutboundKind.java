package com.finalysis.chat.tool.view;

/**
 * The kind of every field that may leave the machine (docs/plans/phase-6.md §12.3). {@code ChatPayloadGuard} checks
 * each value against its kind; a field without a kind fails the startup check, so nothing unclassified is ever sent.
 */
public enum OutboundKind {
    /** Money as text with two decimals, {@code -?\d{1,10}\.\d{2}}. */
    MONEY,
    /** A percent as text with one decimal. */
    PERCENT,
    /** A multiple as text with two decimals ("13.55 times the median"). */
    RATIO,
    /** A number in an alert's quantity (money, percent, count, days or ratio, as its unit says). */
    NUMBER,
    /** A search candidate's cosine similarity, 0.00 to 1.00: a label of the result, never a figure to ground. */
    SIMILARITY,
    /** A whole number. */
    COUNT,
    /**
     * A calendar year, 2000 to 2099, as a whole number (step 10-10): a yearly row's year. Grounding takes it as a
     * count, so "2023 was your highest year" rests on the row for 2023; a year no result returned stays ungrounded.
     */
    YEAR,
    /** An ISO date. */
    DATE,
    /** A month, {@code yyyy-MM}. */
    MONTH,
    /**
     * A period's own label (step 8d): a month {@code 2026-03}, a calendar quarter {@code 2026-Q3}, a range
     * {@code 2026-01 to 2026-04}, or {@code SAME}.
     */
    PERIOD,
    /** A category name (public, seeded or user-chosen labels). */
    CATEGORY,
    /** A merchant's outbound text: redacted and guard-checked, or {@code MERCHANT WITHHELD}. */
    MERCHANT,
    /** An account alias of this turn ({@code CHECKING-1}), never the account itself. */
    ALIAS,
    /** An enum constant's name. */
    ENUM,
    /** A per-turn reference ({@code t1}, {@code c1}, {@code a1}, {@code s1}) issued in this turn. */
    REF,
    /** An alert setting's property name ({@code min-increase-percent}). */
    SETTING,
    /** True or false. */
    FLAG,
    /** A tool parameter's name as its schema has it, or {@code (unknown)}; never a name the model invented. */
    PARAM,
    /** One of the fixed tool-error messages ({@code ToolProblem}). */
    MESSAGE,
    /** Free text: only the outbound question (1–1,000 characters, without {@code < > { }}). */
    TEXT,
    /**
     * A conversation's memory (CHT-06, §7): an earlier answer as shown or the summary of older turns, 1–4,000
     * characters without {@code < > { }}, with every figure already replaced ({@code SummaryFigureStripper}).
     */
    HISTORY
}
