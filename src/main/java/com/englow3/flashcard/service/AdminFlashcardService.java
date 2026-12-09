package com.englow3.flashcard.service;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.authoringdraft.api.AuthoringDrafts;
import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.flashcard.dto.command.AddFlashcardsCommand;
import com.englow3.flashcard.dto.command.CreateFlashcardSetCommand;
import com.englow3.flashcard.dto.command.SaveAuthoringCommand;
import com.englow3.flashcard.dto.result.AuthoringResult;
import com.englow3.flashcard.dto.result.ContentReviewResult;
import com.englow3.flashcard.dto.result.FlashcardImportResult;
import com.englow3.flashcard.dto.result.FlashcardSetSummaryResult;
import com.englow3.flashcard.entity.Flashcard;
import com.englow3.flashcard.entity.FlashcardSet;
import com.englow3.flashcard.entity.FlashcardSetStatus;
import com.englow3.flashcard.helper.FlashcardImport;
import com.englow3.flashcard.repository.FlashcardRepository;
import com.englow3.flashcard.repository.FlashcardSetRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.security.Roles;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;
import tools.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;

@Service
@RequiredArgsConstructor
public class AdminFlashcardService {

    private final FlashcardSetRepository setRepo;
    private final FlashcardRepository cardRepo;
    private final UserDirectory userDirectory;
    private final AuthoringDrafts authoringDrafts;
    private final CurrentUser currentUser;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final PresignedUrlResolver presignedUrls;
    @Value("${app.storage.learning-bucket}")
    private String learningBucket;

    @Transactional
    public FlashcardSetSummaryResult createSet(CreateFlashcardSetCommand command) {
        if (setRepo.existsBySlug(command.slug())) {
            throw new ConflictException("FLASHCARD_SET_SLUG_TAKEN",
                    "A set already uses the slug %s".formatted(command.slug()));
        }

        FlashcardSet set = setRepo.save(FlashcardSet.draft(command.slug(), command.name(), command.description(),
                command.topic(), command.targetLevel(), userDirectory.requireCurrentUserId(), clock.instant()));
        return summaryOf(set);
    }

    @Transactional
    public FlashcardSetSummaryResult addCards(AddFlashcardsCommand command) {
        // ------------- [1]. Lock the set and check cards may still be added -------------
        FlashcardSet set = requireSetForUpdate(command.flashcardSetId());
        set.requireAppendable(currentUser.hasRole(Roles.ADMIN));
        set.touchContent(clock.instant());
        // ------------- [2]. Append them after the last card -------------
        int nextOrderNo = cardRepo.findMaxOrderNo(set.getId()).orElse(0) + 1;

        List<Flashcard> cards = new ArrayList<>();
        for (AddFlashcardsCommand.NewCard card : command.cards()) {
            cards.add(Flashcard.of(set.getId(), nextOrderNo++, card.lemma(), card.partOfSpeech(), card.senseLabel(),
                    card.ipaUs(), card.ipaUk(), card.audioUsObjectKey(), card.audioUkObjectKey(), card.definitionEn(),
                    card.definitionVi(), card.exampleSentence(), card.exampleTranslationVi(), card.mnemonicTipVi(),
                    card.cefrLevel()));
        }
        cardRepo.saveAll(cards);

        return summaryOf(set);
    }

    @Transactional(readOnly = true)
    public FlashcardImportResult validateImport(String json) {
        return FlashcardImportResult.of(FlashcardImport.read(objectMapper, json), false);
    }

    @Transactional
    public FlashcardImportResult importCards(UUID setId, String json) {
        FlashcardSet set = requireSetForUpdate(setId);
        if (set.getStatus() != FlashcardSetStatus.DRAFT) {
            throw new ConflictException("FLASHCARD_SET_NOT_DRAFT",
                    "Cards can only be imported into a draft set; this one is %s".formatted(set.getStatus()));
        }

        FlashcardImport.Report report = FlashcardImport.read(objectMapper, json);
        if (!report.isEmpty()) {
            addCards(new AddFlashcardsCommand(setId, report.cards()));
        }

        return FlashcardImportResult.of(report, true);
    }

    @Transactional(readOnly = true)
    public Page<ContentReviewResult> searchForAuthoring(FlashcardSetStatus status, String title, Pageable pageable) {
        UUID scope = userDirectory.authoringScope();
        Page<FlashcardSet> page = scope == null ? setRepo.searchForAuthoring(status, title, pageable)
                : setRepo.searchVisibleForAuthoring(status, title, scope, pageable);
        Map<UUID, Long> counts = cardRepo.countBySetIds(page.getContent().stream().map(FlashcardSet::getId).toList());

        return page.map(set -> ContentReviewResult.of(set, counts.getOrDefault(set.getId(), 0L)));
    }

    @Transactional
    public ContentReviewResult publish(UUID setId) {
        FlashcardSet set = requireSetForUpdate(setId);
        set.publish(cardRepo.countByFlashcardSetId(setId), clock.instant());
        authoringDrafts.discardAll(DraftContentType.FLASHCARD_SET, setId);
        return reviewStateOf(set);
    }

    @Transactional
    public ContentReviewResult submitForReview(UUID setId) {
        FlashcardSet set = requireSetForUpdate(setId);
        set.submitForReview(cardRepo.countByFlashcardSetId(setId), clock.instant());
        authoringDrafts.discardAll(DraftContentType.FLASHCARD_SET, setId);

        return reviewStateOf(set);
    }

    @Transactional
    public ContentReviewResult approve(UUID setId) {
        FlashcardSet set = requireSetForUpdate(setId);
        set.approve(userDirectory.requireCurrentUserId(), cardRepo.countByFlashcardSetId(setId), clock.instant());

        return reviewStateOf(set);
    }

    @Transactional
    public ContentReviewResult reject(UUID setId, String note) {
        FlashcardSet set = requireSetForUpdate(setId);
        set.reject(userDirectory.requireCurrentUserId(), note, clock.instant());

        return reviewStateOf(set);
    }

    @Transactional
    public ContentReviewResult restore(UUID setId) {
        FlashcardSet set = requireSetForUpdate(setId);
        set.restore();
        return reviewStateOf(set);
    }

    @Transactional
    public ContentReviewResult archive(UUID setId) {
        FlashcardSet set = requireSetForUpdate(setId);
        set.archive();
        authoringDrafts.discardAll(DraftContentType.FLASHCARD_SET, setId);
        return reviewStateOf(set);
    }

    private ContentReviewResult reviewStateOf(FlashcardSet set) {
        return ContentReviewResult.of(set, cardRepo.countByFlashcardSetId(set.getId()));
    }

    private FlashcardSetSummaryResult summaryOf(FlashcardSet set) {
        return FlashcardSetSummaryResult.of(set, null, cardRepo.countByFlashcardSetId(set.getId()), 0L, 0L, null);
    }

    @Transactional(readOnly = true)
    public AuthoringResult authoringDetail(UUID id) {
        var item = requireSet(id);
        return new AuthoringResult(id, item.getVersion(), item.getStatus().name(), item.getReview().getReviewNote(),
                new CreateFlashcardSetCommand(item.getSlug(), item.getName(), item.getDescription(), item.getTopic(),
                        item.getTargetLevel()),
                cardRepo.findByFlashcardSetIdOrderByOrderNo(id).stream()
                        .map(c -> new AddFlashcardsCommand.NewCard(c.getLemma(), c.getPartOfSpeech(), c.getSenseLabel(),
                                c.getIpaUs(), c.getIpaUk(), c.getAudioUsObjectKey(), c.getAudioUkObjectKey(),
                                c.getDefinitionEn(), c.getDefinitionVi(), c.getExampleSentence(),
                                c.getExampleTranslationVi(), c.getMnemonicTipVi(), c.getCefrLevel()))
                        .toList(),
                mediaUrls(id));
    }

    private Map<String, String> mediaUrls(UUID id) {
        return cardRepo.findByFlashcardSetIdOrderByOrderNo(id).stream()
                .flatMap(c -> Stream.of(c.getAudioUsObjectKey(), c.getAudioUkObjectKey())).filter(Objects::nonNull)
                .filter(k -> !k.isBlank()).distinct().collect(Collectors.toMap(Function.identity(),
                        key -> presignedUrls.resolve(learningBucket, key, Duration.ofHours(1))));
    }

    @Transactional
    public AuthoringResult saveAuthoring(SaveAuthoringCommand command) {
        // ------------- [1]. Create a new set, or lock and update one at the editor's version -------------
        UUID id = command.id();
        if (id == null) {
            id = createSet(command.metadata()).id();
        } else {
            if (command.version() == null) {
                throw new BadRequestException("CONTENT_VERSION_REQUIRED", "A version is required when editing");
            }
            var item = requireSetForUpdate(id);
            if (setRepo.existsBySlugAndIdNot(command.metadata().slug(), id)) {
                throw new ConflictException("CONTENT_SLUG_TAKEN", "Another item uses this slug");
            }
            item.updateDraft(command.metadata(), command.version(), clock.instant());
            setRepo.flush();
        }
        // ------------- [2]. Replace all of its cards -------------
        cardRepo.deleteAllInBatch(cardRepo.findByFlashcardSetIdOrderByOrderNo(id));
        addCards(new AddFlashcardsCommand(id, command.cards()));
        setRepo.flush();
        // ------------- [3]. Drop the author's autosave draft, which this save has made obsolete -------------
        authoringDrafts.discard(DraftContentType.FLASHCARD_SET, command.id(), userDirectory.requireCurrentUserId());
        // ------------- [4]. Return the fresh state -------------
        return authoringDetail(id);
    }

    private FlashcardSet requireSet(UUID setId) {
        return checked(setRepo.findById(setId), setId);
    }

    private FlashcardSet requireSetForUpdate(UUID setId) {
        return checked(setRepo.findByIdForUpdate(setId), setId);
    }

    private FlashcardSet checked(Optional<FlashcardSet> found, UUID setId) {
        FlashcardSet set = found.filter(s -> !s.isPersonal())
                .orElseThrow(() -> new NotFoundException("No flashcard set with id %s".formatted(setId)));
        if (set.getStatus() != FlashcardSetStatus.PUBLISHED)
            userDirectory.requireAuthorAccess(set.getCreatedByUserId());
        return set;
    }
}
