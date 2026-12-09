package com.englow3.dictation.helper;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.englow3.dictation.helper.DictationTokenizer.Token;

/**
 * The same table of cases is in the web client's {@code features/dictation/utils/diff.test.ts}. A row added here and
 * not there is the start of the screen and the server disagreeing about a score.
 */
class DictationTokenizerTest {

    @Nested
    class SameSoundDifferentNotation {

        @ParameterizedTest(name = "\"{1}\" transcribes \"{0}\"")
        @CsvSource(delimiter = '|', quoteCharacter = '"', value = { //
                "Let's meet at nine o'clock.   | Let's meet at 9 o'clock.", //
                "Let's meet at nine o'clock.   | Let's meet at 9.", //
                "Let's meet at nine o'clock.   | Let's meet at 9 AM.", //
                "Let's meet at nine o'clock.   | Let's meet at 9 p.m.", //
                "Let's meet at nine o'clock.   | Let's meet at 9:00.", //
                "Let's meet at nine o'clock.   | Let's meet at 9am", //
                "Let's meet at nine.           | Let's meet at 9 PM", //
                "It is half past three.        | It is 3:30.", //
                "It is half past three.        | It is half past 3.", //
                "It starts at quarter past six. | It starts at 6:15", //
                "It starts at quarter to six.  | It starts at 5:45", //
                "It closes at five thirty.     | It closes at 5:30 pm", //
                "It's thirty dollars.          | It's $30.", //
                "It's thirty dollars.          | It's 30 dollars.", //
                "It's one dollar.              | It's $1.", //
                "That's twenty pounds.         | That's £20.", //
                "Less than one percent.        | Less than 1%.", //
                "Less than one per cent.       | Less than 1 percent.", //
                "They planted two hundred trees. | They planted 200 trees.", //
                "Two hundred and fifty people. | 250 people.", //
                "A hundred people came.        | 100 people came.", //
                "It has twenty-five rooms.     | It has 25 rooms.", //
                "It has twenty five rooms.     | It has 25 rooms.", //
                "Over two thousand years.      | Over 2,000 years.", //
                "Read the first paragraph.     | Read the 1st paragraph.", //
                "The twenty-first century.     | The 21st century.", //
                "On the third floor.           | On the 3rd floor.", //
                "First time buyers.            | First-time buyers.", //
                "Rows twenty through thirty.   | Rows 20 through 30.", //
        })
        void readsTheSame(String expected, String typed) {
            assertThat(DictationTokenizer.keys(typed)).isEqualTo(DictationTokenizer.keys(expected));
        }
    }

    @Nested
    class StillDifferent {

        @ParameterizedTest(name = "\"{1}\" does not transcribe \"{0}\"")
        @CsvSource(delimiter = '|', quoteCharacter = '"', value = { //
                "It is half past three. | It is 3:15.", //
                "Meet at nine.          | Meet at 10.", //
                "It's thirty dollars.   | It's $13.", //
                "Five thirty.           | 35", //
                "Rows twenty thirty.    | Rows 50", //
                "The first one.         | The 1 one.", //
        })
        void readsDifferently(String expected, String typed) {
            assertThat(DictationTokenizer.keys(typed)).isNotEqualTo(DictationTokenizer.keys(expected));
        }

        /** "am" is only a time marker after a number; "I am" keeps its verb. */
        @Test
        void keepsTheVerbAm() {
            assertThat(DictationTokenizer.keys("I am nine")).containsExactly("i", "am", "9");
        }

        /** "quarter" outside a time phrase is the word. */
        @Test
        void keepsAQuarterThatIsNotATime() {
            assertThat(DictationTokenizer.keys("around a quarter of all species")).containsExactly("around", "a",
                    "quarter", "of", "all", "species");
        }
    }

    @Nested
    class WhichWordsATokenStandsFor {

        @Test
        void aPhraseIsOneStretchOfTheSentence() {
            assertThat(DictationTokenizer.tokens("It is half past three.")).containsExactly(new Token("it", 0, 0),
                    new Token("is", 1, 1), new Token("3", 2, 4), new Token("30", 2, 4));
        }

        @Test
        void aNumeralCanBeSeveralTokensOfOneWord() {
            assertThat(DictationTokenizer.tokens("It's $30.")).containsExactly(new Token("its", 0, 0),
                    new Token("30", 1, 1), new Token("dollars", 1, 1));
        }

        @Test
        void oClockBelongsToItsNumber() {
            assertThat(DictationTokenizer.tokens("at ten o'clock")).containsExactly(new Token("at", 0, 0),
                    new Token("10", 1, 2));
        }

        /** Indexes are into {@link DictationScorer#words}, which skips a token that is only punctuation. */
        @Test
        void countsWordsTheWayTheScorerDoes() {
            List<Token> tokens = DictationTokenizer.tokens("Yes - two hundred.");

            assertThat(DictationScorer.words("Yes - two hundred.")).containsExactly("yes", "two", "hundred");
            assertThat(tokens).containsExactly(new Token("yes", 0, 0), new Token("200", 1, 2));
        }

        @Test
        void treatsNullAndBlankAsNoTokens() {
            assertThat(DictationTokenizer.tokens(null)).isEmpty();
            assertThat(DictationTokenizer.tokens("   ")).isEmpty();
        }
    }
}
