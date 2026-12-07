package com.finalysis.chat.tool;

import java.util.List;

/**
 * One invalid argument: the parameter's name as the schema has it (never a name the model invented: those are
 * {@link #UNKNOWN}), the problem, the other parameter a conflict is with, and for a merchant name that is none of the
 * data's the closest names it could be (step 10-12a), as outbound texts.
 */
public record FieldProblem(String name, ToolProblem problem, String conflictsWith, List<String> closestMerchants) {

    public FieldProblem {
        closestMerchants = closestMerchants == null ? List.of() : List.copyOf(closestMerchants);
    }

    public FieldProblem(String name, ToolProblem problem, String conflictsWith) {
        this(name, problem, conflictsWith, List.of());
    }

    /** The name an unknown parameter is reported under, so the model's own key is never echoed. */
    public static final String UNKNOWN = "(unknown)";

    public FieldProblem(String name, ToolProblem problem) {
        this(name, problem, null);
    }
}
