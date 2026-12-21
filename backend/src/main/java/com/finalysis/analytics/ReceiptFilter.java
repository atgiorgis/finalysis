package com.finalysis.analytics;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * The receipt filter of a list (docs/plans/phase-10.md §26.4): only the transactions with a receipt attached, or
 * only those without, and among those with one only the ones whose receipt text matches some words. Words alone
 * mean "with a receipt".
 *
 * <p>A filter, and nothing more: what it reads of a receipt is whether one exists and whether it matches. No
 * caller of it gets the text, a line, or how well it matched.
 *
 * @param has   true: with a receipt; false: without; empty: both
 * @param words the search, as typed (already redacted where it came from a model); not with {@code has} false
 */
public record ReceiptFilter(Optional<Boolean> has, Optional<String> words) {

    public static final ReceiptFilter NONE = new ReceiptFilter(Optional.empty(), Optional.empty());

    /** The longest search, in characters, and the most words of it that are used. */
    public static final int MAX_LENGTH = 60;
    public static final int MAX_WORDS = 8;

    public ReceiptFilter {
        words = words.map(String::strip).filter(w -> !w.isEmpty());
        if (words.isPresent() && has.isEmpty()) {
            has = Optional.of(true);
        }
    }

    public static ReceiptFilter of(Boolean has, String words) {
        return new ReceiptFilter(Optional.ofNullable(has), Optional.ofNullable(words));
    }

    public boolean isEmpty() {
        return has.isEmpty();
    }

    /** Words asked for among the transactions without a receipt, which have none to match. */
    public boolean contradicts() {
        return words.isPresent() && !has.orElse(true);
    }

    /** Words that hold no letter or digit, or a search longer than {@value #MAX_LENGTH} characters. */
    public boolean unusable() {
        return words.isPresent() && (words.get().length() > MAX_LENGTH || wordsOf(words.get()).isEmpty());
    }

    /** The search's words as the match takes them. */
    public List<String> searchWords() {
        return words.map(ReceiptFilter::wordsOf).orElse(List.of());
    }

    /**
     * A search as words: lower case, split at anything that is not a letter or a digit, the first
     * {@value #MAX_WORDS}. This is the whole of what reaches the database's matching.
     */
    public static List<String> wordsOf(String typed) {
        return Arrays.stream(typed.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+"))
                .filter(word -> !word.isEmpty()).distinct().limit(MAX_WORDS).toList();
    }
}
