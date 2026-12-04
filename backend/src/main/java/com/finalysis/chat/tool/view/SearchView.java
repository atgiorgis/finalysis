package com.finalysis.chat.tool.view;

import static com.finalysis.chat.tool.view.OutboundKind.*;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * {@code search_transactions} (§4.3, step 8b): the categories the search matched, then candidate merchants, name matches
 * first, each with what it spent over the range (a positive amount = money out after refunds) by its ref; and how much
 * of the data search by meaning covers. The search text itself is never sent back.
 *
 * @param byMeaning   false when the search used names only (no embedding model, or its call failed)
 * @param searchIndex only when search by meaning can't yet find every merchant in the data; left out otherwise.
 *                    Step 8d: its counts were a bare {@code merchants: 30} beside the candidates, which the model read
 *                    as "found 30 merchants" (dev run 2, d-s05); nested, named for what they count, and sent only when
 *                    they matter
 *
 * @param earlierDataFrom only when the tool chose the range itself and the data starts before {@code from}: the
 *                        data's first month (step 10-10). {@code from} is then where this result starts, not where
 *                        the data does. Left out otherwise, so a result on a short history is unchanged
 */
public record SearchView(@Outbound(MONTH) String from, @Outbound(MONTH) String to, @Outbound(FLAG) Boolean byMeaning,
                         List<CategoryMatch> categories, List<Candidate> candidates,
                         @JsonInclude(JsonInclude.Include.NON_NULL) SearchIndex searchIndex,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Outbound(MONTH) String earlierDataFrom) {

    /** Without {@code earlierDataFrom}: the range was given, or nothing was cut. */
    public SearchView(String from, String to, Boolean byMeaning, List<CategoryMatch> categories, List<Candidate> candidates, SearchIndex searchIndex) {
        this(from, to, byMeaning, categories, candidates, searchIndex, null);
    }

    /**
     * The search index against the data, not this search's results.
     *
     * @param merchantsInData     distinct merchants in all of the data
     * @param searchableByMeaning of those, the ones search by meaning can find (fewer than {@code merchantsInData})
     */
    public record SearchIndex(@Outbound(COUNT) Integer merchantsInData, @Outbound(COUNT) Integer searchableByMeaning) {
    }

    /** A category the search matched: by its name ({@code NAME}) or by meaning ({@code MEANING}, with similarity). */
    public record CategoryMatch(@Outbound(CATEGORY) String category, @Outbound(ENUM) String match,
                                @Outbound(SIMILARITY) String similarity) {
    }

    /**
     * @param match      {@code NAME} (every word of the search in the name), {@code WORD} (some word of it, step 8e),
     *                   {@code MEANING}, or {@code CATEGORY} (a merchant of a matched category)
     * @param similarity cosine similarity, two decimals (a {@code CATEGORY} candidate's is its category's); null when
     *                   found by a name. Not a figure for the answer
     * @param firstSeen  the date of the merchant's earliest transaction in all the data, whatever {@code from} and
     *                   {@code to} are (step 10-10), with that transaction's ref; {@code lastSeen} the latest
     */
    public record Candidate(@Outbound(REF) String ref, @Outbound(MERCHANT) String merchant,
                            @Outbound(ENUM) String match, @Outbound(SIMILARITY) String similarity,
                            @Outbound(CATEGORY) String category, @Outbound(MONEY) String spent,
                            @Outbound(COUNT) Integer count, @Outbound(DATE) String firstSeen,
                            @Outbound(REF) String firstSeenTxn, @Outbound(DATE) String lastSeen,
                            @Outbound(REF) String lastSeenTxn) {

        /** A candidate without transactions in the data. */
        public Candidate(String ref, String merchant, String match, String similarity, String category, String spent,
                         Integer count) {
            this(ref, merchant, match, similarity, category, spent, count, null, null, null, null);
        }
    }
}
