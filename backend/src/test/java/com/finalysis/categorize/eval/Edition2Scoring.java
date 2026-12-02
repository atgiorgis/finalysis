package com.finalysis.categorize.eval;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Scores categorization on edition 2 of the sample data against the generator's answer key
 * (docs/plans/phase-10.md §14), by transaction and by merchant. Counted in Java from what the database holds after
 * the rules, or after the rules and Corgi; nothing here calls a model.
 *
 * <p>A merchant is a cleaned merchant and a direction (money in or out), as the AI stage sends it; transfers the
 * detection linked have no merchant to categorize and count as one "merchant" each by their description.
 */
final class Edition2Scoring {

    private Edition2Scoring() {
    }

    /** One imported transaction: what the key expects and what the database holds. */
    record Row(String merchant, boolean moneyOut, String expected, String predicted, String source,
               String reviewReason, boolean transfer) {

        /** RULE, AI, USER, or NONE; a linked transfer the rules left without a category counts as the rules'. */
        String by() {
            return source != null ? source : transfer ? "RULE" : "NONE";
        }

        String shown() {
            return predicted != null ? predicted : transfer ? "Transfer" : null;
        }

        boolean categorized() {
            return shown() != null;
        }

        boolean correct() {
            return Objects.equals(shown(), expected);
        }
    }

    /** Counts over transactions or over merchants. */
    record Counts(int total, int byRules, int byAi, int review, int wrong, int correct) {

        BigDecimal percent(int part) {
            return total == 0 ? BigDecimal.ZERO
                    : BigDecimal.valueOf(part).multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(total), 1, RoundingMode.HALF_UP);
        }
    }

    /** A merchant the key disagrees with, or that was left for review. */
    record Miss(String merchant, String direction, String expected, String predicted, String source, int transactions) {
    }

    /**
     * @param wrong  merchants categorized differently from the key, most transactions first
     * @param review merchants left without a category, most transactions first
     */
    record Score(Counts transactions, Counts merchants, List<Miss> wrong, List<Miss> review) {
    }

    static Score of(List<Row> rows) {
        Counts transactions = counts(rows.stream().map(List::of).toList());
        Map<String, List<Row>> byMerchant = new LinkedHashMap<>();
        for (Row row : rows) {
            byMerchant.computeIfAbsent(row.merchant() + "|" + (row.moneyOut() ? "OUT" : "IN"),
                    key -> new ArrayList<>()).add(row);
        }
        Counts merchants = counts(List.copyOf(byMerchant.values()));
        List<Miss> wrong = new ArrayList<>();
        List<Miss> review = new ArrayList<>();
        byMerchant.forEach((key, group) -> {
            String merchant = key.substring(0, key.lastIndexOf('|'));
            String direction = key.substring(key.lastIndexOf('|') + 1);
            Map<String, Integer> misses = new LinkedHashMap<>();
            int unsorted = 0;
            for (Row row : group) {
                if (!row.categorized()) {
                    unsorted++;
                } else if (!row.correct()) {
                    misses.merge(row.expected() + "|" + row.shown() + "|" + row.by(), 1, Integer::sum);
                }
            }
            misses.forEach((miss, count) -> {
                String[] parts = miss.split("\\|");
                wrong.add(new Miss(merchant, direction, parts[0], parts[1], parts[2], count));
            });
            if (unsorted > 0) {
                Row first = group.stream().filter(row -> !row.categorized()).findFirst().orElseThrow();
                review.add(new Miss(merchant, direction, first.expected(), null, first.reviewReason(), unsorted));
            }
        });
        Comparator<Miss> most = Comparator.comparingInt(Miss::transactions).reversed().thenComparing(Miss::merchant);
        wrong.sort(most);
        review.sort(most);
        return new Score(transactions, merchants, List.copyOf(wrong), List.copyOf(review));
    }

    /**
     * Each group is one unit (a transaction, or a merchant's transactions). A merchant counts as Corgi's when any of
     * its transactions is, as left for review when any has no category, and as wrong when any differs from the key.
     */
    private static Counts counts(List<List<Row>> groups) {
        int byRules = 0;
        int byAi = 0;
        int review = 0;
        int wrong = 0;
        int correct = 0;
        for (List<Row> group : groups) {
            boolean unsorted = group.stream().anyMatch(row -> !row.categorized());
            boolean ai = group.stream().anyMatch(row -> row.by().equals("AI"));
            boolean miss = group.stream().anyMatch(row -> row.categorized() && !row.correct());
            if (unsorted) {
                review++;
            } else if (ai) {
                byAi++;
            } else {
                byRules++;
            }
            if (miss) {
                wrong++;
            } else if (!unsorted) {
                correct++;
            }
        }
        return new Counts(groups.size(), byRules, byAi, review, wrong, correct);
    }
}
