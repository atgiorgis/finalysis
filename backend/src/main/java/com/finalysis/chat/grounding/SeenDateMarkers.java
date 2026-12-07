package com.finalysis.chat.grounding;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A date claim cites its transaction (docs/plans/phase-10.md §17.1, part A4). A merchant's row carries
 * {@code firstSeen} and {@code lastSeen} with the refs of those transactions, and a model that writes "your first
 * payment was on June 1, 2019" tends to mark the row, whose citation opens the row's own months, not the payment.
 * So when a sentence states a date that is the first or last seen date of a row its marker cites, the marker is
 * rewritten to that date's transaction. The row stays cited beside it only when the same sentence also quotes one of
 * the row's figures. Nothing else of the answer changes.
 */
final class SeenDateMarkers {

    private SeenDateMarkers() {
    }

    /**
     * @param text    the answer with only issued refs in its markers
     * @param markers its markers, as {@link CitationMarkers#parse} found them
     * @return the text with those markers rewritten; the same text when no date claim is cited through its row
     */
    static String rewrite(String text, List<CitationMarkers.Marker> markers, GroundedSet set) {
        if (markers.isEmpty() || set.seenDates().isEmpty()) {
            return text;
        }
        List<DateExtractor.Found> dates = DateExtractor.dates(text);
        if (dates.isEmpty()) {
            return text;
        }
        Sentences sentences = Sentences.of(text);
        List<Figure> figures = FigureExtractor.extract(text, set.labels());

        // each marker group, by where it starts, with its refs as they will be written
        Map<Integer, int[]> spans = new LinkedHashMap<>();
        Map<Integer, List<String>> refs = new LinkedHashMap<>();
        for (CitationMarkers.Marker marker : markers) {
            spans.putIfAbsent(marker.start(), new int[] {marker.start(), marker.end()});
            refs.computeIfAbsent(marker.start(), start -> new ArrayList<>()).add(marker.ref());
        }
        boolean changed = false;
        for (Map.Entry<Integer, List<String>> group : refs.entrySet()) {
            int sentence = sentences.at(group.getKey());
            Set<String> written = new LinkedHashSet<>();
            for (String ref : group.getValue()) {
                List<String> txns = set.seenDates().stream()
                        .filter(seen -> seen.ref().equals(ref))
                        .filter(seen -> dates.stream().anyMatch(d -> d.date().equals(seen.date())
                                && sentences.at(d.start()) == sentence))
                        .map(GroundedSet.SeenDate::txnRef).distinct().toList();
                written.addAll(txns);
                if (txns.isEmpty() || quotes(figures, sentences, sentence, ref, set)) {
                    written.add(ref);
                }
                changed |= !txns.isEmpty();
            }
            group.setValue(List.copyOf(written));
        }
        if (!changed) {
            return text;
        }
        StringBuilder out = new StringBuilder();
        int last = 0;
        for (Map.Entry<Integer, int[]> span : spans.entrySet()) {
            out.append(text, last, span.getValue()[0]).append('[')
                    .append(String.join(", ", refs.get(span.getKey()))).append(']');
            last = span.getValue()[1];
        }
        return out.append(text, last, text.length()).toString();
    }

    /** Whether a figure of this sentence is one of the values under the ref. */
    private static boolean quotes(List<Figure> figures, Sentences sentences, int sentence, String ref,
                                  GroundedSet set) {
        return figures.stream().filter(f -> sentences.at(f.start()) == sentence)
                .anyMatch(f -> GroundingMatcher.matches(f, set).stream().anyMatch(v -> ref.equals(v.ref())));
    }
}
