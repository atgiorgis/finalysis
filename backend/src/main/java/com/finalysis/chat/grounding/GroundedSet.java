package com.finalysis.chat.grounding;

import com.finalysis.chat.ToolStatus;
import com.finalysis.chat.outbound.ChatPayloadGuard;
import com.finalysis.chat.tool.view.DataNotesView;
import com.finalysis.chat.tool.view.OutboundKind;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The figures an answer may use (docs/plans/phase-6.md §5.3), built from the turn's tool results <em>as they were
 * sent</em>: the outbound JSON, read with its view's field kinds, so nothing the model didn't see can ground a figure
 * and a number inside a merchant name never does (only money, percent, ratio, number and count fields are read).
 * Each value points at the ref of the nearest object around it that has one, and at its path inside that object.
 * <ul>
 *   <li>money fields (and alert quantities in money) → magnitude at scale 2;</li>
 *   <li>ratios ("13.55 times the median") → kept apart: they match a two-decimal figure exactly, never rounded;</li>
 *   <li>percent fields → magnitude at scale 1;</li>
 *   <li>counts (and quantities in counts or days) → integers;</li>
 *   <li>for counts only: the whole numbers in the user's question and in the arguments of this turn's successful tool
 *       calls ("your top 5 merchants"), which point at no ref.</li>
 * </ul>
 * Error results ground nothing.
 */
public final class GroundedSet {

    public enum Kind { MONEY, RATIO, PERCENT, COUNT }

    /**
     * One value of the set.
     *
     * @param returned the value as the result wrote it, signed ({@code -1183.67}); null for the question's numbers
     * @param ref      the ref of the object around it, or null (the question, the arguments, an unreferenced total)
     * @param field    its path inside that object ({@code spending}, {@code months[2026-08].net}), or where it came from
     * @param result   the index of its tool result in the turn, or -1
     */
    public record Value(Kind kind, BigDecimal magnitude, String returned, String ref, String field, int result) {
    }

    /**
     * A row's first or last seen date and the transaction it is the date of (docs/plans/phase-10.md §17.1, part A4):
     * a date field with a ref field beside it named after it ({@code firstSeen} and {@code firstSeenTxn}).
     *
     * @param ref    the ref of the row that carries the date
     * @param txnRef the ref of the transaction on that date
     */
    public record SeenDate(String ref, LocalDate date, String txnRef) {
    }

    /** What a date field's transaction ref is named: the field's own name, then this. */
    static final String TXN_SUFFIX = "Txn";

    static final String QUESTION = "(question)";
    static final String ARGUMENTS = "(arguments)";
    static final String DATES = "(dates)";

    /**
     * The month fields that say what a result covers, not what a row is about: the months a row is compared with
     * ({@link KnownDates#resultMonth}) don't come with them.
     */
    private static final Set<String> RANGE_BOUNDS = Set.of("from", "to", "earlierDataFrom", "latestMonth",
            "latestCompleteMonth");

    private static final Pattern MONTH_IN_PERIOD = Pattern.compile("20\\d{2}-(?:0[1-9]|1[0-2])");

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern WHOLE = Pattern.compile("\\d+");

    private final List<Value> values;
    private final Set<String> labels;
    private final List<SeenDate> seenDates;
    private final KnownDates dates;

    private GroundedSet(List<Value> values, Set<String> labels, List<SeenDate> seenDates, KnownDates dates) {
        this.values = List.copyOf(values);
        this.labels = Set.copyOf(labels);
        this.seenDates = List.copyOf(seenDates);
        this.dates = dates;
    }

    public static GroundedSet of(TurnEvidence evidence, ChatPayloadGuard guard) {
        List<Value> values = new ArrayList<>();
        List<SeenDate> seenDates = new ArrayList<>();
        KnownDates dates = new KnownDates();
        Set<String> labels = new LinkedHashSet<>(evidence.names());
        List<TurnEvidence.Result> results = evidence.results();
        for (int i = 0; i < results.size(); i++) {
            TurnEvidence.Result r = results.get(i);
            if (r.outcome().status() != ToolStatus.OK || r.outcome().view() == null) {
                continue;
            }
            JsonNode envelope = JSON.readTree(r.outcome().json());
            Walk walk = new Walk(guard, values, labels, seenDates, dates, i);
            walk.object(envelope.get("result"), r.outcome().view().getClass(), null, "");
            // a note's count of uncategorized transactions was sent too, so an answer may give it (step 10-12b)
            for (JsonNode note : envelope.path("dataNotes").values()) {
                if (DataNotesView.Uncategorized.TYPE.equals(note.path("type").asString(""))) {
                    walk.object(note, DataNotesView.Uncategorized.class, null, "dataNotes.");
                }
            }
            arguments(r.call().arguments(), values);
        }
        Matcher m = WHOLE.matcher(evidence.question() == null ? "" : evidence.question());
        while (m.find()) {
            values.add(new Value(Kind.COUNT, new BigDecimal(new BigInteger(m.group())), null, null, QUESTION, -1));
        }
        // the dates the model was given besides the results: the context block's and the question's own
        for (String given : evidence.contextDates()) {
            if (given != null && given.length() == 10) {
                date(given).ifPresent(dates::today);
            } else {
                month(given).ifPresent(dates::month);
            }
        }
        String question = evidence.question() == null ? "" : evidence.question();
        DateExtractor.dates(question).forEach(found -> dates.day(found.date()));
        DateExtractor.months(question).forEach(found -> dates.month(found.month()));
        // a bare year is a figure to the extractor: the year of a known date grounds it (step 10-12b)
        dates.years().stream().sorted().forEach(year -> values.add(
                new Value(Kind.COUNT, BigDecimal.valueOf(year), null, null, DATES, -1)));
        return new GroundedSet(values, labels, seenDates, dates);
    }

    /** The dates an answer may state. */
    KnownDates dates() {
        return dates;
    }

    private static Optional<LocalDate> date(String text) {
        try {
            return Optional.of(LocalDate.parse(text));
        } catch (DateTimeParseException | NullPointerException e) {
            return Optional.empty();
        }
    }

    private static Optional<YearMonth> month(String text) {
        try {
            return Optional.of(YearMonth.parse(text));
        } catch (DateTimeParseException | NullPointerException e) {
            return Optional.empty();
        }
    }

    /** The rows' first and last seen dates, each with its transaction's ref. */
    public List<SeenDate> seenDates() {
        return seenDates;
    }

    public List<Value> values() {
        return values;
    }

    /** The labels this turn sent (merchants, categories, aliases) and the names the caller gave. */
    public Set<String> labels() {
        return labels;
    }

    /** The whole numbers among a call's arguments, at any depth. */
    private static void arguments(String text, List<Value> values) {
        if (text == null || text.isBlank()) {
            return;
        }
        JsonNode arguments;
        try {
            arguments = JSON.readTree(text);
        } catch (JacksonException e) {
            return;
        }
        collectIntegers(arguments, values);
    }

    private static void collectIntegers(JsonNode node, List<Value> values) {
        if (node.isIntegralNumber()) {
            values.add(new Value(Kind.COUNT, new BigDecimal(node.bigIntegerValue()).abs(), node.asString(), null,
                    ARGUMENTS, -1));
        }
        for (JsonNode child : node.values()) {
            collectIntegers(child, values);
        }
    }

    /** One result's walk: the JSON beside the view type's layout. */
    private record Walk(ChatPayloadGuard guard, List<Value> values, Set<String> labels, List<SeenDate> seenDates,
                        KnownDates dates, int result) {

        void object(JsonNode node, Class<?> type, String outerRef, String outerPath) {
            if (node == null || !node.isObject()) {
                return;
            }
            Map<String, ChatPayloadGuard.Field> fields = guard.classify(type).stream()
                    .collect(Collectors.toMap(f -> f.component().getName(), Function.identity()));
            ChatPayloadGuard.Field refField = fields.get("ref");
            boolean own = refField != null && refField.kind() == OutboundKind.REF && node.path("ref").isString();
            String ref = own ? node.get("ref").stringValue() : outerRef;
            String path = own ? "" : outerPath;
            // an object's own from and to: every month between is one the result covers
            ChatPayloadGuard.Field from = fields.get("from");
            ChatPayloadGuard.Field to = fields.get("to");
            if (from != null && to != null && from.kind() == OutboundKind.MONTH && to.kind() == OutboundKind.MONTH) {
                month(node.path("from").asString(null)).ifPresent(first ->
                        month(node.path("to").asString(null)).ifPresent(last -> dates.span(first, last)));
            }
            for (Map.Entry<String, JsonNode> property : node.properties()) {
                ChatPayloadGuard.Field field = fields.get(property.getKey());
                if (field == null) {
                    continue;
                }
                String at = path + property.getKey();
                JsonNode value = property.getValue();
                if (own && field.kind() == OutboundKind.DATE && value.isString()) {
                    seenDate(node, fields, property.getKey(), value.stringValue(), ref);
                }
                if (field.kind() != null) {
                    if (value.isArray()) {
                        value.values().forEach(v -> leaf(field.kind(), v, node, ref, at));
                    } else {
                        leaf(field.kind(), value, node, ref, at);
                    }
                } else if (value.isArray()) {
                    int index = 0;
                    for (JsonNode element : value.values()) {
                        String key = element.path("month").isString() ? element.get("month").stringValue()
                                : Integer.toString(index);
                        object(element, field.nestedRecord(), ref, at + "[" + key + "].");
                        index++;
                    }
                } else {
                    object(value, field.nestedRecord(), ref, at + ".");
                }
            }
        }

        /** A date of a row with its transaction's ref beside it. */
        private void seenDate(JsonNode row, Map<String, ChatPayloadGuard.Field> fields, String name, String date,
                              String ref) {
            ChatPayloadGuard.Field txn = fields.get(name + TXN_SUFFIX);
            JsonNode txnRef = row.path(name + TXN_SUFFIX);
            if (txn == null || txn.kind() != OutboundKind.REF || !txnRef.isString()) {
                return;
            }
            try {
                seenDates.add(new SeenDate(ref, LocalDate.parse(date), txnRef.stringValue()));
            } catch (DateTimeParseException e) {
                // not a date: nothing to cite
            }
        }

        private void leaf(OutboundKind kind, JsonNode value, JsonNode parent, String ref, String path) {
            if (value == null || value.isNull()) {
                return;
            }
            switch (kind) {
                case MONEY -> add(Kind.MONEY, value, ref, path);
                case RATIO -> add(Kind.RATIO, value, ref, path);
                case PERCENT -> add(Kind.PERCENT, value, ref, path);
                case COUNT -> add(Kind.COUNT, value, ref, path);
                case YEAR -> {
                    add(Kind.COUNT, value, ref, path);
                    if (value.isIntegralNumber()) {
                        dates.rowYear(value.intValue());
                    }
                }
                case DATE -> date(value.asString()).ifPresent(dates::day);
                case MONTH -> month(value.asString()).ifPresent(RANGE_BOUNDS.contains(name(path))
                        ? dates::month : dates::resultMonth);
                case PERIOD -> {
                    Matcher m = MONTH_IN_PERIOD.matcher(value.asString());
                    while (m.find()) {
                        dates.resultMonth(YearMonth.parse(m.group()));
                    }
                }
                case NUMBER -> {
                    // an alert quantity: its unit is the sibling field
                    switch (parent.path("unit").asString("")) {
                        case "MONEY" -> add(Kind.MONEY, value, ref, path);
                        case "RATIO" -> add(Kind.RATIO, value, ref, path);
                        case "PERCENT" -> add(Kind.PERCENT, value, ref, path);
                        case "COUNT", "DAYS" -> add(Kind.COUNT, value, ref, path);
                        default -> { }
                    }
                }
                case MERCHANT, CATEGORY, ALIAS -> labels.add(value.asString());
                default -> { }
            }
        }

        /** A path's last field name. */
        private static String name(String path) {
            return path.substring(path.lastIndexOf('.') + 1);
        }

        private void add(Kind kind, JsonNode value, String ref, String path) {
            String text = value.asString();
            BigDecimal magnitude;
            try {
                magnitude = new BigDecimal(text).abs();
            } catch (NumberFormatException e) {
                return;
            }
            values.add(new Value(kind, magnitude, text, ref, path, result));
        }
    }
}
