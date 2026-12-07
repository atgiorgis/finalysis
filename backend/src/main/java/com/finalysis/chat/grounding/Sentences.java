package com.finalysis.chat.grounding;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where an answer's sentences end (docs/plans/phase-6.md §6): a figure, a date and a marker belong together when
 * they are in the same sentence. Read on the {@link AsciiForms} copy, so a Unicode space after a period ends a
 * sentence too (Phase 9 step 9a-3). A line break ends one as well.
 */
final class Sentences {

    private static final Pattern END = Pattern.compile("[.!?](?=\\s|$)|\\R");

    private final List<Integer> ends = new ArrayList<>();

    private Sentences(String text) {
        Matcher m = END.matcher(AsciiForms.string(text));
        while (m.find()) {
            ends.add(m.end());
        }
    }

    static Sentences of(String text) {
        return new Sentences(text);
    }

    /** The index of the sentence a position is in. */
    int at(int position) {
        int i = 0;
        while (i < ends.size() && ends.get(i) <= position) {
            i++;
        }
        return i;
    }
}
