package com.englow3.authoringdraft.service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.authoringdraft.api.AuthoringDrafts;
import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.authoringdraft.dto.result.AuthoringDraftResult;
import com.englow3.authoringdraft.dto.result.AuthoringDraftSummaryResult;
import com.englow3.authoringdraft.dto.result.SavedAuthoringDraftResult;
import com.englow3.authoringdraft.entity.AuthoringDraft;
import com.englow3.authoringdraft.repository.AuthoringDraftRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The autosave drafts of the content editors, each private to the staff member who typed it. It never asks whether the
 * content exists or can still be edited: that would need the content modules, which call this one.
 */
@Service
@RequiredArgsConstructor
public class AuthoringDraftService implements AuthoringDrafts {

    static final int MAX_DOCUMENT_BYTES = 2 * 1024 * 1024;
    static final int MAX_DRAFTS_PER_AUTHOR = 50;
    static final Duration RETENTION = Duration.ofDays(30);

    private final AuthoringDraftRepository draftRepo;
    private final UserDirectory userDirectory;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Transactional(readOnly = true)
    public Optional<AuthoringDraftResult> find(DraftContentType type, UUID contentId) {
        UUID me = userDirectory.requireCurrentUserId();
        return findOwn(me, type, contentId).map(draft -> new AuthoringDraftResult(draft.getVersion(),
                draft.getSavedAt(), mapper.readTree(draft.getDocument())));
    }

    /** Creates the draft when {@code expectedVersion} is null, otherwise overwrites the version the caller saw. */
    @Transactional
    public SavedAuthoringDraftResult save(DraftContentType type, UUID contentId, Long expectedVersion,
            JsonNode document) {
        // ---------------- [1]. Refuse a document that is not a JSON object, or is over the size limit ----------------
        if (!document.isObject()) {
            throw new BadRequestException("AUTHORING_DRAFT_INVALID", "A draft is a JSON object");
        }
        String json = mapper.writeValueAsString(document);
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_DOCUMENT_BYTES) {
            throw new BadRequestException("AUTHORING_DRAFT_TOO_LARGE",
                    "A draft can be at most %d MB".formatted(MAX_DOCUMENT_BYTES / (1024 * 1024)));
        }
        // ---------------- [2]. Find the author's draft of this content ----------------
        UUID me = userDirectory.requireCurrentUserId();
        Instant now = Instant.now(clock);
        Optional<AuthoringDraft> existing = findOwn(me, type, contentId);
        // ---------------- [3]. Overwrite it at the version the caller saw, or start it ----------------
        AuthoringDraft draft;
        if (existing.isPresent()) {
            if (expectedVersion == null) {
                throw contentChanged("Another tab already started this draft. Reload it");
            }
            draft = existing.get();
            draft.replace(expectedVersion, json, now);
        } else {
            if (expectedVersion != null) {
                throw contentChanged("This draft was discarded. Reload it");
            }
            // shortcut: counted without a lock, so simultaneous first saves can overshoot the limit by a few.
            if (draftRepo.countByAuthorUserId(me) >= MAX_DRAFTS_PER_AUTHOR) {
                throw new ConflictException("AUTHORING_DRAFT_LIMIT",
                        "You can keep at most %d drafts. Discard one first".formatted(MAX_DRAFTS_PER_AUTHOR));
            }
            draft = AuthoringDraft.start(type, contentId, me, json, now);
        }
        // ---------------- [4]. Write now, so that a clash with another tab surfaces here ----------------
        try {
            draftRepo.saveAndFlush(draft);
        } catch (DataIntegrityViolationException createdMeanwhile) {
            // Two tabs started the same draft at once; the unique index let one in. No other constraint can fail here.
            throw contentChanged("Another tab already started this draft. Reload it");
        }
        return new SavedAuthoringDraftResult(draft.getVersion(), draft.getSavedAt());
    }

    @Transactional
    public void delete(DraftContentType type, UUID contentId) {
        discard(type, contentId, userDirectory.requireCurrentUserId());
    }

    @Transactional(readOnly = true)
    public List<AuthoringDraftSummaryResult> listMine() {
        return draftRepo.findByAuthorUserIdOrderBySavedAtDesc(userDirectory.requireCurrentUserId()).stream()
                .map(row -> new AuthoringDraftSummaryResult(row.contentType(), row.contentId(), row.savedAt()))
                .toList();
    }

    @Override
    @Transactional
    public void discard(DraftContentType type, UUID contentIdOrNull, UUID userId) {
        draftRepo.deleteOwn(userId, type, contentIdOrNull);
    }

    @Override
    @Transactional
    public void discardAll(DraftContentType type, UUID contentId) {
        draftRepo.deleteAllOf(type, contentId);
    }

    /** Drafts nobody has written for {@link #RETENTION}; returns how many went. */
    @Transactional
    public int removeStale() {
        return draftRepo.deleteSavedBefore(Instant.now(clock).minus(RETENTION));
    }

    private Optional<AuthoringDraft> findOwn(UUID me, DraftContentType type, UUID contentId) {
        Optional<AuthoringDraft> draft = draftRepo.findByAuthorUserIdAndContentTypeAndContentId(me, type, contentId);
        draft.ifPresent(found -> found.requireOwnedBy(me));
        return draft;
    }

    private static ConflictException contentChanged(String message) {
        return new ConflictException("CONTENT_CHANGED", message);
    }
}
