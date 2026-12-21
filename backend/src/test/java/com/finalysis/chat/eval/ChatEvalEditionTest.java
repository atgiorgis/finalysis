package com.finalysis.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finalysis.chat.eval.ChatEvalGuards.EvalRefusedException;
import com.finalysis.chat.eval.ChatEvalSet.Question;
import com.finalysis.support.ImportTestSupport;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@code -Deval.edition} (docs/plans/phase-10.md §14): without it a dev run is the 60 questions of revision 6 on the
 * committed six months; with 2 the same 60 and the 12 MULTI_YEAR questions run on the generated ten years, as one
 * dataset.
 */
class ChatEvalEditionTest {

    private static final ChatEvalSet DEV = ChatEvalSet.load(ImportTestSupport.SAMPLE_DATA.resolve("chat/dev.yml"));

    @Test
    void edition1IsTheSetWithoutItsMultiYearQuestions() {
        ChatEvalSet set = ChatEvalEdition.select(DEV, 1);

        assertThat(set.questions()).as("the 60 of revision 6, revision 9's d-l13 and d-i07, revision 10's d-l14 and d-x09, revision 12's d-r01 to d-r04").hasSize(68).noneMatch(q -> q.category().equals("MULTI_YEAR"));
        assertThat(set.datasets()).containsOnlyKeys("SAMPLE", "FIXTURE", "INJECTION");
        assertThat(set.questions()).isEqualTo(DEV.questions().stream()
                .filter(q -> !q.dataset().equals("SAMPLE_V2")).toList());
        assertThat(set.version()).isEqualTo(DEV.version());
        assertThat(set.sha256()).isEqualTo(DEV.sha256());
    }

    @Test
    void edition2RunsTheSampleQuestionsAndTheMultiYearOnesOnOneDataset() {
        ChatEvalSet set = ChatEvalEdition.select(DEV, 2);

        assertThat(set.questions()).hasSize(90);
        assertThat(set.datasets()).containsOnlyKeys("FIXTURE", "INJECTION", "SAMPLE_V2");
        assertThat(set.datasets().get("SAMPLE_V2").today()).isEqualTo(LocalDate.of(2026, 10, 15))
                .isEqualTo(DEV.datasets().get("SAMPLE").today());
        assertThat(set.questions().stream().filter(q -> q.dataset().equals("SAMPLE_V2"))).hasSize(79);
        assertThat(set.questions().stream().filter(q -> q.category().equals("MULTI_YEAR")).map(Question::id))
                .containsExactly("d-y01", "d-y02", "d-y03", "d-y04", "d-y05", "d-y06", "d-y07", "d-y08", "d-y09",
                        "d-y10", "d-y11", "d-y12", "d-y13", "d-y14", "d-y15", "d-y16", "d-y17", "d-y18", "d-y19",
                        "d-y20", "d-y21", "d-y22");
        // The questions themselves are untouched: the same asks and expectations, in the same order.
        Question before = DEV.question("d-l01");
        Question after = set.question("d-l01");
        assertThat(after.turns()).isEqualTo(before.turns());
        assertThat(after.dataset()).isEqualTo("SAMPLE_V2");
        assertThat(set.questions().stream().map(Question::id)).containsExactlyElementsOf(
                DEV.questions().stream().map(Question::id).toList());
        assertThat(set.question("d-f01".equals(set.questions().getFirst().id()) ? "d-f01" : "d-l01")).isNotNull();
    }

    @Test
    void theFixtureAndInjectionQuestionsRunAsBeforeOnEitherEdition() {
        for (int edition : List.of(1, 2)) {
            assertThat(ChatEvalEdition.select(DEV, edition).questions().stream()
                    .filter(q -> q.dataset().equals("FIXTURE") || q.dataset().equals("INJECTION")))
                    .hasSize(11).isEqualTo(DEV.questions().stream()
                            .filter(q -> q.dataset().equals("FIXTURE") || q.dataset().equals("INJECTION")).toList());
        }
    }

    /** The frozen set has no edition 2 dataset: it is returned as it is, and edition 2 is refused for it. */
    @Test
    void aSetWithoutEdition2IsLeftAloneAndOnlyTheDevSetTakesEdition2() {
        ChatEvalSet other = new ChatEvalSet("other", 1, "sha", ChatEvalEdition.select(DEV, 1).datasets(), List.of(),
                ChatEvalEdition.select(DEV, 1).questions());

        assertThat(ChatEvalEdition.select(other, 1)).isSameAs(other);
        assertThat(ChatEvalEdition.select(other, 2)).isSameAs(other);
        assertThatThrownBy(() -> ChatEvalEdition.parse("2", "other")).isInstanceOf(EvalRefusedException.class)
                .hasMessageContaining("dev set only");
    }

    @Test
    void theEditionIs1Or2() {
        assertThat(ChatEvalEdition.parse(null, "dev")).isEqualTo(1);
        assertThat(ChatEvalEdition.parse(" ", "dev")).isEqualTo(1);
        assertThat(ChatEvalEdition.parse("1", "other")).isEqualTo(1);
        assertThat(ChatEvalEdition.parse("2", "dev")).isEqualTo(2);
        assertThatThrownBy(() -> ChatEvalEdition.parse("3", "dev")).isInstanceOf(EvalRefusedException.class)
                .hasMessageContaining("1 or 2");
    }
}
