package com.englow3.user.query;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

/** Cross-module reads for account export and erasure, documented in docs/module-map.md. */
@Component
@RequiredArgsConstructor
public class AccountDataQuery {

    public static final int MAX_ROWS_PER_KIND = 20_000;

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    /** Every row the user owns, per kind, at most {@link #MAX_ROWS_PER_KIND} rows each. */
    public Map<String, JsonNode> export(UUID userId) {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        out.put("supportTickets", rows("support_tickets", "reporter_id = :u", userId));
        out.put("account", rows("users", "id = :u", userId));
        out.put("learnerProfile", rows("learner_profiles", "user_id = :u", userId));
        out.put("learningPurposes", rows("user_learning_purposes", "user_id = :u", userId));
        out.put("targetSkills", rows("user_target_skills", "user_id = :u", userId));
        out.put("examAttempts", rows("exam_attempts", "user_id = :u", userId));
        out.put("examSectionResults", rows("attempt_section_results",
                "exam_attempt_id in (select id from exam_attempts where user_id = :u)", userId));
        out.put("roadmaps", rows("learning_roadmaps", "user_id = :u", userId));
        out.put("roadmapStages",
                rows("roadmap_stages", "roadmap_id in (select id from learning_roadmaps where user_id = :u)", userId));
        out.put("roadmapItems", rows("roadmap_items",
                "stage_id in (select s.id from roadmap_stages s join learning_roadmaps r on r.id=s.roadmap_id where r.user_id=:u)",
                userId));
        out.put("roadmapMilestones", rows("roadmap_milestones",
                "stage_id in (select s.id from roadmap_stages s join learning_roadmaps r on r.id=s.roadmap_id where r.user_id=:u)",
                userId));
        out.put("roadmapAdjustments", rows("roadmap_adjustments",
                "roadmap_id in (select id from learning_roadmaps where user_id=:u)", userId));
        out.put("examAnswers", rows("attempt_answers",
                "exam_attempt_id in (select id from exam_attempts where user_id = :u)", userId));
        out.put("examSelections", rows("attempt_answer_options",
                "attempt_answer_id in (select a.id from attempt_answers a join exam_attempts e on e.id=a.exam_attempt_id where e.user_id=:u)",
                userId));
        out.put("answerGradings", rows("answer_gradings", "submitted_by = :u", userId));
        out.put("answerReviewAssignments", rows("answer_review_assignments",
                "grading_id in (select id from answer_gradings where submitted_by = :u)", userId));
        out.put("dictationAttempts", rows("dictation_attempts", "user_id = :u", userId));
        out.put("flashcardSets", rows("flashcard_sets", "created_by_user_id = :u and kind = 'PERSONAL'", userId));
        out.put("flashcards", rows("flashcards",
                "flashcard_set_id in (select id from flashcard_sets where created_by_user_id = :u and kind = 'PERSONAL')",
                userId));
        out.put("flashcardSetShares", rows("flashcard_set_shares",
                "flashcard_set_id in (select id from flashcard_sets where created_by_user_id = :u and kind = 'PERSONAL')",
                userId));
        out.put("flashcardReviews", rows("flashcard_reviews", "user_id = :u", userId));
        out.put("flashcardReviewLogs", rows("flashcard_review_logs", "user_id = :u", userId));
        out.put("tutorConversations", rows("tutor_conversations", "user_id = :u", userId));
        out.put("tutorMessages", rows("tutor_messages",
                "tutor_conversation_id in (select id from tutor_conversations where user_id = :u)", userId));
        out.put("friendships", rows("friendships", "requester_id = :u or addressee_id = :u", userId));
        out.put("blogPosts", rows("blog_posts", "author_id = :u", userId));
        out.put("blogComments", rows("blog_comments", "author_id = :u", userId));
        out.put("blogImages", rows("blog_post_images", "uploader_id = :u", userId));
        out.put("blogPostTags",
                rows("blog_post_tags", "post_id in (select id from blog_posts where author_id = :u)", userId));
        out.put("blogLikes", rows("blog_post_likes", "user_id = :u", userId));
        out.put("blogSaves", rows("blog_post_saves", "user_id = :u", userId));
        return out;
    }

    public boolean hasUnfinishedAiJobs(UUID userId) {
        return jdbc
                .sql("select count(*) from ai_jobs where requested_by_user_id = :u and status in ('PENDING','RUNNING')")
                .param("u", userId).query(Long.class).single() > 0;
    }

    public List<String> speakingAudioKeys(UUID userId) {
        return jdbc
                .sql("""
                        select distinct a.audio_object_key from attempt_answers a join exam_attempts e on e.id = a.exam_attempt_id
                         where e.user_id = :u and a.audio_object_key is not null
                        """)
                .param("u", userId).query(String.class).list();
    }

    public List<String> tutorAudioKeys(UUID userId) {
        return jdbc.sql("select object_key from tutor_recordings where user_id = :u").param("u", userId)
                .query(String.class).list();
    }

    public List<String> supportImageKeys(UUID userId) {
        return jdbc.sql("select image_key from support_tickets where reporter_id = :u and image_key is not null")
                .param("u", userId).query(String.class).list();
    }

    private JsonNode rows(String table, String condition, UUID userId) {
        String text = jdbc
                .sql("select coalesce(jsonb_agg(to_jsonb(t)), '[]'::jsonb)::text from (select * from " + table
                        + " where " + condition + " limit " + MAX_ROWS_PER_KIND + ") t")
                .param("u", userId).query(String.class).single();
        try {
            return json.readTree(text);
        } catch (JacksonException e) {
            throw new IllegalStateException("Postgres returned JSON that does not parse for " + table, e);
        }
    }
}
