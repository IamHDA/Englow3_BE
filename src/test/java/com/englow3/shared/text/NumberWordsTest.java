package com.englow3.shared.text;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The dictation tokenizer's tests cover these rules in sentences; these pin the reader on its own. */
class NumberWordsTest {

    private static List<String> words(String text) {
        return Arrays.asList(text.split(" "));
    }

    @ParameterizedTest(name = "\"{0}\" reads {1}, ordinal {2}, ending at {3}")
    @CsvSource(delimiter = '|', value = { //
            "thirteen                  | 13      | false | 1", //
            "two hundred and fifty     | 250     | false | 4", //
            "a hundred people          | 100     | false | 2", //
            "seventy two               | 72      | false | 2", //
            "one thousand two hundred  | 1200    | false | 4", //
            "twenty first              | 21      | true  | 2", //
            "eighteenth                | 18      | true  | 1", //
            "first second              | 1       | true  | 1", //
            "five thirty               | 5       | false | 1", //
            "zero                      | 0       | false | 1", //
            "two million               | 2000000 | false | 2", //
    })
    void readsANumberRun(String text, long value, boolean ordinal, int end) {
        assertThat(NumberWords.read(words(text), 0)).contains(new NumberWords.Run(value, ordinal, end));
    }

    @Test
    void readsNothingWhereNoNumberStarts() {
        assertThat(NumberWords.read(words("a cat"), 0)).isEmpty();
        assertThat(NumberWords.read(words("hundred"), 0)).isEmpty();
        assertThat(NumberWords.read(words("and one"), 0)).isEmpty();
        assertThat(NumberWords.read(words("13"), 0)).isEmpty();
    }
}
