package com.finalysis.ingestion;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Suggests the account a statement file belongs to, for the batch import's list (docs/plans/phase-10.md §22.2). A
 * suggestion only: the user sees it with its reason and can change it, and the import still checks the file against
 * the account. Pure and bank-agnostic: it reads what the import's own checks found and the names the user gave,
 * never a bank's name or layout.
 *
 * <p>In order, the first rule that names exactly one account wins:
 * <ol>
 *   <li>accounts the import would refuse for this file are out;</li>
 *   <li>the one account the file's contents point to; when several, only they stay in the running;</li>
 *   <li>the one account left in the running;</li>
 *   <li>the one whose last four digits are in the file name, as a whole run of digits;</li>
 *   <li>the one with an earlier statement named like this file, every run of digits aside;</li>
 *   <li>the one with strictly the most of its name's words in the file name.</li>
 * </ol>
 */
final class AccountSuggester {

    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern NOT_A_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    /** Shorter words ("of", "my") say nothing about which account a file is for. */
    private static final int MIN_WORD = 3;

    private AccountSuggester() {
    }

    /**
     * One account as the suggestion sees it.
     *
     * @param compatible       the import would not refuse the file for this account's type or last four
     * @param contentMatch     the file's contents point to this account: it states the account's last four, or it is
     *                         a CSV file the account's saved mapping reads
     * @param earlierFileNames the names of the account's statements' files
     */
    record Candidate(long accountId, String name, String lastFour, boolean compatible, boolean contentMatch,
                     Collection<String> earlierFileNames) {
    }

    record Suggestion(long accountId, AccountMatch matchedBy) {
    }

    static Optional<Suggestion> suggest(String fileName, List<Candidate> accounts) {
        List<Candidate> compatible = accounts.stream().filter(Candidate::compatible).toList();
        List<Candidate> byContent = compatible.stream().filter(Candidate::contentMatch).toList();
        if (byContent.size() == 1) {
            return suggestion(byContent.getFirst(), AccountMatch.CONTENT);
        }
        List<Candidate> running = byContent.isEmpty() ? compatible : byContent;
        if (running.size() == 1) {
            return suggestion(running.getFirst(), accounts.size() == 1 ? AccountMatch.ONLY_ACCOUNT : AccountMatch.CONTENT);
        }

        Set<String> digitRuns = new HashSet<>();
        Matcher digits = DIGITS.matcher(fileName);
        while (digits.find()) {
            digitRuns.add(digits.group());
        }
        Optional<Candidate> found = only(running, a -> a.lastFour() != null && digitRuns.contains(a.lastFour()));
        if (found.isPresent()) {
            return suggestion(found.get(), AccountMatch.LAST_FOUR_IN_NAME);
        }

        String shape = shape(fileName);
        found = only(running, a -> a.earlierFileNames().stream().anyMatch(earlier -> shape(earlier).equals(shape)));
        if (found.isPresent()) {
            return suggestion(found.get(), AccountMatch.EARLIER_FILE_NAME);
        }

        Set<String> fileWords = words(fileName);
        ToIntFunction<Candidate> shared = a -> (int) words(a.name()).stream().filter(fileWords::contains).count();
        int most = running.stream().mapToInt(shared).max().orElse(0);
        if (most > 0) {
            found = only(running, a -> shared.applyAsInt(a) == most);
            if (found.isPresent()) {
                return suggestion(found.get(), AccountMatch.ACCOUNT_NAME);
            }
        }
        return Optional.empty();
    }

    private static Optional<Suggestion> suggestion(Candidate account, AccountMatch matchedBy) {
        return Optional.of(new Suggestion(account.accountId(), matchedBy));
    }

    /** The one account the test holds for, or empty when it holds for none or for several. */
    private static Optional<Candidate> only(List<Candidate> accounts, java.util.function.Predicate<Candidate> test) {
        List<Candidate> matching = accounts.stream().filter(test).toList();
        return matching.size() == 1 ? Optional.of(matching.getFirst()) : Optional.empty();
    }

    /** The name in lower case with every run of digits as one placeholder: two months' exports have one shape. */
    static String shape(String fileName) {
        return DIGITS.matcher(fileName.toLowerCase(Locale.ROOT)).replaceAll("#");
    }

    /** The words of at least {@value #MIN_WORD} characters that are not numbers, in lower case. */
    static Set<String> words(String text) {
        Set<String> words = new HashSet<>();
        for (String word : NOT_A_WORD.split(text.toLowerCase(Locale.ROOT))) {
            if (word.length() >= MIN_WORD && !DIGITS.matcher(word).matches()) {
                words.add(word);
            }
        }
        return words;
    }
}
