package com.finalysis.chat.tool;

import java.util.List;
import java.util.Optional;

/**
 * What a turn has shown the model, for resolving its arguments (docs/plans/phase-6.md §3.1, §4.3): aliases, category
 * names and merchants' outbound texts, mapped back to what the services take, and the search text prepared for the
 * search. Names that resolve to nothing are an error, never a zero.
 */
public interface ToolScope {

    Optional<Long> accountId(String alias);

    Optional<Long> categoryId(String name);

    /** Whether a text is the placeholder sent instead of a withheld merchant. */
    boolean isWithheldMerchant(String text);

    /**
     * The stored merchants that go out as exactly this text, whether or not the turn has shown it yet (§4.3); empty when
     * no merchant of the data does.
     */
    List<String> storedMerchants(String outboundText);

    /**
     * The merchants a name that is no outbound text may mean (docs/plans/phase-10.md §17.3), as outbound texts, best
     * first and at most {@code limit}: those whose name holds every word of it as a whole word ("Netflix" for
     * {@code NETFLIX.COM}), the way {@code search_transactions} matches a name, then those that share some word.
     *
     * @param everyWord true: only the names that hold every word
     */
    default List<String> merchantsNamedLike(String name, boolean everyWord, int limit) {
        return List.of();
    }

    /**
     * A search text prepared for {@code search_transactions} (§4.3): redacted like the question, checked by the
     * merchant rules, and embedded when a model is configured. Empty when it may not leave the machine.
     */
    Optional<SearchText> searchText(String typed);

    /**
     * Words to match against receipt text (docs/plans/phase-10.md §26.4): redacted like the question and checked by
     * the same rules as a search text, and nothing more. Never embedded, never sent anywhere: they are matched in
     * the database. Empty when the text is one that may not be used.
     */
    default Optional<String> receiptWords(String typed) {
        return Optional.empty();
    }
}
