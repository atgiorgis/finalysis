package com.finalysis.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finalysis.ai.AiPath;
import com.finalysis.chat.eval.ChatEvalGuards.EvalRefusedException;
import com.finalysis.chat.eval.ChatLiveEvalIT.Guarded;
import com.finalysis.support.MavenCommand;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The owner's chat runs of step 10-8 (docs/plans/phase-10.md §14), each command walked as far as it goes without a
 * model: the system properties Maven gives the test JVM for exactly that command line ({@link MavenCommand}), which
 * evaluation class then runs, and that class's own guards on those properties. The run itself, on the edition 2 data
 * with a scripted model, is {@code ChatEvalEdition2WalkTest}.
 */
class ChatEvalCommandsTest {

    private static Guarded guarded(String command) {
        return ChatLiveEvalIT.guards(MavenCommand.parse(command)::property);
    }

    @ParameterizedTest
    @ValueSource(strings = {MavenCommand.RUN_1, MavenCommand.RUN_2, MavenCommand.RUN_3, MavenCommand.RUN_4,
            MavenCommand.RUN_SELF_HOSTED})
    void everyChatCommandRunsTheQuestionsAndNothingElse(String line) throws Exception {
        MavenCommand command = MavenCommand.parse(line);

        assertThat(command.property("finalysis.chat-eval")).isEqualTo("true");
        assertThat(command.property("finalysis.ai-eval")).isEqualTo("false");
        assertThat(command.property("eval.run")).as("the pom's default").isEqualTo("questions");
        assertThat(command.property("eval.max-cost")).isEqualTo("5.00");
        assertThat(command.runs(ChatLiveEvalIT.class)).isTrue();
        assertThat(command.runs(ChatSearchSweepIT.class)).isFalse();
        for (String other : new String[] {"com.finalysis.categorize.eval.CategorizationLiveEvalIT",
                "com.finalysis.categorize.eval.Edition2CategorizationEvalIT"}) {
            assertThat(command.runs(Class.forName(other))).as(other).isFalse();
        }
    }

    @Test
    void sonnetOnEdition1IsTheSixtyQuestionsAtTheAppsTurnCostLimit() {
        Guarded run = guarded(MavenCommand.RUN_1);

        assertThat(run.set()).isEqualTo("dev");
        assertThat(run.edition()).isEqualTo(1);
        assertThat(run.target().ollama()).isFalse();
        assertThat(run.model()).isEqualTo(MavenCommand.SONNET);
        assertThat(run.maxTurnCost()).as("the app's own limit").isNull();
        assertThat(run.maxCost()).isEqualByComparingTo("5.00");
        assertThat(run.subset()).isEmpty();
        assertThat(ChatEvalEdition.select(ChatEvalSet.load(ChatLiveEvalIT.REPOSITORY.resolve(
                "sample-data/chat/dev.yml")), run.edition()).questions()).hasSize(60);
    }

    @Test
    void ministralIsSizedFromItsPrice() {
        Guarded run = guarded(MavenCommand.RUN_2);

        assertThat(run.edition()).isEqualTo(1);
        assertThat(run.model()).isEqualTo(MavenCommand.MINISTRAL);
        assertThat(run.maxTurnCost()).isEqualByComparingTo(ChatEvalTurnCost.sized(run.prices(), run.model()))
                .isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    void edition2IsTheSeventyFiveQuestionsOnEitherModel() {
        for (String line : new String[] {MavenCommand.RUN_3, MavenCommand.RUN_4}) {
            Guarded run = guarded(line);

            assertThat(run.edition()).as(line).isEqualTo(2);
            assertThat(run.target().ollama()).isFalse();
            ChatEvalSet set = ChatEvalEdition.select(ChatEvalSet.load(ChatLiveEvalIT.REPOSITORY.resolve(
                    "sample-data/chat/dev.yml")), run.edition());
            assertThat(set.questions()).hasSize(75);
            assertThat(set.questions()).noneMatch(q -> q.dataset().equals("SAMPLE"));
            assertThat(set.questions()).filteredOn(q -> q.dataset().equals(ChatEvalEdition.EDITION_2)).hasSize(65);
        }
        assertThat(guarded(MavenCommand.RUN_3).model()).isEqualTo(MavenCommand.SONNET);
        assertThat(guarded(MavenCommand.RUN_3).maxTurnCost()).isNull();
        assertThat(guarded(MavenCommand.RUN_4).model()).isEqualTo(MavenCommand.MINISTRAL);
        assertThat(guarded(MavenCommand.RUN_4).maxTurnCost()).isPositive();
    }

    @Test
    void theSelfHostedCommandIsEdition2OnTheServersOllamaWithItsModelTag() {
        Guarded run = guarded(MavenCommand.RUN_SELF_HOSTED);

        assertThat(run.edition()).isEqualTo(2);
        assertThat(run.target().ollama()).isTrue();
        assertThat(run.target().path()).isEqualTo(AiPath.SELF_HOSTED);
        assertThat(run.target().host()).isEqualTo("finalysis-selfhost");
        assertThat(run.model()).as("a tag, not a Bedrock id: no price is asked for").isEqualTo("ministral-3:14b");
        assertThat(run.maxTurnCost()).isNull();
    }

    /** The pom hands every test JVM an empty {@code eval.model}; a chat run reads that as no model, on either path. */
    @Test
    void aCommandThatNamesNoModelIsRefusedBeforeAnythingIsTouched() {
        String cloud = MavenCommand.RUN_3.replace(" -Deval.model=" + MavenCommand.SONNET, "");
        assertThat(MavenCommand.parse(cloud).property("eval.model")).isEmpty();
        assertThatThrownBy(() -> guarded(cloud)).isInstanceOf(EvalRefusedException.class)
                .hasMessageContaining("Choose the chat model");
        assertThatThrownBy(() -> guarded(MavenCommand.RUN_SELF_HOSTED.replace(" -Deval.model=ministral-3:14b", "")))
                .isInstanceOf(EvalRefusedException.class).hasMessage("Choose the Ollama model: -Deval.model=<tag>");
        assertThatThrownBy(() -> guarded(MavenCommand.RUN_SELF_HOSTED + " -Deval.maxTurnCost=sized"))
                .isInstanceOf(EvalRefusedException.class).hasMessageContaining("has no effect on Ollama");
    }
}
