package com.finalysis.ingestion;

/** Why {@link AccountSuggester} suggested an account for a file (docs/plans/phase-10.md §22.2). */
public enum AccountMatch {
    /** The file's contents: its account number's last four, the only account of its type, or the CSV mapping that reads it. */
    CONTENT,
    /** The vault has one account. */
    ONLY_ACCOUNT,
    /** The file name holds the account's last four digits. */
    LAST_FOUR_IN_NAME,
    /** The file is named like an earlier statement of the account, digits aside. */
    EARLIER_FILE_NAME,
    /** The file name holds words of the account's name. */
    ACCOUNT_NAME
}
