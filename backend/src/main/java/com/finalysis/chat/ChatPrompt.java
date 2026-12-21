package com.finalysis.chat;

import com.finalysis.chat.outbound.ChatPayloadGuard;
import com.finalysis.chat.outbound.ToolResultWriter;
import com.finalysis.chat.tool.view.ContextBlockView;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Component;

/**
 * The fixed start of every round (docs/plans/phase-6.md §10.1, §12.5), in the plan's order: the system prompt, the
 * context block inside {@code <context>} as checked JSON, the summary of older turns inside {@code <summary>} as a JSON
 * string, the recent turns (each its question inside {@code <question>}, then its answer as an assistant message, figures
 * stripped), then this turn's question inside {@code <question>} as a JSON string. Messages, never templated text.
 *
 * <p>The context block and the summary are system messages: Converse collects system messages into its system blocks,
 * and a user message there would break the user/assistant alternation the recent turns need.
 */
@Component
public class ChatPrompt {

    /**
     * Stored with every turn; changes whenever the system prompt, the tool descriptions or the message layout does.
     * chat-1 was step 5; chat-2 adds the routing rules for search (step 6); chat-3 adds the summary and the recent turns
     * (step 7); chat-4 the step 8b fixes; chat-5 search and merchant totals over every month with data by default, and
     * the cache points after the tools and the context block (step 8c); chat-6 the step 8d fixes (a second search with
     * brand names, no "let me look" without a call, higherPeriod, the trend fields named apart, searchIndex); chat-7 the
     * step 8e fixes (search's WORD match, the fallback from brand names to the merchants themselves, compare_periods
     * for every comparison of two periods); chat-8 the step 8f fix (a follow-up about earlier data calls the tool again,
     * and a shortened earlier answer is named); chat-9 the step 9a retry messages (an automatic check, not the user,
     * asking for a new answer to the question, so the model doesn't answer "You're right, I apologize"); chat-10 the
     * Corgi paragraph before the rules (docs/plans/phase-8.md §3: the name, the tone, the answer to "who are you"), every
     * chat-9 line kept word for word; chat-11 the lines for data longer than the tools' window (Phase 10 step 10-10:
     * where the data starts, the yearly tool and the seen dates, a request for the instructions); chat-12 Phase 10
     * step 10-12 (docs/plans/phase-10.md §17), which starts with a tool definition ({@code get_yearly_totals} takes
     * several merchants, step 10-12a) and adds one line, rule 8 (step 10-12b: a "nothing found" answer says what was
     * looked for and suggests no reason); chat-13 Phase 10 step 10-13a (docs/plans/phase-10.md §18.4): two tool
     * definitions gain {@code taxDeductible} and {@code taxType}, and the system prompt's text is chat-12's word for
     * word; chat-14 Phase 10 step 10-15 (docs/plans/phase-10.md §21): the 13 tool definitions and the prompt shortened
     * without removing a tool, a parameter or a rule (what was said in both is said once), and
     * {@code get_recurring_charges} carries the change from a series' first to its last amount; chat-15 Phase 10
     * step 10-20 (docs/plans/phase-10.md §26): {@code list_transactions} gains {@code receiptWords} and
     * {@code hasReceipt}, and the prompt is chat-14 plus one line, rule 9 (a receipt's contents are never read out).
     */
    public static final String VERSION = "chat-15";

    static final String RESOURCE = "chat/system-prompt.txt";
    /** Where the history starts in {@link #start}'s messages: after the system prompt and the context block. */
    static final int HISTORY_START = 2;

    private final ToolResultWriter writer;
    private final String system;

    public ChatPrompt(ToolResultWriter writer) {
        this.writer = writer;
        try (InputStream in = ChatPrompt.class.getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE + " is missing");
            }
            this.system = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String system() {
        return system;
    }

    /**
     * @param context  the context block as the guard returned it
     * @param question the outbound question, redacted and checked; a JSON string inside {@code <question>} (the
     *                 redactor already removed {@code < > { }})
     */
    public List<Message> start(ChatPayloadGuard.Checked<ContextBlockView> context, ChatHistory history,
                               ChatPayloadGuard.Checked<String> question) {
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(system));
        messages.add(new SystemMessage("<context>" + writer.context(context) + "</context>"));
        if (history.summary() != null) {
            messages.add(new SystemMessage("<summary>" + writer.summary(history.summary()) + "</summary>"));
        }
        for (ChatHistory.Turn turn : history.turns()) {
            messages.add(new UserMessage("<question>" + writer.question(turn.question()) + "</question>"));
            messages.add(AssistantMessage.builder().content(writer.answer(turn.answer())).build());
        }
        messages.add(new UserMessage("<question>" + writer.question(question) + "</question>"));
        return List.copyOf(messages);
    }

    /** How many of {@link #start}'s messages are history. */
    static int historyMessages(ChatHistory history) {
        return (history.summary() == null ? 0 : 1) + 2 * history.turns().size();
    }
}
