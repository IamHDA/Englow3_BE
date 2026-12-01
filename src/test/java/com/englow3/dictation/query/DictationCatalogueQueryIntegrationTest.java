package com.englow3.dictation.query;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.simple.JdbcClient;
import com.englow3.support.*;

class DictationCatalogueQueryIntegrationTest extends PostgresIntegrationTest {
    @Autowired
    JdbcClient jdbc;
    @Autowired
    DictationCatalogueQuery query;
    LearnerFixture fixture;
    UUID learner;
    String topic;

    @BeforeEach
    void setup() {
        fixture = new LearnerFixture(jdbc);
        learner = fixture.learner();
        topic = "Catalogue-" + UUID.randomUUID();
    }

    UUID lesson(String title) {
        var id = fixture.publishedDictationLesson(title, learner);
        jdbc.sql("update dictation_lessons set topic=:topic,target_level='B1' where id=:id").param("topic", topic)
                .param("id", id).update();
        return id;
    }

    @Test
    void filtersBeforePaginationAndReturnsTheLastLessonWithoutLoadingTranscripts() {
        for (int i = 1; i <= 109; i++) {
            var l = lesson("Lesson " + i);
            fixture.dictationSentence(l, 1, "A private transcript.");
        }
        var first = query.read(learner, topic, null, null, null, "recent", PageRequest.of(0, 12));
        assertThat(first.page().getTotalElements()).isEqualTo(109);
        assertThat(first.page().getContent()).hasSize(12);
        assertThat(first.page().getContent().get(1).title()).isEqualTo("Lesson 2");
        var last = query.read(learner, topic, null, null, null, "recent", PageRequest.of(9, 12));
        assertThat(last.page().getContent()).extracting(x -> x.title()).containsExactly("Lesson 109");
        assertThat(query.read(learner, topic, "109", "B1", null, "recent", PageRequest.of(0, 12)).page()
                .getTotalElements()).isEqualTo(1);
        assertThat(
                query.read(learner, topic, null, "C2", null, "recent", PageRequest.of(0, 12)).page().getTotalElements())
                        .isZero();
    }

    @Test
    void progressAndContinueLessonBelongOnlyToTheCallerAndUseBestAttempts() {
        var done = lesson("Done");
        var sentence = fixture.dictationSentence(done, 1, "The cat sat.");
        fixture.dictationAttempt(learner, done, sentence, "x", new BigDecimal("100"), Instant.now());
        fixture.dictationAttempt(learner, done, sentence, "x", new BigDecimal("0"), Instant.now());
        var untouched = lesson("Untouched");
        fixture.dictationSentence(untouched, 1, "The dog ran.");
        var other = fixture.learner();
        fixture.dictationAttempt(other, untouched,
                jdbc.sql("select id from dictation_sentences where dictation_lesson_id=:id").param("id", untouched)
                        .query(UUID.class).single(),
                "x", new BigDecimal("100"), Instant.now());
        var result = query.read(learner, topic, null, null, "COMPLETED", "progress", PageRequest.of(0, 12));
        assertThat(result.page().getContent()).extracting(x -> x.id()).containsExactly(done);
        assertThat(result.continueLesson().id()).isEqualTo(done);
        assertThat(query.read(other, topic, null, null, "COMPLETED", "progress", PageRequest.of(0, 12)).page()
                .getContent()).extracting(x -> x.id()).containsExactly(untouched);
        assertThat(query.read(learner, topic, null, null, "NOT_STARTED", "recent", PageRequest.of(0, 12)).page()
                .getContent()).extracting(x -> x.id()).containsExactly(untouched);
    }

    @Test
    void emptyAndOutOfRangePagesKeepTheCorrectTotal() {
        lesson("Only");
        var result = query.read(learner, topic, null, null, null, "recent", PageRequest.of(10, 12));
        assertThat(result.page().getContent()).isEmpty();
        assertThat(result.page().getTotalElements()).isEqualTo(1);
        assertThat(query.read(learner, "Missing-" + topic, null, null, null, "recent", PageRequest.of(0, 12)).page()
                .getTotalElements()).isZero();
    }

    @Test
    void draftLessonsAreNotInTheCatalogueOrTheContinueCard() {
        var id = lesson("Draft");
        fixture.dictationSentence(id, 1, "A sentence.");
        jdbc.sql("update dictation_lessons set status='DRAFT' where id=:id").param("id", id).update();
        assertThat(query.read(learner, topic, null, null, null, "newest", PageRequest.of(0, 12)).page().getContent())
                .isEmpty();
    }
}
