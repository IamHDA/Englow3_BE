package com.englow3.shared.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Each row is an accepted answer and a typed one. The accepted answers are the shapes the question bank holds ("15th
 * May", "6.30 pm", "£150", "30-40 minutes", "LP4872"); the typed ones are what a learner writes instead.
 */
class AnswerMatcherTest {

    @Nested
    class SameAnswerAnotherNotation {

        @ParameterizedTest(name = "\"{0}\" accepts \"{1}\"")
        @CsvSource(delimiter = '|', quoteCharacter = '"', value = { //
                // case, whitespace, punctuation, quotes
                "library          | Library", //
                "library          | '  LIBRARY  '", //
                "the museum       | the   museum", //
                "10               | 10.", //
                "ten              | 'ten'", //
                "don't            | don’t", //
                "'s been          | ’s been", //
                "Smith's Farm     | smith’s farm", //
                "seventy-two      | seventy two", //
                "well-known       | well known", //
                "1,000            | 1000", //
                // number words and ordinals
                "13               | thirteen", //
                "thirteen         | 13", //
                "72               | seventy-two", //
                "seventy-two      | 72", //
                "250              | two hundred and fifty", //
                "100              | a hundred", //
                "10               | ten", //
                "1000             | one thousand", //
                "eighteenth       | 18th", //
                "18th             | eighteenth", //
                "21st             | twenty-first", //
                "first            | 1st", //
                // dates
                "15th May         | 15 May", //
                "15th May         | May 15", //
                "15th May         | May 15th", //
                "15th May         | the 15th of May", //
                "15th May         | fifteenth of May", //
                "15th May         | the fifteenth of may", //
                "15th May         | 15th May.", //
                "15 May           | 15th May", //
                "14 April         | April the 14th", //
                "29th May         | 29 may", //
                "15th February    | 15 Feb", //
                "3 September      | Sept 3rd", //
                "3 September      | 3 Sep", //
                "September        | Sept", //
                "15 May 2024      | May 15th, 2024", //
                // times
                "6.30             | 6:30", //
                "6:30             | 6.30", //
                "6.30             | six thirty", //
                "six thirty       | 6:30", //
                "6.30             | half past six", //
                "6.30 pm          | 6.30pm", //
                "6.30 pm          | 6:30 p.m.", //
                "6.30 pm          | 6:30 PM", //
                "6.30 pm          | 6:30p.m", //
                "6:30 pm          | 18:30", //
                "18:30            | 6:30 pm", //
                "18:30            | 18.30", //
                "6:30             | 6:30 pm", //
                "6:30             | 6.30 am", //
                "6.30             | 18:30", //
                "six thirty       | 6:30 pm", //
                "6:45             | quarter to seven", //
                "6:15             | a quarter past six", //
                "9 o'clock        | 9:00", //
                "9:00             | nine o'clock", //
                "9 o'clock        | nine o’clock", //
                "9 am             | 9am", //
                "9 am             | 9:00 a.m.", //
                "9 am             | 09:00", //
                "12:30 am         | 00:30", //
                // money
                "£150             | 150 pounds", //
                "£150             | £150.00", //
                "£150             | 150 pound", //
                "£150             | £ 150", //
                "150 pounds       | £150", //
                "£1,000           | 1000 pounds", //
                "£2.50            | 2.50 pounds", //
                "$30              | 30 dollars", //
                "30 dollars       | $30", //
                "$1               | one dollar", //
                "€20              | 20 euros", //
                "€20              | twenty euros", //
                // percent
                "5%               | 5 percent", //
                "5%               | 5 per cent", //
                "5 percent        | five per cent", //
                "50%              | 50 %", //
                // fractions
                "one third        | 1/3", //
                "1/3              | one third", //
                "1/3              | a third", //
                "1/2              | a half", //
                "3/4              | three quarters", //
                "two thirds       | 2/3", //
                // ranges
                "30-40 minutes    | 30 - 40 minutes", //
                "30-40 minutes    | 30 to 40 minutes", //
                "30-40 minutes    | thirty to forty minutes", //
                "30-40 minutes    | 30–40 minutes", //
                "30 to 40 minutes | 30-40 minutes", //
                "9am-5pm          | 9 am to 5 pm", //
                // codes stay codes
                "LP4872           | lp4872", //
        })
        void accepts(String accepted, String given) {
            assertThat(AnswerMatcher.matches(accepted, given)).isTrue();
        }
    }

    @Nested
    class DoubleQuotes {

        /** A CSV row cannot carry a double quote as plainly as a string can. */
        @Test
        void quotesAroundTheAnswerAreIgnored() {
            assertThat(AnswerMatcher.matches("ten", "\"ten\"")).isTrue();
            assertThat(AnswerMatcher.matches("10", "“10”")).isTrue();
        }
    }

    @Nested
    class DifferentAnswer {

        @ParameterizedTest(name = "\"{0}\" rejects \"{1}\"")
        @CsvSource(delimiter = '|', quoteCharacter = '"', value = { //
                "13               | 30", //
                "thirteen         | thirty", //
                "fifteen          | fifty", //
                "15               | fifty", //
                "15 May           | 15 March", //
                "15th May         | 16th May", //
                "May 15           | June 15", //
                "6:30 pm          | 6:30 am", //
                "6:30 am          | 6:30 pm", //
                "18:30            | 6:30 am", //
                "6:30 pm          | 6:30", //
                "18:30            | 6:30", //
                "6:30             | 6:15", //
                "6.30             | 6.03", //
                "half past six    | 6:15", //
                "9 o'clock        | 9", //
                "9:00             | 9", //
                "£150             | £15", //
                "£150             | 150", //
                "150              | £150", //
                "£150             | $150", //
                "$30              | 30", //
                "5%               | 5", //
                "1/3              | 3", //
                "1/3              | one", //
                "one third        | third", //
                "1/3              | 1/4", //
                "first            | 1", //
                "1                | first", //
                "second           | 2", //
                "LP4872           | LP4827", //
                "LP4872           | LP 4872", //
                "the library      | library", //
                "library          | the library", //
                "library          | a library", //
                "the museum       | museum", //
                "museum           | the museum", //
                "red bus          | bus", //
                "bus              | red bus", //
                "30-40 minutes    | 30 minutes", //
                "30-40 minutes    | 30 40 minutes", //
                "30-40 minutes    | 40-30 minutes", //
                "0161             | 161", //
                "-5               | 5", //
                "colour           | color", //
                "book             | books", //
                "salt & pepper    | salt pepper", //
                "musuem           | museum", //
                "I am             | I", //
        })
        void rejects(String accepted, String given) {
            assertThat(AnswerMatcher.matches(accepted, given)).isFalse();
        }

        @Test
        void aBlankAnswerNeverMatches() {
            assertThat(AnswerMatcher.matches("library", "")).isFalse();
            assertThat(AnswerMatcher.matches("library", "   ")).isFalse();
            assertThat(AnswerMatcher.matches("library", null)).isFalse();
            assertThat(AnswerMatcher.matches("library", ".")).isFalse();
            assertThat(AnswerMatcher.matches("", "")).isFalse();
            assertThat(AnswerMatcher.matches(null, null)).isFalse();
        }
    }

    @Nested
    class CanonicalForm {

        /** "am" is only a time marker after a number or a time; "I am" keeps its verb. */
        @Test
        void keepsTheVerbAm() {
            assertThat(AnswerMatcher.canonical("I am")).isEqualTo("i am");
            assertThat(AnswerMatcher.canonical("I am 6")).isEqualTo("i am 6");
        }

        @Test
        void readsEachNotationIntoOneForm() {
            assertThat(AnswerMatcher.canonical("the fifteenth of May")).isEqualTo("date:may-15");
            assertThat(AnswerMatcher.canonical("6:30 p.m.")).isEqualTo("6:30pm");
            assertThat(AnswerMatcher.canonical("18:30")).isEqualTo("6:30pm");
            assertThat(AnswerMatcher.canonical("six thirty")).isEqualTo("6:30");
            assertThat(AnswerMatcher.canonical("150 pounds")).isEqualTo("£150");
            assertThat(AnswerMatcher.canonical("thirty to forty minutes")).isEqualTo("30 - 40 minutes");
            assertThat(AnswerMatcher.canonical("a third")).isEqualTo("1/3");
        }

        /** "the" and "of" are dropped only around a date, never elsewhere. */
        @Test
        void keepsArticlesOutsideADate() {
            assertThat(AnswerMatcher.canonical("the 15th")).isEqualTo("the #15");
            assertThat(AnswerMatcher.canonical("the end of the day")).isEqualTo("the end of the day");
        }

        /** A time a marker contradicts is nonsense, and matches nothing but the same nonsense. */
        @Test
        void aContradictedTwentyFourHourTimeMatchesNoTime() {
            assertThat(AnswerMatcher.matches("18:30", "18:30 am")).isFalse();
            assertThat(AnswerMatcher.matches("6:30 am", "18:30 am")).isFalse();
        }
    }
}
