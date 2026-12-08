package com.englow3.user.service;

import java.time.Duration;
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
import com.englow3.shared.ratelimit.UserRateLimiter;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;
import com.englow3.user.entity.Role;
import com.englow3.user.entity.User;
import com.englow3.user.helper.AvatarPreset;
import com.englow3.user.query.AccountDataQuery;
import com.englow3.user.repository.UserRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Isolation;

@Service
@RequiredArgsConstructor
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    static final int MAX_EXPORTS_PER_WINDOW = 3;
    static final Duration EXPORT_WINDOW = Duration.ofMinutes(10);
    static final int MAX_ERASES_PER_WINDOW = 5;
    static final Duration ERASE_WINDOW = Duration.ofHours(1);

    private final UserRepository userRepo;
    private final CurrentUser currentUser;
    private final UserDirectory directory;
    private final JdbcClient jdbc;
    private final AccountDataQuery accountData;
    private final ObjectStorageClient storage;
    private final ObjectMapper json;
    private final UserRateLimiter rateLimiter;

    @Value("${app.storage.avatar-bucket}")
    private String avatarBucket;

    @Value("${app.storage.speaking-bucket}")
    private String speakingBucket;

    @Value("${app.tutor.audio-bucket}")
    private String tutorAudioBucket;

    @Value("${app.storage.support-bucket}")
    private String supportBucket;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Map<String, JsonNode> exportData() {
        // ------------- [1]. Rate-limit exports -------------
        UUID userId = requireUser().getId();
        rateLimiter.check(userId, "account-export", MAX_EXPORTS_PER_WINDOW, EXPORT_WINDOW);
        // ------------- [2]. Collect every row the user owns, per kind -------------
        Map<String, JsonNode> out = accountData.export(userId);
        // ------------- [3]. Say which kinds may have hit the row limit -------------
        var possiblyTruncated = out.entrySet().stream()
                .filter(e -> e.getValue().isArray() && e.getValue().size() >= AccountDataQuery.MAX_ROWS_PER_KIND)
                .map(Map.Entry::getKey).toList();
        out.put("exportMetadata", json.createObjectNode().put("rowLimitPerKind", AccountDataQuery.MAX_ROWS_PER_KIND)
                .set("possiblyTruncatedKinds", json.valueToTree(possiblyTruncated)));
        return out;
    }

    @Transactional
    public void erase(String confirmEmail) {
        // ------------- [1]. Only a learner erases their own account, and only after typing its email -------------
        User user = requireUser();
        if (user.getRole() != Role.LEARNER) {
            throw new ConflictException("ACCOUNT_ERASURE_NOT_SELF_SERVICE",
                    "Staff and administrator accounts are removed by an administrator");
        }
        if (confirmEmail == null || !user.getEmail().equalsIgnoreCase(confirmEmail.trim())) {
            throw new BadRequestException("ACCOUNT_CONFIRMATION_MISMATCH",
                    "Type the email address of this account to confirm");
        }
        UUID id = user.getId();
        rateLimiter.check(id, "account-erase", MAX_ERASES_PER_WINDOW, ERASE_WINDOW);

        // ------------- [2]. Wait for running AI jobs: they would write back rows for a deleted user -------------
        if (accountData.hasUnfinishedAiJobs(id)) {
            throw new ConflictException("ACCOUNT_AI_WORK_PENDING",
                    "An AI job for this account is still running. Try again in a few minutes");
        }

        // ------------- [3]. Collect stored-file keys before the rows that name them are gone -------------
        List<String> speakingKeys = accountData.speakingAudioKeys(id);
        List<String> tutorKeys = accountData.tutorAudioKeys(id);
        List<String> supportKeys = accountData.supportImageKeys(id);

        // ------------- [4]. Delete children before parents: these foreign keys are ON DELETE RESTRICT -------------
        // learner_profiles points at its placement attempt, so it goes before exam_attempts.
        delete("""
                delete from attempt_answer_options where attempt_answer_id in
                  (select a.id from attempt_answers a join exam_attempts e on e.id = a.exam_attempt_id where e.user_id = :u)
                """,
                id);
        delete("delete from attempt_answers where exam_attempt_id in (select id from exam_attempts where user_id = :u)",
                id);
        delete("delete from attempt_section_results where exam_attempt_id in (select id from exam_attempts where user_id = :u)",
                id);
        delete("delete from exam_attempt_drafts where attempt_id in (select id from exam_attempts where user_id = :u)",
                id);
        delete("delete from learner_profiles where user_id = :u", id);
        delete("delete from exam_attempts where user_id = :u", id);
        delete("delete from ai_jobs where requested_by_user_id = :u", id);
        delete("delete from flashcard_sets where created_by_user_id = :u and kind = 'PERSONAL'", id);
        delete("delete from user_learning_purposes where user_id = :u", id);
        delete("delete from user_target_skills where user_id = :u", id);
        delete("delete from users where id = :u", id);

        // ------------- [5]. Remove the sign-in, then the stored files once the deletion has committed -------------
        jdbc.sql("delete from auth.users where id = :a").param("a", user.getAuthProviderId()).update();
        directory.forget(user.getAuthProviderId());

        String avatar = AvatarPreset.isPreset(user.getAvatarObjectKey()) ? null : user.getAvatarObjectKey();
        String banner = user.getBannerObjectKey();
        afterCommit(() -> {
            for (String key : new String[] { avatar, banner }) {
                removeObject(avatarBucket, key);
            }
            speakingKeys.forEach(key -> removeObject(speakingBucket, key));
            tutorKeys.forEach(key -> removeObject(tutorAudioBucket, key));
            supportKeys.forEach(key -> removeObject(supportBucket, key));
            log.info("Erased account {}", id);
        });
    }

    private void delete(String sql, UUID userId) {
        jdbc.sql(sql).param("u", userId).update();
    }

    private User requireUser() {
        return userRepo.findByAuthProviderId(currentUser.authProviderId()).orElseThrow(UserNotFound::forSignIn);
    }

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
