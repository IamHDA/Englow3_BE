package com.englow3.flashcard.service.impl;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.flashcard.dto.command.FlashcardSetScope;
import com.englow3.flashcard.dto.command.RateFlashcardCommand;
import com.englow3.flashcard.dto.result.FlashcardResult;
import com.englow3.flashcard.dto.result.FlashcardReviewResult;
import com.englow3.flashcard.dto.result.FlashcardSetDetailResult;
import com.englow3.flashcard.dto.result.FlashcardSetSummaryResult;
import com.englow3.flashcard.entity.Flashcard;
import com.englow3.flashcard.entity.FlashcardReview;
import com.englow3.flashcard.entity.FlashcardReviewLog;
import com.englow3.flashcard.entity.FlashcardSet;
import com.englow3.flashcard.entity.FlashcardSetShareId;
import com.englow3.flashcard.entity.FlashcardSetVisibility;
import com.englow3.flashcard.helper.FlashcardSrs;
import com.englow3.flashcard.repository.FlashcardRepository;
import com.englow3.flashcard.repository.FlashcardReviewLogRepository;
import com.englow3.flashcard.repository.FlashcardReviewRepository;
import com.englow3.flashcard.repository.FlashcardSetRepository;
import com.englow3.flashcard.repository.FlashcardSetShareRepository;
import com.englow3.flashcard.service.FlashcardService;
import com.englow3.friendship.api.FriendshipReader;
import com.englow3.progress.api.ExperiencePointsPolicy;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.PublicProfileReader;
import com.englow3.user.api.UserDirectory;

/**
 * Reading the catalogue and answering cards. Scheduling itself is {@link FlashcardSrs}; this class decides which cards
 * to show, writes the outcome, and appends the log row the statistics are later built from.
 */
@Service
public class FlashcardServiceImpl implements FlashcardService {

    private final FlashcardSetRepository setRepo;
    private final FlashcardRepository cardRepo;
    private final FlashcardReviewRepository reviewRepo;
    private final FlashcardReviewLogRepository reviewLogRepo;
    private final UserDirectory userDirectory;
    private final PresignedUrlResolver presignedUrls;
    private final Clock clock;
    private final String learningBucket;
    private final Duration mediaUrlTtl;
    private final com.englow3.flashcard.query.FlashcardCatalogueQuery catalogueQuery;
    private final FlashcardSetShareRepository shareRepo;
    private final FriendshipReader friendshipReader;
    private final PublicProfileReader publicProfileReader;

    public FlashcardServiceImpl(FlashcardSetRepository setRepo, FlashcardRepository cardRepo,
            FlashcardReviewRepository reviewRepo, FlashcardReviewLogRepository reviewLogRepo,
            UserDirectory userDirectory, PresignedUrlResolver presignedUrls, Clock clock,
            @Value("${app.storage.learning-bucket}") String learningBucket,
            @Value("${app.storage.learning-media-url-ttl:PT3H}") Duration mediaUrlTtl,
            com.englow3.flashcard.query.FlashcardCatalogueQuery catalogueQuery, FlashcardSetShareRepository shareRepo,
            FriendshipReader friendshipReader, PublicProfileReader publicProfileReader) {
        this.setRepo = setRepo;
        this.cardRepo = cardRepo;
        this.reviewRepo = reviewRepo;
        this.reviewLogRepo = reviewLogRepo;
        this.userDirectory = userDirectory;
        this.presignedUrls = presignedUrls;
        this.clock = clock;
        this.learningBucket = learningBucket;
        this.mediaUrlTtl = mediaUrlTtl;
        this.catalogueQuery = catalogueQuery;
        this.shareRepo = shareRepo;
        this.friendshipReader = friendshipReader;
        this.publicProfileReader = publicProfileReader;
    }

    @Transactional(readOnly = true)
    public Page<FlashcardSetSummaryResult> searchSets(FlashcardSetScope scope, String topic, String title, String sort,
            Pageable pageable) {
        UUID userId = userDirectory.requireCurrentUserId();
        Instant now = clock.instant();
        // Friends and blocks only decide what other learners' sets are visible; the catalogue and one's own shelf need
        // neither, so those two lists are not fetched for them.
        boolean community = scope == FlashcardSetScope.COMMUNITY;
        Set<UUID> friends = community ? friendshipReader.friendIdsOf(userId) : Set.of();
        Set<UUID> blocked = community ? friendshipReader.blockedEitherWay(userId) : Set.of();

        return withOwners(catalogueQuery.search(userId, friends, blocked, now, scope, topic, title, sort, pageable));
    }

    @Transactional(readOnly = true)
    public FlashcardSetDetailResult setDetail(UUID setId, Pageable pageable) {
        UUID userId = userDirectory.requireCurrentUserId();
        Instant now = clock.instant();
        FlashcardSet set = requireVisibleSet(setId, userId);

        var cardPage = cardRepo.findByFlashcardSetId(setId, pageable);
        List<Flashcard> cards = cardPage.getContent();
        Map<UUID, FlashcardReview> reviews = reviewsFor(userId, cards);

        return new FlashcardSetDetailResult(summaryOf(set, userId, cardPage.getTotalElements(), now),
                cards.stream().map(card -> resultOf(card, reviews.get(card.getId()))).toList(), cardPage.getNumber(),
                cardPage.getSize(), cardPage.getTotalElements(), cardPage.getTotalPages());
    }

    @Transactional(readOnly = true)
    public FlashcardSetSummaryResult setSummary(UUID setId) {
        UUID userId = userDirectory.requireCurrentUserId();
        return summaryOf(requireVisibleSet(setId, userId), userId, cardRepo.countByFlashcardSetId(setId),
                clock.instant());
    }

    @Transactional(readOnly = true)
    public com.englow3.flashcard.dto.result.FlashcardCatalogueInfoResult catalogueInfo() {
        UUID userId = userDirectory.requireCurrentUserId();
        return catalogueQuery.information(userId, friendshipReader.friendIdsOf(userId),
                friendshipReader.blockedEitherWay(userId), clock.instant());
    }

    /**
     * The study queue: what is due now, then unseen cards to fill the session. Due cards come first because a card the
     * learner is about to forget is worth more than a new one - that is the entire premise of spaced repetition, and
     * showing new cards first would quietly undo it.
     */
    @Transactional(readOnly = true)
    public List<FlashcardResult> studyQueue(UUID setId, int limit) {
        UUID userId = userDirectory.requireCurrentUserId();
        requireVisibleSet(setId, userId);
        Instant now = clock.instant();

        // Due cards first, then ones never seen, each asked of the database with the session's limit rather than
        // by loading the whole set: a set of four hundred cards was a quarter of a megabyte read to keep twenty.
        List<FlashcardResult> due = reviewRepo.findDueCardsInSet(userId, setId, now, Limit.of(limit)).stream()
                .map(row -> resultOf((Flashcard) row[0], (FlashcardReview) row[1])).toList();
        if (due.size() >= limit) {
            return due;
        }
        List<FlashcardResult> unseen = cardRepo.findUnseenInSet(userId, setId, Limit.of(limit - due.size())).stream()
                .map(card -> resultOf(card, null)).toList();

        return Stream.concat(due.stream(), unseen.stream()).toList();
    }

    /**
     * Records one answer. The review row is created on first sight rather than seeded for the whole catalogue when a
     * learner opens a set - a learner who browses ten sets and studies one should not leave rows behind in the other
     * nine.
     */
    @Transactional
    public FlashcardReviewResult rate(RateFlashcardCommand command) {
        UUID userId = userDirectory.requireCurrentUserId();
        Flashcard card = cardRepo.findById(command.flashcardId())
                .orElseThrow(() -> new NotFoundException("FLASHCARD_NOT_FOUND",
                        "No flashcard with id %s".formatted(command.flashcardId())));
        // The set has to be one this learner may open, not just the card to exist. Without this a guessed id puts a
        // card from someone else's draft or private set into this learner's review schedule, and the same refusal for
        // "not yours" and "not there" is what stops an id being a way to find out which ones exist.
        requireVisibleSet(card.getFlashcardSetId(), userId);
        Instant now = clock.instant();

        FlashcardReview review = reviewRepo.findByUserIdAndFlashcardId(userId, card.getId())
                .orElseGet(() -> reviewRepo.save(FlashcardReview.unseen(userId, card.getId(), now)));

        if (review.schedulesAnswer(command.rating(), now)) {
            review.applySchedule(command.rating(), FlashcardSrs.schedule(review, command.rating(), now), now);
        }

        // Logged either way: practising a card ahead of time is still time spent studying it.
        reviewLogRepo.save(FlashcardReviewLog.of(userId, card.getId(), card.getFlashcardSetId(), command.rating(),
                Math.max(0, command.timeSpentSeconds()), now));

        return FlashcardReviewResult.of(review, ExperiencePointsPolicy.FLASHCARD_REVIEW_XP);
    }

    private FlashcardSetSummaryResult summaryOf(FlashcardSet set, UUID userId, long cardCount, Instant now) {
        FlashcardSetSummaryResult summary = FlashcardSetSummaryResult.of(set, userId, cardCount,
                reviewRepo.countDueInSet(userId, set.getId(), now), reviewRepo.countMasteredInSet(userId, set.getId()),
                lastStudiedFor(userId, List.of(set.getId())).get(set.getId()));
        return set.isPersonal() ? withOwners(List.of(summary)).getFirst() : summary;
    }

    /** Owner names for a whole page in one call to the user module, never one call per set. */
    private Page<FlashcardSetSummaryResult> withOwners(Page<FlashcardSetSummaryResult> page) {
        List<FlashcardSetSummaryResult> named = withOwners(page.getContent());
        return new PageImpl<>(named, page.getPageable(), page.getTotalElements());
    }

    private List<FlashcardSetSummaryResult> withOwners(List<FlashcardSetSummaryResult> sets) {
        Set<UUID> ownerIds = sets.stream().map(FlashcardSetSummaryResult::ownerId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (ownerIds.isEmpty()) {
            return sets;
        }
        Map<UUID, PublicProfileReader.PublicProfile> profiles = publicProfileReader.profiles(ownerIds);
        return sets.stream().map(set -> {
            PublicProfileReader.PublicProfile profile = set.ownerId() == null ? null : profiles.get(set.ownerId());
            return profile == null ? set
                    : set.withOwner(new FlashcardSetSummaryResult.Owner(profile.id(), profile.displayName(),
                            profile.avatarUrl()));
        }).toList();
    }

    private Map<UUID, Instant> lastStudiedFor(UUID userId, Collection<UUID> setIds) {
        if (setIds.isEmpty()) {
            return Map.of();
        }
        return reviewLogRepo.findLastStudiedAtBySet(userId, setIds).stream()
                .collect(Collectors.toMap(row -> (UUID) row[0], row -> (Instant) row[1]));
    }

    private Map<UUID, FlashcardReview> reviewsFor(UUID userId, List<Flashcard> cards) {
        if (cards.isEmpty()) {
            return Map.of();
        }
        return reviewRepo.findByUserIdAndFlashcardIdIn(userId, cards.stream().map(Flashcard::getId).toList()).stream()
                .collect(Collectors.toMap(FlashcardReview::getFlashcardId, Function.identity()));
    }

    /**
     * The set, if {@code userId} may open it. Whether is the set's decision; the two facts it needs about people are
     * looked up here, and only for someone else's personal set - the catalogue and one's own sets need neither.
     */
    private FlashcardSet requireVisibleSet(UUID setId, UUID userId) {
        return setRepo.findById(setId).filter(set -> {
            if (!set.isPersonal() || set.isOwnedBy(userId)) {
                return set.isVisibleTo(userId, false, false);
            }
            UUID ownerId = set.getCreatedByUserId();
            boolean selectedFriend = set.getVisibility() == FlashcardSetVisibility.SELECTED_FRIENDS
                    && shareRepo.existsById(new FlashcardSetShareId(setId, userId))
                    && friendshipReader.areFriends(ownerId, userId);
            return set.isVisibleTo(userId, friendshipReader.isBlockedEitherWay(ownerId, userId), selectedFriend);
        }).orElseThrow(
                () -> new NotFoundException("FLASHCARD_SET_NOT_FOUND", "No flashcard set with id %s".formatted(setId)));
    }

    private FlashcardResult resultOf(Flashcard card, FlashcardReview review) {
        return FlashcardResult.of(card, review,
                presignedUrls.resolve(learningBucket, card.getAudioUsObjectKey(), mediaUrlTtl),
                presignedUrls.resolve(learningBucket, card.getAudioUkObjectKey(), mediaUrlTtl));
    }
}
