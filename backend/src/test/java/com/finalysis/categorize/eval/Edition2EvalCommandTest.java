package com.finalysis.categorize.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finalysis.ai.AiPath;
import com.finalysis.categorize.eval.Edition2CategorizationEvalIT.Guarded;
import com.finalysis.categorize.eval.EvalGuards.EvalRefusedException;
import com.finalysis.support.MavenCommand;
import org.junit.jupiter.api.Test;

/**
 * Run 5 of step 10-8 (docs/plans/phase-10.md §14, the harness defect): the edition 2 categorization command, with
 * exactly the system properties Maven gives the test JVM for it ({@link MavenCommand}), through the evaluation's own
 * guards. The command names no model, yet {@code eval.model} is set: the pom declares it empty and surefire passes
 * that on. The guard read "set" as "chosen" and refused the run before any model call. No model here either.
 */
class Edition2EvalCommandTest {

    private static final String OLLAMA = " -Deval.provider=ollama -Deval.baseUrl=http://finalysis-selfhost:11434";

    private static Guarded guarded(String command) {
        return Edition2CategorizationEvalIT.guards(MavenCommand.parse(command)::property);
    }

    @Test
    void theOwnersCommandRunsEdition2OnCloudWithTheConfiguredModel() throws Exception {
        MavenCommand command = MavenCommand.parse(MavenCommand.RUN_5);

        assertThat(command.systemProperties()).as("what the test JVM is given")
                .containsEntry("eval.set", "edition2")
                .containsEntry("eval.model", "")
                .containsEntry("finalysis.ai-eval", "true")
                .containsEntry("finalysis.chat-eval", "false")
                .doesNotContainKeys("eval.provider", "eval.baseUrl");
        assertThat(command.runs(Edition2CategorizationEvalIT.class)).isTrue();
        assertThat(command.runs(CategorizationLiveEvalIT.class)).as("steps aside for this set").isFalse();
        assertThat(command.runs(Class.forName("com.finalysis.chat.eval.ChatLiveEvalIT"))).isFalse();

        Guarded run = guarded(MavenCommand.RUN_5);

        assertThat(run.target().ollama()).isFalse();
        assertThat(run.target().path()).isEqualTo(AiPath.CLOUD);
        assertThat(run.model()).as("none chosen: finalysis.ai.roles.categorization runs").isNull();
    }

    @Test
    void onOllamaTheModelTagIsTheCommands() {
        Guarded run = guarded(MavenCommand.RUN_5 + OLLAMA + " -Deval.model=ministral-3:14b");

        assertThat(run.target().ollama()).isTrue();
        assertThat(run.target().path()).isEqualTo(AiPath.SELF_HOSTED);
        assertThat(run.target().host()).isEqualTo("finalysis-selfhost");
        assertThat(run.model()).isEqualTo("ministral-3:14b");
    }

    @Test
    void onlyAModelTheCommandGaveIsRefusedOnCloudAndOllamaStillNeedsOne() {
        assertThatThrownBy(() -> guarded(MavenCommand.RUN_5 + " -Deval.model=ministral-3:14b"))
                .isInstanceOf(EvalRefusedException.class)
                .hasMessage("-Deval.model chooses an Ollama model; on Cloud the categorization model is the "
                        + "configured one (finalysis.ai.roles.categorization)");
        assertThat(MavenCommand.parse(MavenCommand.RUN_5 + OLLAMA).property("eval.model")).isEmpty();
        assertThatThrownBy(() -> guarded(MavenCommand.RUN_5 + OLLAMA))
                .isInstanceOf(EvalRefusedException.class).hasMessage("Choose the Ollama model: -Deval.model=<tag>");
    }

    /** The properties as a JVM without Maven has them: nothing set at all. */
    @Test
    void noPropertyAtAllIsCloudWithTheConfiguredModel() {
        Guarded run = Edition2CategorizationEvalIT.guards(name -> null);

        assertThat(run.target().ollama()).isFalse();
        assertThat(run.model()).isNull();
    }
}
