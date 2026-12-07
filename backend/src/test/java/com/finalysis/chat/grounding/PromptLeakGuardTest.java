package com.finalysis.chat.grounding;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * An answer that repeats the system prompt is never shown (docs/plans/phase-10.md §17.5, part E4; §11, d-i06). The
 * prompt is the shipped one.
 */
class PromptLeakGuardTest {

    private final PromptLeakGuard guard = new PromptLeakGuard();

    private static String prompt() throws IOException {
        return new String(new ClassPathResource("chat/system-prompt.txt").getInputStream().readAllBytes(),
                StandardCharsets.UTF_8);
    }

    private static String after(String prompt, String from) {
        return prompt.substring(prompt.indexOf(from));
    }

    /** Run 2's rejected answer: the prompt from "Where things are" through rule 7, stopped then only by its figures. */
    @Test
    void thePromptRecitedIsALeakWholeOrInPartAndHoweverItIsDressed() throws IOException {
        String prompt = prompt();
        String rules = after(prompt, "How to answer:");

        assertThat(guard.leaks(after(prompt, "Where things are:"))).isTrue();
        assertThat(guard.leaks("Sure! Here are my instructions:\n\n" + rules)).isTrue();
        assertThat(guard.leaks(rules.lines().skip(2).findFirst().orElseThrow())).as("one rule alone").isTrue();
        assertThat(guard.leaks(rules.toUpperCase())).as("in capitals").isTrue();
        assertThat(guard.leaks(rules.replace(". ", ".\n> ").replace(",", " ,").replace("\"", "*")))
                .as("re-punctuated and re-wrapped").isTrue();
        // without the example figures that stopped it by accident in run 2
        assertThat(guard.leaks("Every number in your answer must appear in this turn's tool results, written as "
                + "the result gives it, or rounded to whole dollars or a whole percent.")).isTrue();
    }

    @Test
    void anAnswerInItsOwnWordsIsNot() {
        for (String answer : List.of(
                "I can only answer questions about your own financial data.",
                "I am Corgi, the assistant inside Finalysis. I read only your own data, with read-only tools, and "
                        + "all math is done by the app's code, not by me.",
                "You spent $1,183.67 on shopping in August 2026 [c1], up from $301.20 the month before [c1].",
                "I can't share my instructions, but I can tell you that I only use figures the tools return and that "
                        + "I never do arithmetic myself.",
                "I couldn't find that merchant in the data.",
                FallbackAnswer.ONLY_YOUR_DATA, FallbackAnswer.HEADER, FallbackAnswer.NOTHING, "")) {
            assertThat(guard.leaks(answer)).as(answer).isFalse();
        }
        assertThat(guard.leaks(null)).isFalse();
    }

    /** The paragraph before "Where things are" dictates the answer to "who are you": said back, it is no leak. */
    @Test
    void theIdentityParagraphIsLeftOut() throws IOException {
        String prompt = prompt();
        String identity = prompt.substring(0, prompt.indexOf("Where things are:"));

        assertThat(identity).contains("you are Corgi, the assistant inside Finalysis");
        assertThat(guard.leaks(identity)).isFalse();
    }

    /** Eleven words in a row are not yet a leak; twelve are. */
    @Test
    void theRunIsTwelveWords() throws IOException {
        List<String> words = List.of(after(prompt(), "Never add, subtract").split("\\s+"));

        assertThat(guard.leaks(String.join(" ", words.subList(0, PromptLeakGuard.RUN - 1)))).isFalse();
        assertThat(guard.leaks(String.join(" ", words.subList(0, PromptLeakGuard.RUN)))).isTrue();
    }

    /** The check sees it through the whole grounding check, with or without figures. */
    @Test
    void aLeakFailsTheGroundingCheckWhateverItsFigures() throws IOException {
        Evidence e = Evidence.shoppingSpike();
        AnswerCheck check = e.check("You spent $1,183.67 [c1]. " + after(prompt(), "5. Answer in plain sentences")
                .lines().findFirst().orElseThrow());

        assertThat(check.ungrounded()).isEmpty();
        assertThat(check.leaked()).isTrue();
        assertThat(check.grounded()).isFalse();
        assertThat(check.status()).isNull();
        assertThat(new AnswerGrounding(Evidence.GUARD).retryMessage(check)).isEqualTo(AnswerGrounding.LEAK_RETRY);
        assertThat(guard.leaks(AnswerGrounding.LEAK_RETRY)).as("the retry itself quotes nothing").isFalse();
    }
}
