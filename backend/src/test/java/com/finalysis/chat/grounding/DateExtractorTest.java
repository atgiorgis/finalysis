package com.finalysis.chat.grounding;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The full dates an answer states (docs/plans/phase-10.md §17.1, part A4). */
class DateExtractorTest {

    @ParameterizedTest
    @ValueSource(strings = {"on June 1, 2019.", "on June 1 2019", "on Jun 1st, 2019", "on Jun. 1, 2019",
            "on 1 June 2019", "on the 1st of June, 2019", "on 2019-06-01", "on 6/1/2019", "on 06/01/2019",
            "on June 1, 2019", "on 2019‑06‑01"})
    void aDateInTheFormsAnswersUse(String text) {
        assertThat(DateExtractor.dates(text)).singleElement()
                .satisfies(found -> assertThat(found.date()).isEqualTo(LocalDate.of(2019, 6, 1)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"in June 2019", "on June 1", "in 2019", "on February 30, 2019", "on 2019-13-01",
            "on 13/45/2019", "$2,019.06", "CARD-1 [c12]", "the 1st payment", "since 2019-06"})
    void whatIsNoFullDate(String text) {
        assertThat(DateExtractor.dates(text)).isEmpty();
    }

    @Test
    void everyDateInOrderWithWhereItIs() {
        String text = "It ran from March 8, 2017 to 2022-02-08, and May 5, 2020 was the largest.";

        assertThat(DateExtractor.dates(text)).extracting(DateExtractor.Found::date).containsExactly(
                LocalDate.of(2017, 3, 8), LocalDate.of(2022, 2, 8), LocalDate.of(2020, 5, 5));
        DateExtractor.Found first = DateExtractor.dates(text).getFirst();
        assertThat(text.substring(first.start(), first.end())).isEqualTo("March 8, 2017");
    }
}
