package com.finalysis.support;

/**
 * The build's two levels (docs/plans/phase-10.md §19, step 10-14). {@code ./mvnw verify -Pfast} leaves out the test
 * classes tagged {@value #SLOW}; {@code ./mvnw clean verify} runs everything. A class is tagged when it imports
 * edition 2 of the sample data (ten years) or takes more than about 20 seconds, so the fast build is what runs after
 * each step and the full build before an eval rerun or a merge. Tagging a class never removes it from the full build.
 */
public final class BuildLevels {

    /** The JUnit tag the {@code fast} Maven profile excludes ({@code backend/pom.xml}). */
    public static final String SLOW = "slow";

    private BuildLevels() {
    }
}
