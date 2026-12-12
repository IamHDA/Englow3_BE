package com.englow3.tutor.service;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.englow3.ai.api.AiJobQueue;
import com.englow3.shared.error.BadRequestException;
import com.englow3.tutor.dto.result.TutorDataPageResult;
import com.englow3.tutor.repository.TutorDataRepository;
import com.englow3.user.api.UserDirectory;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class TutorDataService {
    private final UserDirectory users;
    private final AiJobQueue jobs;
    private final TutorDataRepository dataRepo;
    private final TutorAccessService access;

    @Transactional(readOnly = true)
    public TutorDataPageResult export(String kind, int page) {
        if (page < 0 || page > 100000)
            throw new BadRequestException("TUTOR_EXPORT_PAGE", "Invalid export page");
        var items = dataRepo.export(users.requireCurrentUserId(), kind, page);
        return new TutorDataPageResult(items.stream().limit(2).toList(), page, items.size() > 2);
    }

    @Transactional
    public void purge() {
        var user = users.requireCurrentUserId();
        jobs.lockBudget(user);
        jobs.purgeTutorData(user);
        dataRepo.purge(user);
    }

    @Transactional
    public void purgeConversation(UUID id) {
        // ------------- [1]. Budget before the conversation, the order a send takes them in -------------
        var user = users.requireCurrentUserId();
        jobs.lockBudget(user);
        access.lockOwned(id, user);
        // ------------- [2]. Scrub its queued replies, then delete it and fence its old requests -------------
        jobs.purgeTutorReplies(dataRepo.messageIds(id), user);
        dataRepo.purgeConversation(user, id);
    }
}
