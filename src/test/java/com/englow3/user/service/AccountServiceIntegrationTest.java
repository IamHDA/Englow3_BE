package com.englow3.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.englow3.ai.api.AiJobQueue;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import tools.jackson.databind.JsonNode;

/**
 * Erasing an account against the real schema. The foreign keys are the point: some cascade, some restrict, and a delete
 * that is correct for one table fails on another - which a mocked repository cannot show.
 */
class AccountServiceIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private AccountService account;

    @Autowired
    private AiJobQueue queue;

    @Autowired
    private JdbcClient jdbc;

    @MockitoBean
    private ObjectStorageClient storage;

    private UUID authId;
    private UUID userId;
    private String email;
    private UUID examId;

    /** Signs up through auth.users, so the real sync trigger creates the learner exactly as production does. */
    @BeforeEach
    void signUp() {
        authId = UUID.randomUUID();
        email = "erase-%s@example.com".formatted(authId);
        jdbc.sql("insert into auth.users (id, email) values (:id, :email)").param("id", authId).param("email", email)
                .update();
        userId = jdbc.sql("select id from users where auth_provider_id = :a").param("a", authId).query(UUID.class)
                .single();
        signIn(authId);
        examId = new ExamFixture(jdbc).publishedExam("Erase Test " + authId, new LearnerFixture(jdbc).learner());
    }

    @AfterEach
    void cleanUp() {
        SecurityContextHolder.clearContext();
        jdbc.sql("delete from attempt_section_results where exam_attempt_id in "
                + "(select id from exam_attempts where exam_id = :e)").param("e", examId).update();
        jdbc.sql("delete from exam_attempts where exam_id = :e").param("e", examId).update();
        jdbc.sql("delete from exams where id = :e").param("e", examId).update();
        jdbc.sql("delete from ai_jobs where requested_by_user_id = :u").param("u", userId).update();
        jdbc.sql("delete from users where id = :u").param("u", userId).update();
        jdbc.sql("delete from auth.users where id = :a").param("a", authId).update();
    }

    private void signIn(UUID subject) {
        Jwt token = Jwt.withTokenValue("test").header("alg", "none").subject(subject.toString()).issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600)).build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(token, List.of(new SimpleGrantedAuthority("ROLE_LEARNER"))));
    }

    private UUID sit(UUID learner) {
        UUID attempt = UUID.randomUUID();
        jdbc.sql("""
                insert into exam_attempts (id, exam_id, exam_version_number, user_id, status, started_at, expires_at,
                                           max_raw_score, question_count, score_percentage, mode)
                values (:id, :exam, 1, :user, 'SCORED', now(), now() + interval '1 hour', 100, 10, 50, 'FULL')
                """).param("id", attempt).param("exam", examId).param("user", learner).update();
        jdbc.sql("""
                insert into attempt_section_results (id, exam_attempt_id, section_type, max_raw_score, question_count)
                values (:id, :attempt, 'LISTENING', 100, 10)
                """).param("id", UUID.randomUUID()).param("attempt", attempt).update();
        return attempt;
    }

    private long count(String table, String column, UUID id) {
        return jdbc.sql("select count(*) from " + table + " where " + column + " = :id").param("id", id)
                .query(Long.class).single();
    }

    /** Foreign keys that restrict (attempts and their rows) and ones that cascade, in one erasure. */
    @Test
    void removesTheLearnerTheirAttemptsAndTheirSignIn() {
        sit(userId);
        jdbc.sql("""
                insert into user_subscriptions (user_id, plan, billing_period, current_period_end)
                values (:u, 'PRO', 'MONTHLY', now() + interval '10 days')
                """).param("u", userId).update();
        jdbc.sql("update users set avatar_object_key = 'me.png' where id = :u").param("u", userId).update();

        jdbc.sql(
                """
                        insert into support_tickets (id, reporter_id, title, description, image_key, status, created_at, updated_at)
                        values (gen_random_uuid(), :u, 'Bug', 'Steps', 'tickets/erase-test/screenshot', 'OPEN', now(), now())
                        """)
                .param("u", userId).update();

        account.erase(email);

        assertThat(count("support_tickets", "reporter_id", userId)).isZero();
        verify(storage).delete(anyString(), eq("tickets/erase-test/screenshot"));
        assertThat(count("users", "id", userId)).isZero();
        assertThat(count("auth.users", "id", authId)).isZero();
        assertThat(count("exam_attempts", "user_id", userId)).isZero();
        assertThat(count("user_subscriptions", "user_id", userId)).isZero();
        verify(storage).delete(anyString(), eq("me.png"));
    }

    /**
     * A spoken exam answer keeps the key of its sealed recording, and so does its grading. Erasure removes the file
     * and, with the user, every grading of the learner's answers and the review assignments hanging off them.
     */
    @Test
    void removesTheRecordingOfASpokenExamAnswerAndItsGradings() {
        ExamFixture papers = new ExamFixture(jdbc);
        UUID section = papers.section(examId, 1, "SPEAKING");
        UUID set = papers.questionSet(papers.part(section, 1, "Part 2"), 1);
        UUID question = papers.responseQuestion(set, 1, "SPOKEN_RESPONSE", "PART_2");
        UUID attempt = sit(userId), answer = UUID.randomUUID(), grading = UUID.randomUUID();
        String recording = "exam-recordings/%s/%s.wav".formatted(attempt, question);
        jdbc.sql("""
                insert into attempt_answers (id, exam_attempt_id, question_id, audio_object_key, is_correct,
                                             grading_status, answered_at)
                values (:id, :attempt, :question, :key, false, 'AWAITING_MARKS', now())
                """).param("id", answer).param("attempt", attempt).param("question", question).param("key", recording)
                .update();
        jdbc.sql("""
                insert into answer_gradings (id, answer_id, revision, submitted_by, skill, prompt_snapshot,
                                             audio_object_key, status, created_at)
                values (:id, :answer, 1, :u, 'SPEAKING', '{}'::jsonb, :key, 'NEEDS_REVIEW', now())
                """).param("id", grading).param("answer", answer).param("u", userId).param("key", recording).update();
        jdbc.sql("""
                insert into answer_review_assignments (id, grading_id, reviewer_id, assigned_by, note, created_at)
                values (gen_random_uuid(), :grading, :reviewer, :reviewer, 'Queue balance', now())
                """).param("grading", grading).param("reviewer", new LearnerFixture(jdbc).staff("Reviewer")).update();
        try {
            assertThat(account.exportData().get("answerGradings")).hasSize(1);
            assertThat(account.exportData().get("answerReviewAssignments")).hasSize(1);

            account.erase(email);

            verify(storage).delete(anyString(), eq(recording));
            assertThat(count("answer_gradings", "id", grading)).isZero();
            assertThat(count("answer_review_assignments", "grading_id", grading)).isZero();
            assertThat(count("attempt_answers", "id", answer)).isZero();
        } finally {
            jdbc.sql("delete from questions where id = :q").param("q", question).update();
            jdbc.sql("delete from question_sets where id = :s").param("s", set).update();
            jdbc.sql("delete from section_parts where exam_section_id = :s").param("s", section).update();
            jdbc.sql("delete from exam_sections where id = :s").param("s", section).update();
        }
    }

    /**
     * A learner's own flashcard set points at the user row with a restricting key, so erasure has to remove it first -
     * cards, shares and other learners' progress go with it by cascade. A catalogue set is staff content and stays.
     */
    @Test
    void removesTheLearnersOwnFlashcardSetsButNotTheCatalogue() {
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID other = fixture.learner();
        UUID personal = fixture.publishedFlashcardSet("Mine", userId);
        jdbc.sql("update flashcard_sets set kind = 'PERSONAL', visibility = 'SELECTED_FRIENDS' where id = :id")
                .param("id", personal).update();
        UUID card = fixture.flashcard(personal, 1, "ticket");
        fixture.review(other, card, "LEARNING", java.time.Instant.now());
        jdbc.sql("insert into flashcard_set_shares (flashcard_set_id, user_id) values (:s, :u)").param("s", personal)
                .param("u", other).update();
        UUID catalogue = fixture.publishedFlashcardSet("Catalogue", other);

        account.erase(email);

        assertThat(count("flashcard_sets", "id", personal)).isZero();
        assertThat(count("flashcard_reviews", "flashcard_id", card)).isZero();
        assertThat(count("flashcard_set_shares", "flashcard_set_id", personal)).isZero();
        assertThat(count("flashcard_sets", "id", catalogue)).isEqualTo(1);
    }

    @Test
    void leavesOtherPeopleAndSharedContentAlone() {
        UUID other = new LearnerFixture(jdbc).learner();
        sit(other);
        sit(userId);

        account.erase(email);

        assertThat(count("exam_attempts", "user_id", other)).isEqualTo(1);
        assertThat(count("exams", "id", examId)).isEqualTo(1);
        assertThat(count("users", "id", other)).isEqualTo(1);
    }

    @Test
    void refusesAnEmailThatIsNotTheAccounts() {
        sit(userId);

        assertThatThrownBy(() -> account.erase("someone-else@example.com")).isInstanceOf(BadRequestException.class);

        assertThat(count("users", "id", userId)).isEqualTo(1);
        assertThat(count("auth.users", "id", authId)).isEqualTo(1);
        verify(storage, never()).delete(anyString(), anyString());
    }

    @Test
    void ignoresCaseAndSurroundingSpacesInTheConfirmation() {
        account.erase("  " + email.toUpperCase() + " ");

        assertThat(count("users", "id", userId)).isZero();
    }

    /** A running job still reads these rows; erasing under it would fail the job half-way. */
    @Test
    void waitsForAnAiJobThatIsStillRunning() {
        UUID target = UUID.randomUUID();
        queue.enqueueSpeechAssessment(target, "{}", "erase:" + target, "v1", userId);

        assertThatThrownBy(() -> account.erase(email)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("still running");

        assertThat(count("users", "id", userId)).isEqualTo(1);
    }

    /** Staff own published content through foreign keys; their removal is an administrator's decision. */
    @Test
    void doesNotLetStaffEraseThemselves() {
        jdbc.sql("update users set role = 'STAFF' where id = :u").param("u", userId).update();

        assertThatThrownBy(() -> account.erase(email)).isInstanceOf(ConflictException.class);

        assertThat(count("users", "id", userId)).isEqualTo(1);
    }

    @Test
    void exportsSocialRecordsWithoutRevealingWhoBlockedTheCaller() {
        LearnerFixture fixture = new LearnerFixture(jdbc);
        UUID sentTo = fixture.learner();
        UUID receivedFrom = fixture.learner();
        UUID accepted = fixture.learner();
        UUID unrelated = fixture.learner();
        UUID blockedByMe = fixture.learner();
        UUID blockedMe = fixture.learner();
        UUID sentId = UUID.randomUUID(), receivedId = UUID.randomUUID(), acceptedId = UUID.randomUUID();
        for (var row : List.of(Map.of("id", sentId, "requester", userId, "addressee", sentTo, "status", "PENDING"),
                Map.of("id", receivedId, "requester", receivedFrom, "addressee", userId, "status", "PENDING"),
                Map.of("id", acceptedId, "requester", userId, "addressee", accepted, "status", "ACCEPTED"),
                Map.of("id", UUID.randomUUID(), "requester", sentTo, "addressee", unrelated, "status", "PENDING"))) {
            jdbc.sql("""
                    insert into friendships (id, requester_id, addressee_id, status, accepted_at)
                    values (:id, :requester, :addressee, :status, case when :status = 'ACCEPTED' then now() end)
                    """).params(row).update();
        }
        jdbc.sql(
                "insert into user_blocks (blocker_id, blocked_id) values (:owner, :blocked), (:blocker, :owner), (:other, :blocked)")
                .param("owner", userId).param("blocked", blockedByMe).param("blocker", blockedMe)
                .param("other", unrelated).update();

        Map<String, JsonNode> data = account.exportData();

        assertThat(data.get("friendships")).hasSize(3);
        assertThat(data.get("friendships")).extracting(row -> row.get("id").asString())
                .containsExactlyInAnyOrder(sentId.toString(), receivedId.toString(), acceptedId.toString());
        assertThat(data.get("userBlocks")).hasSize(1);
        assertThat(data.get("userBlocks").get(0).get("blocker_id").asString()).isEqualTo(userId.toString());
        assertThat(data.get("userBlocks").get(0).get("blocked_id").asString()).isEqualTo(blockedByMe.toString());
        assertThat(data.get("userBlocks").toString()).doesNotContain(blockedMe.toString(), unrelated.toString());
        assertThat(data.get("exportMetadata").get("rowLimitPerKind").asInt()).isEqualTo(20_000);
    }

    @Test
    void exportsOnlyTheCallersOwnRecords() {
        UUID other = new LearnerFixture(jdbc).learner();
        sit(other);
        sit(userId);
        sit(userId);

        Map<String, JsonNode> data = account.exportData();

        assertThat(data.get("account").get(0).get("email").asString()).isEqualTo(email);
        assertThat(data.get("examAttempts")).hasSize(2);
        data.get("examAttempts").forEach(row -> assertThat(row.get("user_id").asString()).isEqualTo(userId.toString()));
        assertThat(data.get("subscription")).isEmpty();
        assertThat(data).containsKeys("flashcardReviews", "dictationAttempts", "tutorMessages", "answerGradings",
                "answerReviewAssignments");
    }

    @Test
    void exportsOwnChatAndBlogContributionsAndCleansOnlyUnsentChatImages() {
        UUID other = new LearnerFixture(jdbc).learner();
        UUID conversation = UUID.randomUUID(), post = UUID.randomUUID();
        String unsent = "chat/unsent-" + conversation + ".png";
        String sent = "chat/sent-" + conversation + ".png";
        jdbc.sql("insert into chat_conversations (id, direct_key) values (:id, :key)").param("id", conversation)
                .param("key", conversation.toString()).update();
        jdbc.sql("insert into chat_participants (conversation_id, user_id) values (:id, :me), (:id, :other)")
                .param("id", conversation).param("me", userId).param("other", other).update();
        jdbc.sql("""
                insert into chat_messages (id, conversation_id, seq, sender_id, client_id, body, image_object_key)
                values (gen_random_uuid(), :c, 1, :me, 'mine', 'My text', :image),
                       (gen_random_uuid(), :c, 2, :other, 'theirs', 'Private other text', null)
                """).param("c", conversation).param("me", userId).param("other", other).param("image", sent).update();
        jdbc.sql(
                """
                        insert into chat_image_uploads (id, conversation_id, uploader_id, object_key, content_type, content_length)
                        values (gen_random_uuid(), :c, :me, :key, 'image/png', 100)
                        """)
                .param("c", conversation).param("me", userId).param("key", unsent).update();
        jdbc.sql("insert into blog_posts (id, author_id, title, body) values (:id, :me, 'My post', 'My content')")
                .param("id", post).param("me", userId).update();
        jdbc.sql("""
                insert into blog_comments (id, post_id, author_id, body)
                values (gen_random_uuid(), :post, :me, 'My comment'),
                       (gen_random_uuid(), :post, :other, 'Another comment')
                """).param("post", post).param("me", userId).param("other", other).update();
        try {
            Map<String, JsonNode> data = account.exportData();
            assertThat(data.get("chatMessages")).hasSize(1);
            assertThat(data.get("chatMessages").get(0).get("body").asString()).isEqualTo("My text");
            assertThat(data.get("chatMemberships")).hasSize(1);
            assertThat(data.get("chatUploads")).hasSize(1);
            assertThat(data.get("blogPosts")).hasSize(1);
            assertThat(data.get("blogComments")).hasSize(1);
            assertThat(data.toString()).doesNotContain("Private other text", "Another comment");

            account.erase(email);

            verify(storage).delete(anyString(), eq(unsent));
            verify(storage, never()).delete(anyString(), eq(sent));
            assertThat(count("chat_image_uploads", "uploader_id", userId)).isZero();
            assertThat(count("chat_messages", "conversation_id", conversation)).isEqualTo(2);
            assertThat(count("chat_messages", "sender_id", userId)).isZero();
            assertThat(count("blog_posts", "id", post)).isEqualTo(1);
            assertThat(count("blog_posts", "author_id", userId)).isZero();
        } finally {
            jdbc.sql("delete from chat_conversations where id = :id").param("id", conversation).update();
            jdbc.sql("delete from blog_posts where id = :id").param("id", post).update();
        }
    }
}
