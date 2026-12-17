package com.finalysis.ingestion;

import static org.assertj.core.api.Assertions.assertThat;

import com.finalysis.ingestion.AccountSuggester.Candidate;
import com.finalysis.ingestion.AccountSuggester.Suggestion;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The batch import's account suggestion, rule by rule (docs/plans/phase-10.md §22.2). */
class AccountSuggesterTest {

    private static Candidate account(long id, String name, String lastFour) {
        return new Candidate(id, name, lastFour, true, false, List.of());
    }

    private static Candidate byContent(long id, String name, String lastFour) {
        return new Candidate(id, name, lastFour, true, true, List.of());
    }

    private static Candidate ruledOut(long id, String name, String lastFour) {
        return new Candidate(id, name, lastFour, false, false, List.of());
    }

    private static Candidate withEarlier(long id, String name, String lastFour, String... earlier) {
        return new Candidate(id, name, lastFour, true, false, List.of(earlier));
    }

    @Test
    void theOneAccountTheContentsPointToWinsOverEveryName() {
        assertThat(AccountSuggester.suggest("savings-1002.csv", List.of(
                byContent(1, "Checking", "1001"), account(2, "Savings", "1002"))))
                .contains(new Suggestion(1, AccountMatch.CONTENT));
    }

    @Test
    void anAccountTheImportWouldRefuseIsNeverSuggested() {
        assertThat(AccountSuggester.suggest("savings-1002.ofx", List.of(
                ruledOut(2, "Savings", "1002"), account(1, "Checking", "1001"), account(3, "Card", "2001"))))
                .isEmpty();
    }

    @Test
    void theOnlyAccountTheFileFitsIsSuggestedByContent() {
        assertThat(AccountSuggester.suggest("download.ofx", List.of(
                ruledOut(1, "Checking", "1001"), account(2, "Card", "2001"))))
                .contains(new Suggestion(2, AccountMatch.CONTENT));
    }

    @Test
    void aVaultWithOneAccountSuggestsItAndSaysWhy() {
        assertThat(AccountSuggester.suggest("download.csv", List.of(account(7, "Checking", "1001"))))
                .contains(new Suggestion(7, AccountMatch.ONLY_ACCOUNT));
        assertThat(AccountSuggester.suggest("download.ofx", List.of(ruledOut(7, "Checking", "1001")))).isEmpty();
    }

    @Test
    void severalAccountsByContentAreNarrowedByTheName() {
        // Two accounts of one bank share a CSV header, so both mappings read the file; a third account doesn't.
        List<Candidate> accounts = List.of(byContent(1, "Northfield Checking", "1001"),
                byContent(2, "Northfield Savings", "1002"), account(3, "Savings at Apex", "2001"));
        assertThat(AccountSuggester.suggest("northfield-savings_2026-05.csv", accounts))
                .contains(new Suggestion(2, AccountMatch.ACCOUNT_NAME));
        assertThat(AccountSuggester.suggest("export.csv", accounts)).isEmpty();
    }

    @Test
    void theLastFourInTheNameMustBeAWholeRunOfDigitsOfOneAccount() {
        List<Candidate> accounts = List.of(account(1, "A", "1001"), account(2, "B", "1002"));
        assertThat(AccountSuggester.suggest("stmt_1002_2026-05.csv", accounts))
                .contains(new Suggestion(2, AccountMatch.LAST_FOUR_IN_NAME));
        assertThat(AccountSuggester.suggest("stmt_210023.csv", accounts)).as("part of a longer number").isEmpty();
        assertThat(AccountSuggester.suggest("stmt_1001_1002.csv", accounts)).as("both accounts' digits").isEmpty();
    }

    @Test
    void aFileNamedLikeAnEarlierStatementOfOneAccountGoesThere() {
        List<Candidate> accounts = List.of(withEarlier(1, "A", "1001", "Activity_2026-04.CSV"),
                withEarlier(2, "B", "1002", "export (3).csv"));
        assertThat(AccountSuggester.suggest("activity_2026-05.csv", accounts))
                .contains(new Suggestion(1, AccountMatch.EARLIER_FILE_NAME));
        assertThat(AccountSuggester.suggest("export (12).csv", accounts))
                .contains(new Suggestion(2, AccountMatch.EARLIER_FILE_NAME));
        assertThat(AccountSuggester.suggest("other.csv", accounts)).isEmpty();
    }

    @Test
    void aNameShapeTwoAccountsShareFallsThroughToTheNextRule() {
        List<Candidate> accounts = List.of(withEarlier(1, "Checking", "1001", "stmt-1001-2026-04.csv"),
                withEarlier(2, "Savings", "1002", "stmt-1002-2026-04.csv"));
        // The last four decides before the shape is looked at.
        assertThat(AccountSuggester.suggest("stmt-1002-2026-05.csv", accounts))
                .contains(new Suggestion(2, AccountMatch.LAST_FOUR_IN_NAME));
        // Without it both accounts have the shape, and no word of a name is in the file name.
        assertThat(AccountSuggester.suggest("stmt-9999-2026-05.csv", accounts)).isEmpty();
    }

    @Test
    void theAccountWithStrictlyTheMostOfItsWordsInTheNameWins() {
        List<Candidate> accounts = List.of(account(1, "Northfield Checking", "1001"),
                account(2, "Northfield Savings", "1002"), account(3, "Apex Visa", "2001"));
        assertThat(AccountSuggester.suggest("Northfield_Checking_May.csv", accounts))
                .contains(new Suggestion(1, AccountMatch.ACCOUNT_NAME));
        assertThat(AccountSuggester.suggest("northfield_may.csv", accounts)).as("a tie").isEmpty();
        assertThat(AccountSuggester.suggest("may.csv", accounts)).isEmpty();
    }

    @Test
    void shortWordsAndNumbersInAnAccountNameAreNotWords() {
        assertThat(AccountSuggester.words("My 2nd card of 2026 (Apex)")).containsExactlyInAnyOrder("2nd", "card", "apex");
        assertThat(AccountSuggester.shape("Activity_2026-05 (2).CSV")).isEqualTo("activity_#-# (#).csv");
    }

    @Test
    void theSuggestionDoesNotDependOnTheOrderOfTheAccounts() {
        List<Candidate> accounts = List.of(account(1, "Northfield Checking", "1001"),
                account(2, "Northfield Savings", "1002"));
        assertThat(AccountSuggester.suggest("northfield-savings.csv", accounts))
                .isEqualTo(AccountSuggester.suggest("northfield-savings.csv", accounts.reversed()));
    }
}
