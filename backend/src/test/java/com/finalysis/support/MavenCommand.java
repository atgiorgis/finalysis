package com.finalysis.support;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * What a {@code ./mvnw test -P… -D…} command line gives the test JVM, worked out from {@code pom.xml} without running
 * Maven (docs/plans/phase-10.md §14): the system properties, and through them which tagged test classes run. Two
 * sources reach a test as system properties, and they differ in what "not given" looks like:
 * <ul>
 *   <li>surefire's {@code systemPropertyVariables}: always set, to the command's {@code -D} value, else the active
 *       profile's, else the pom's default, which for {@code eval.set} and {@code eval.model} is an empty text;</li>
 *   <li>every other {@code -D} of the command (surefire passes the user properties on): absent unless given.</li>
 * </ul>
 * A guard that asks "is it set?" of the first kind is always told yes. Only what the evaluations use is modelled: one
 * pom, {@code -P} and {@code -D}; words before {@code ./mvnw} (an environment variable, {@code caffeinate -i}) are
 * skipped.
 */
public final class MavenCommand {

    /** The owner's runs of step 10-8 (§14), from {@code backend/}, as handed over; 1 and 2 are done. */
    public static final String SONNET = "us.anthropic.claude-sonnet-4-6";
    public static final String MINISTRAL = "mistral.ministral-3-14b-instruct";
    private static final String PREFIX = "AWS_PROFILE=finalysis caffeinate -i ./mvnw test ";
    public static final String RUN_1 = PREFIX + "-Pchat-eval -Deval.set=dev -Deval.model=" + SONNET;
    public static final String RUN_2 = PREFIX + "-Pchat-eval -Deval.set=dev -Deval.model=" + MINISTRAL
            + " -Deval.maxTurnCost=sized";
    public static final String RUN_3 = RUN_1 + " -Deval.edition=2";
    public static final String RUN_4 = RUN_2 + " -Deval.edition=2";
    public static final String RUN_5 = PREFIX + "-Pai-eval -Deval.set=edition2";
    public static final String RUN_SELF_HOSTED = "caffeinate -i ./mvnw test -Pchat-eval -Deval.set=dev "
            + "-Deval.edition=2 -Deval.provider=ollama -Deval.baseUrl=http://finalysis-selfhost:11434 "
            + "-Deval.model=ministral-3:14b";

    private static final Path POM = Path.of("pom.xml");
    private static final Pattern REFERENCE = Pattern.compile("\\$\\{([^}]+)}");

    private final List<String> profiles = new ArrayList<>();
    private final Map<String, String> user = new LinkedHashMap<>();
    private final Map<String, String> pom = new LinkedHashMap<>();
    private final Map<String, String> system = new LinkedHashMap<>();

    private MavenCommand(String command) {
        List<String> words = Arrays.asList(command.strip().split("\\s+"));
        int mvnw = words.indexOf("./mvnw");
        if (mvnw < 0) {
            throw new IllegalArgumentException("Not a ./mvnw command: " + command);
        }
        for (String word : words.subList(mvnw + 1, words.size())) {
            if (word.startsWith("-P")) {
                profiles.addAll(List.of(word.substring(2).split(",")));
            } else if (word.startsWith("-D")) {
                int equals = word.indexOf('=');
                user.put(equals < 0 ? word.substring(2) : word.substring(2, equals),
                        equals < 0 ? "true" : word.substring(equals + 1));
            }
        }
        Element project = read().getDocumentElement();
        properties(child(project, "properties"), pom);
        Element declared = child(project, "profiles");
        List<String> known = new ArrayList<>();
        for (Element profile : children(declared, "profile")) {
            String id = child(profile, "id").getTextContent().strip();
            known.add(id);
            if (profiles.contains(id)) {
                properties(child(profile, "properties"), pom);
            }
        }
        if (!known.containsAll(profiles)) {
            throw new IllegalArgumentException("The pom has no profile " + profiles + "; it has " + known);
        }
        pom.putAll(user);
        Element variables = surefireVariables(project);
        NodeList entries = variables.getChildNodes();
        for (int i = 0; i < entries.getLength(); i++) {
            if (entries.item(i) instanceof Element variable) {
                system.put(variable.getTagName(), resolve(variable.getTextContent().strip()));
            }
        }
        system.putAll(user);
    }

    public static MavenCommand parse(String command) {
        return new MavenCommand(command);
    }

    /** Every system property the test JVM gets from the command and the pom, by name. */
    public Map<String, String> systemProperties() {
        return Map.copyOf(system);
    }

    /** One system property as {@code System.getProperty} would answer it: null when not set. */
    public String property(String name) {
        return system.get(name);
    }

    /**
     * Whether surefire and JUnit run this class under the command: its {@link Tag} is in the profile's groups and not
     * excluded, and its {@link EnabledIfSystemProperty} and {@link DisabledIfSystemProperty} conditions hold.
     */
    public boolean runs(Class<?> test) {
        Set<String> groups = words(pom.get("surefire.groups"));
        Set<String> excluded = words(pom.get("surefire.excludedGroups"));
        List<String> tags = Arrays.stream(test.getAnnotationsByType(Tag.class)).map(Tag::value).toList();
        if (tags.stream().anyMatch(excluded::contains) || (!groups.isEmpty() && tags.stream().noneMatch(groups::contains))) {
            return false;
        }
        for (EnabledIfSystemProperty enabled : test.getAnnotationsByType(EnabledIfSystemProperty.class)) {
            String value = system.get(enabled.named());
            if (value == null || !value.matches(enabled.matches())) {
                return false;
            }
        }
        for (DisabledIfSystemProperty disabled : test.getAnnotationsByType(DisabledIfSystemProperty.class)) {
            String value = system.get(disabled.named());
            if (value != null && value.matches(disabled.matches())) {
                return false;
            }
        }
        return true;
    }

    private String resolve(String text) {
        Matcher reference = REFERENCE.matcher(text);
        StringBuilder resolved = new StringBuilder();
        while (reference.find()) {
            String value = pom.get(reference.group(1));
            if (value == null) {
                throw new IllegalStateException("The pom gives ${" + reference.group(1) + "} no value");
            }
            reference.appendReplacement(resolved, Matcher.quoteReplacement(value));
        }
        return reference.appendTail(resolved).toString();
    }

    private static Set<String> words(String list) {
        return list == null || list.isBlank() ? Set.of() : Set.of(list.strip().split("\\s*,\\s*"));
    }

    private static void properties(Element properties, Map<String, String> into) {
        NodeList entries = properties.getChildNodes();
        for (int i = 0; i < entries.getLength(); i++) {
            if (entries.item(i) instanceof Element property) {
                into.put(property.getTagName(), property.getTextContent().strip());
            }
        }
    }

    /** The main build's surefire configuration (not a profile's). */
    private static Element surefireVariables(Element project) {
        for (Element plugin : children(child(child(project, "build"), "plugins"), "plugin")) {
            if (child(plugin, "artifactId").getTextContent().strip().equals("maven-surefire-plugin")) {
                return child(child(plugin, "configuration"), "systemPropertyVariables");
            }
        }
        throw new IllegalStateException("The pom configures no maven-surefire-plugin");
    }

    private static Element child(Element parent, String name) {
        List<Element> found = children(parent, name);
        if (found.size() != 1) {
            throw new IllegalStateException("Expected one <" + name + "> in <" + parent.getTagName() + ">, found "
                    + found.size());
        }
        return found.getFirst();
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> found = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && element.getTagName().equals(name)) {
                found.add(element);
            }
        }
        return found;
    }

    private static Document read() {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            return factory.newDocumentBuilder().parse(POM.toFile());
        } catch (Exception e) {
            throw new IllegalStateException("backend/pom.xml could not be read", e);
        }
    }
}
