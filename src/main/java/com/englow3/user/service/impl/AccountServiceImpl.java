package com.englow3.user.service.impl;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.ratelimit.UserRateLimiter;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;
import com.englow3.user.entity.Role;
import com.englow3.user.entity.User;
import com.englow3.user.helper.AvatarPreset;
import com.englow3.user.repository.UserRepository;
import com.englow3.user.service.AccountService;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AccountServiceImpl implements AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountServiceImpl.class);

    /** A cap on any one kind of record, so one very active learner cannot make an export that exhausts memory. */
    private static final int MAX_ROWS_PER_KIND = 20_000;

    private final UserRepository userRepo;
    private final CurrentUser currentUser;
    private final UserDirectory directory;
    private final JdbcClient jdbc;
    private final ObjectStorageClient storage;
    private final ObjectMapper json;
    private final UserRateLimiter rateLimiter;

    @Value("${app.storage.avatar-bucket}")
    private String avatarBucket;

    @Value("${app.storage.speaking-bucket}")
    private String speakingBucket;

    @Value("${app.tutor.audio-bucket:speaking}")
    private String tutorAudioBucket;

    @Value("${app.storage.chat-bucket:chat}")
    private String chatBucket;

    @Value("${app.storage.support-bucket:englow3-support}")
    private String supportBucket;

    @Override
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Map<String, JsonNode> exportData() {
        UUID userId = requireUser().getId();
        // Reads a dozen tables; a person needs one copy, not one a second.
        rateLimiter.check(userId, "account-export", 3, Duration.ofMinutes(10));
        Map<String, JsonNode> out = new LinkedHashMap<>();
        out.put("supportTickets", rows("support_tickets", "reporter_id = :u", userId));
        out.put("account", rows("users", "id = :u", userId));
        out.put("learnerProfile", rows("learner_profiles", "user_id = :u", userId));
        out.put("learningPurposes", rows("user_learning_purposes", "user_id = :u", userId));
        out.put("targetSkills", rows("user_target_skills", "user_id = :u", userId));
        out.put("subscription", rows("user_subscriptions", "user_id = :u", userId));
        out.put("examAttempts", rows("exam_attempts", "user_id = :u", userId));
        out.put("examSectionResults", rows("attempt_section_results",
                "exam_attempt_id in (select id from exam_attempts where user_id = :u)", userId));
        out.put("fullTestSittings", rows("full_test_sittings", "user_id = :u", userId));
        out.put("fullTestComponentBindings", rows("full_test_component_attempts",
                "sitting_id in (select id from full_test_sittings where user_id=:u)", userId));
        out.put("fullTestBandRevisions", rows("full_test_band_revisions",
                "sitting_id in (select id from full_test_sittings where user_id=:u)", userId));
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
        out.put("levelChecks", rows("level_checks", "user_id=:u", userId));
        out.put("examAnswers", rows("attempt_answers",
                "exam_attempt_id in (select id from exam_attempts where user_id = :u)", userId));
        out.put("examSelections", rows("attempt_answer_options",
                "attempt_answer_id in (select a.id from attempt_answers a join exam_attempts e on e.id=a.exam_attempt_id where e.user_id=:u)",
                userId));
        out.put("assessmentAttempts", rows("assessment_attempts", "user_id = :u", userId));
        out.put("speakingAttempts", rows("speaking_attempts", "user_id = :u", userId));
        out.put("speakingWords", rows("speaking_attempt_words",
                "speaking_attempt_id in (select id from speaking_attempts where user_id=:u)", userId));
        out.put("dictationAttempts", rows("dictation_attempts", "user_id = :u", userId));
        out.put("quizAttempts", rows("quiz_attempts", "user_id = :u", userId));
        out.put("quizAnswers", rows("quiz_attempt_answers",
                "quiz_attempt_id in (select id from quiz_attempts where user_id=:u)", userId));
        out.put("tours", rows("user_tour_completions", "user_id=:u", userId));
        out.put("translationAttempts", rows("translation_attempts", "user_id = :u", userId));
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
        // The caller owns these blocks. Who blocked the caller must remain private.
        out.put("userBlocks", rows("user_blocks", "blocker_id = :u", userId));
        // Export the caller's contributions, never another participant's private messages or reports.
        out.put("chatMemberships", rows("chat_participants", "user_id = :u", userId));
        out.put("chatMessages", rows("chat_messages", "sender_id = :u", userId));
        out.put("chatUploads", rows("chat_image_uploads", "uploader_id = :u", userId));
        out.put("blogPosts", rows("blog_posts", "author_id = :u", userId));
        out.put("blogComments", rows("blog_comments", "author_id = :u", userId));
        out.put("blogImages", rows("blog_post_images", "uploader_id = :u", userId));
        out.put("blogPostTags",
                rows("blog_post_tags", "post_id in (select id from blog_posts where author_id = :u)", userId));
        out.put("blogLikes", rows("blog_post_likes", "user_id = :u", userId));
        out.put("blogSaves", rows("blog_post_saves", "user_id = :u", userId));
        var possiblyTruncated = out.entrySet().stream()
                .filter(e -> e.getValue().isArray() && e.getValue().size() >= MAX_ROWS_PER_KIND).map(Map.Entry::getKey)
                .toList();
        out.put("exportMetadata", json.createObjectNode().put("rowLimitPerKind", MAX_ROWS_PER_KIND)
                .set("possiblyTruncatedKinds", json.valueToTree(possiblyTruncated)));
        return out;
    }

    /**
     * Table and condition are literals written in this class, never request data, so assembling the statement from them
     * is not an injection point; only the user id travels as a bound parameter.
     */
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

    @Override
    @Transactional
    public void erase(String confirmEmail) {
        User user = requireUser();
        if (user.getRole() != Role.LEARNER) {
            // Staff own published content through foreign keys; deleting them would either fail or take lessons and
            // exams with it. Removing a back-office account is an administrator's decision, not a self-service one.
            throw new ConflictException("ACCOUNT_ERASURE_NOT_SELF_SERVICE",
                    "Staff and administrator accounts are removed by an administrator");
        }
        if (confirmEmail == null || !user.getEmail().equalsIgnoreCase(confirmEmail.trim())) {
            throw new BadRequestException("ACCOUNT_CONFIRMATION_MISMATCH",
                    "Type the email address of this account to confirm");
        }
        UUID id = user.getId();
        // Five wrong confirmations an hour is a slip; more is a script guessing.
        rateLimiter.check(id, "account-erase", 5, Duration.ofHours(1));
        // A job still running reads and writes the rows below; deleting under it would fail the job half-way and could
        // leave a result nobody owns. Waiting a few minutes is cheaper than that.
        if (jdbc.sql("select count(*) from ai_jobs where requested_by_user_id = :u and status in ('PENDING','RUNNING')")
                .param("u", id).query(Long.class).single() > 0) {
            throw new ConflictException("ACCOUNT_AI_WORK_PENDING",
                    "An AI job for this account is still running. Try again in a few minutes");
        }

        // Read before deleting, or the keys are gone with the rows that hold them. A submitted spoken assessment keeps
        // only the sealed copy's key; the upload it was copied from is still in the bucket under the key the start
        // gave it, which no row records any more - so it is named here the way AssessmentServiceImpl names it.
        List<String> speakingKeys = jdbc.sql("""
                select audio_object_key from assessment_attempts where user_id = :u and audio_object_key is not null
                union select 'productive/' || user_id || '/' || id || '.wav' from assessment_attempts
                      where user_id = :u and skill = 'SPEAKING'
                union select audio_object_key from speaking_attempts where user_id = :u and audio_object_key is not null
                union select a.audio_object_key from attempt_answers a join exam_attempts e on e.id = a.exam_attempt_id
                      where e.user_id = :u and a.audio_object_key is not null
                """).param("u", id).query(String.class).list();

        List<String> tutorKeys = jdbc.sql("select object_key from tutor_recordings where user_id = :u").param("u", id)
                .query(String.class).list();

        // The upload rows cascade with users; capture their keys before that loses the only reference.
        List<String> supportKeys = jdbc
                .sql("select image_key from support_tickets where reporter_id = :u and image_key is not null")
                .param("u", id).query(String.class).list();
        List<String> chatUploadKeys = jdbc.sql("select object_key from chat_image_uploads where uploader_id = :u")
                .param("u", id).query(String.class).list();

        // Foreign keys without a cascade, children before parents. Everything else hangs off users with ON DELETE
        // CASCADE and goes with the last statement.
        delete("delete from assessment_reviews where attempt_id in (select id from assessment_attempts where user_id = :u)",
                id);
        delete("delete from assessment_attempts where user_id = :u", id);
        delete("""
                delete from attempt_answer_options where attempt_answer_id in
                  (select a.id from attempt_answers a join exam_attempts e on e.id = a.exam_attempt_id where e.user_id = :u)
                """,
                id);
        delete("""
                delete from attempt_answer_criterion_scores where attempt_answer_id in
                  (select a.id from attempt_answers a join exam_attempts e on e.id = a.exam_attempt_id where e.user_id = :u)
                """,
                id);
        delete("delete from attempt_answers where exam_attempt_id in (select id from exam_attempts where user_id = :u)",
                id);
        delete("delete from attempt_section_results where exam_attempt_id in (select id from exam_attempts where user_id = :u)",
                id);
        delete("delete from exam_attempt_drafts where attempt_id in (select id from exam_attempts where user_id = :u)",
                id);
        delete("delete from exam_attempts where user_id = :u", id);
        delete("delete from ai_jobs where requested_by_user_id = :u", id);
        // A learner's own flashcard sets; cards, shares and others' progress on them go by cascade. Catalogue sets are
        // staff content, and staff accounts cannot be erased here.
        delete("delete from flashcard_sets where created_by_user_id = :u and kind = 'PERSONAL'", id);
        delete("delete from user_learning_purposes where user_id = :u", id);
        delete("delete from user_target_skills where user_id = :u", id);
        delete("delete from learner_profiles where user_id = :u", id);
        delete("delete from users where id = :u", id);

        // The sign-in itself. The application's database role owns this table on Supabase; GoTrue's own tables
        // (identities, sessions, refresh tokens) cascade from it, so every device is signed out at once.
        jdbc.sql("delete from auth.users where id = :a").param("a", user.getAuthProviderId()).update();
        directory.forget(user.getAuthProviderId());

        // A preset picture is a file of the web app, not of the bucket.
        String avatar = AvatarPreset.isPreset(user.getAvatarObjectKey()) ? null : user.getAvatarObjectKey();
        String banner = user.getBannerObjectKey();
        afterCommit(() -> {
            for (String key : new String[] { avatar, banner }) {
                removeObject(avatarBucket, key);
            }
            speakingKeys.forEach(key -> removeObject(speakingBucket, key));
            tutorKeys.forEach(key -> removeObject(tutorAudioBucket, key));
            supportKeys.forEach(key -> removeObject(supportBucket, key));
            chatUploadKeys.forEach(key -> removeObject(chatBucket, key));
            log.info("Erased account {}", id);
        });
    }

    private void delete(String sql, UUID userId) {
        jdbc.sql(sql).param("u", userId).update();
    }

    private User requireUser() {
        return userRepo.findByAuthProviderId(currentUser.authProviderId())
                .orElseThrow(() -> new NotFoundException("USER_NOT_FOUND", "No user is linked to this sign-in"));
    }

    /**
     * Files go after the database commit. Before it, a failed commit would leave rows pointing at files that were
     * already deleted; after it, the worst case is an orphan file, which a lifecycle rule can sweep and no learner ever
     * sees.
     */
    private void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private void removeObject(String bucket, String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        try {
            storage.delete(bucket, key);
        } catch (RuntimeException e) {
            log.warn("Could not remove stored file {} from {} after an account erasure", key, bucket, e);
        }
    }
}
