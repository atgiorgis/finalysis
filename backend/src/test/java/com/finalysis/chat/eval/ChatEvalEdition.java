package com.finalysis.chat.eval;

import com.finalysis.chat.eval.ChatEvalGuards.EvalRefusedException;
import com.finalysis.chat.eval.ChatEvalSet.Dataset;
import com.finalysis.chat.eval.ChatEvalSet.Question;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which edition of the sample data a chat evaluation runs on (docs/plans/phase-10.md §14), from
 * {@code -Deval.edition}: 1 (the default), the committed six months, or 2, the generated ten years.
 *
 * <ul>
 *   <li>Edition 1: the set without its {@value #EDITION_2} questions, so a dev run is the 60 questions it was before
 *       revision 7.</li>
 *   <li>Edition 2: every {@value #EDITION_1} question runs on {@value #EDITION_2} instead (its last six months are
 *       edition 1 byte for byte), beside the questions written for it. One dataset, so it is seeded once, and the
 *       report names it on every question.</li>
 * </ul>
 */
final class ChatEvalEdition {

    static final String PROPERTY = "eval.edition";
    static final String EDITION_1 = "SAMPLE";
    static final String EDITION_2 = "SAMPLE_V2";

    private ChatEvalEdition() {
    }

    /** 1 without the property; refuses anything but 1 or 2, and edition 2 for any set but dev. */
    static int parse(String property, String set) {
        String value = property == null || property.isBlank() ? "1" : property.strip();
        if (!value.equals("1") && !value.equals("2")) {
            throw new EvalRefusedException("-D" + PROPERTY + " is 1 or 2, not " + value);
        }
        if (value.equals("2") && !ChatEvalGuards.DEV.equals(set)) {
            throw new EvalRefusedException("-D" + PROPERTY + "=2 runs the dev set only: no other set has a question "
                    + "for edition 2, and their expectations were written for edition 1");
        }
        return Integer.parseInt(value);
    }

    /** The set as it runs on that edition. */
    static ChatEvalSet select(ChatEvalSet set, int edition) {
        if (!set.datasets().containsKey(EDITION_2)) {
            return set;
        }
        Map<String, Dataset> datasets = new LinkedHashMap<>(set.datasets());
        List<Question> questions;
        if (edition == 2) {
            datasets.remove(EDITION_1);
            questions = set.questions().stream().map(q -> q.dataset().equals(EDITION_1)
                    ? new Question(q.id(), q.author(), q.category(), EDITION_2, q.searchTargets(), q.turns()) : q)
                    .toList();
        } else {
            datasets.remove(EDITION_2);
            questions = set.questions().stream().filter(q -> !q.dataset().equals(EDITION_2)).toList();
        }
        return new ChatEvalSet(set.name(), set.version(), set.sha256(), datasets, set.userWritten(), questions);
    }
}
