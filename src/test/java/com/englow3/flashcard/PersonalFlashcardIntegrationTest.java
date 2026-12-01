package com.englow3.flashcard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.flashcard.dto.command.FlashcardSetScope;
import com.englow3.flashcard.dto.command.PersonalCardCommand;
import com.englow3.flashcard.dto.command.ImportPersonalCardsCommand;
import com.englow3.flashcard.dto.command.PersonalCardDuplicatePolicy;
import com.englow3.flashcard.dto.command.RateFlashcardCommand;
import com.englow3.flashcard.dto.command.SavePersonalSetCommand;
import com.englow3.flashcard.dto.result.FlashcardSetSummaryResult;
import com.englow3.flashcard.dto.result.PersonalSetResult;
import com.englow3.flashcard.entity.FlashcardSetVisibility;
import com.englow3.flashcard.entity.ReviewRating;
import com.englow3.flashcard.service.FlashcardService;
import com.englow3.flashcard.service.PersonalFlashcardService;
import com.englow3.shared.error.NotFoundException;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;

/**
 * A learner's own set end to end against the real schema: the mapping of the new columns and the share table, a friend
 * reaching the set through the real friendship tables, an unfriending taking it away again, and deletion cascading over
 * everyone's progress.
 */
class PersonalFlashcardIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    JdbcClient jdbc;
    @Autowired
    PersonalFlashcardService personalFlashcardService;
    @Autowired
    FlashcardService flashcardService;

    private LearnerFixture fixture;
    private UUID owner;
    private UUID friend;
    private UUID stranger;

    @BeforeEach
    void setUp() {
        fixture = new LearnerFixture(jdbc);
        owner = fixture.learner("Owner");
        friend = fixture.learner("Friend");
        stranger = fixture.learner("Stranger");
        jdbc.sql("""
                insert into friendships (id, requester_id, addressee_id, status, accepted_at)
                values (:id, :a, :b, 'ACCEPTED', now())
                """).param("id", UUID.randomUUID()).param("a", owner).param("b", friend).update();
    }

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    @Test
    void aSetSharedWithAFriendIsStudiedByThemAndHiddenFromEveryoneElse() {
        SignedIn.as(jdbc, owner);
        PersonalSetResult created = personalFlashcardService.createSet(
                new SavePersonalSetCommand("Travel", null, "travel", "A2", FlashcardSetVisibility.SELECTED_FRIENDS,
                        List.of(friend), List.of(card("ticket", "vé"), card("plane", "máy bay")), null));

        assertThat(created.sharedWith()).extracting(PersonalSetResult.Person::displayName).containsExactly("Friend");
        assertThat(created.cards()).extracting(c -> c.orderNo()).containsExactly(1, 2);
        var mine = flashcardService.searchSets(FlashcardSetScope.MINE, null, null, "recent", PageRequest.of(0, 50));
        assertThat(ids(mine)).containsExactly(created.id());
        assertThat(mine.getContent().getFirst().canEdit()).isTrue();
        assertThat(flashcardService.setSummary(created.id()).canEdit()).isTrue();

        SignedIn.as(jdbc, friend);
        var shelf = flashcardService.searchSets(FlashcardSetScope.COMMUNITY, null, null, "recent",
                PageRequest.of(0, 50));
        assertThat(shelf.getContent()).filteredOn(set -> set.id().equals(created.id())).singleElement()
                .satisfies(set -> {
                    assertThat(set.owner().displayName()).isEqualTo("Owner");
                    assertThat(set.canEdit()).isFalse();
                });
        UUID firstCard = created.cards().getFirst().id();
        flashcardService.rate(new RateFlashcardCommand(firstCard, ReviewRating.GOOD, 4));

        SignedIn.as(jdbc, stranger);
        assertThatThrownBy(() -> flashcardService.setSummary(created.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> flashcardService.rate(new RateFlashcardCommand(firstCard, ReviewRating.GOOD, 4)))
                .isInstanceOf(NotFoundException.class);

        // Unfriended: the share row is still there, and grants nothing.
        jdbc.sql("delete from friendships where requester_id = :a and addressee_id = :b").param("a", owner)
                .param("b", friend).update();
        SignedIn.as(jdbc, friend);
        assertThatThrownBy(() -> flashcardService.setSummary(created.id())).isInstanceOf(NotFoundException.class);

        // Deleting takes the cards, the share and the friend's progress with it.
        SignedIn.as(jdbc, owner);
        personalFlashcardService.deleteSet(created.id());
        assertThat(count("flashcards where flashcard_set_id = :id", created.id())).isZero();
        assertThat(count("flashcard_set_shares where flashcard_set_id = :id", created.id())).isZero();
        assertThat(count("flashcard_reviews where flashcard_id = :id", firstCard)).isZero();
    }

    @Test
    void editingKeepsCardIdsAndProgressAndMovesTheVersion() {
        SignedIn.as(jdbc, owner);
        PersonalSetResult created = personalFlashcardService.createSet(new SavePersonalSetCommand("Words", null,
                "general", null, FlashcardSetVisibility.PRIVATE, List.of(), List.of(card("ticket", "vé")), null));
        UUID cardId = created.cards().getFirst().id();
        flashcardService.rate(new RateFlashcardCommand(cardId, ReviewRating.GOOD, 4));

        var revisedCard = personalFlashcardService.updateCard(created.id(), cardId, card("ticket", "tấm vé"));
        var added = personalFlashcardService.addCard(created.id(), card("gate", "cổng"));
        PersonalSetResult revised = personalFlashcardService.updateSet(created.id(),
                new SavePersonalSetCommand("Airport", "", "travel", null, FlashcardSetVisibility.SELECTED_FRIENDS,
                        List.of(friend), List.of(), created.version()));

        assertThat(revisedCard.id()).isEqualTo(cardId);
        assertThat(added.orderNo()).isEqualTo(2);
        assertThat(count("flashcard_reviews where flashcard_id = :id", cardId)).isOne();
        assertThat(revised.version()).isGreaterThan(created.version());
        assertThat(revised.sharedWith()).extracting(PersonalSetResult.Person::id).containsExactly(friend);
        assertThat(revised.cards()).extracting(c -> c.definitionVi()).containsExactly("tấm vé", "cổng");

        // Back to public: the friend list goes, the set is open to anyone not blocked.
        personalFlashcardService.updateSet(created.id(), new SavePersonalSetCommand("Airport", "", "travel", null,
                FlashcardSetVisibility.PUBLIC, List.of(), List.of(), revised.version()));
        assertThat(count("flashcard_set_shares where flashcard_set_id = :id", created.id())).isZero();
        SignedIn.as(jdbc, stranger);
        assertThat(flashcardService.setSummary(created.id()).ownerId()).isEqualTo(owner);
    }

    @Test
    void importingPreservesExistingCardsAndTheirReviewHistory() {
        SignedIn.as(jdbc, owner);
        PersonalSetResult created = personalFlashcardService.createSet(new SavePersonalSetCommand("Words", null,
                "general", null, FlashcardSetVisibility.PRIVATE, List.of(), List.of(card("café", "a\nline")), null));
        UUID existingCardId = created.cards().getFirst().id();
        flashcardService.rate(new RateFlashcardCommand(existingCardId, ReviewRating.GOOD, 4));
        long reviewsBefore = count("flashcard_reviews where flashcard_id = :id", existingCardId);
        long logsBefore = count("flashcard_review_logs where flashcard_id = :id", existingCardId);

        var result = personalFlashcardService.importCards(created.id(),
                new ImportPersonalCardsCommand(List.of(card("cafe\u0301", "a\r\nline"),
                        card("café", "a second meaning"), card("gate", "gate"), card("gate", "gate")),
                        PersonalCardDuplicatePolicy.SKIP_EXACT));
        PersonalSetResult after = personalFlashcardService.ownSet(created.id());

        assertThat(result.importedCount()).isEqualTo(2);
        assertThat(result.skippedCount()).isEqualTo(2);
        assertThat(after.cards()).extracting(c -> c.orderNo()).containsExactly(1, 2, 3);
        assertThat(after.cards()).extracting(c -> c.id()).contains(existingCardId);
        assertThat(count("flashcard_reviews where flashcard_id = :id", existingCardId)).isEqualTo(reviewsBefore);
        assertThat(count("flashcard_review_logs where flashcard_id = :id", existingCardId)).isEqualTo(logsBefore);
    }

    @Test
    void aDatabaseInvalidLaterRowRollsBackTheWholeImport() {
        SignedIn.as(jdbc, owner);
        PersonalSetResult created = personalFlashcardService.createSet(new SavePersonalSetCommand("Words", null,
                "general", null, FlashcardSetVisibility.PRIVATE, List.of(), List.of(), null));
        String tooLongLemma = "x".repeat(121);

        assertThatThrownBy(() -> personalFlashcardService.importCards(created.id(),
                new ImportPersonalCardsCommand(
                        List.of(card("valid first row", "meaning"), card(tooLongLemma, "invalid second row")),
                        PersonalCardDuplicatePolicy.KEEP))).isInstanceOf(DataIntegrityViolationException.class);

        assertThat(count("flashcards where flashcard_set_id = :id", created.id())).isZero();
    }

    @Test
    void aDifferentLearnerCannotImportIntoAnotherOwnersSet() {
        SignedIn.as(jdbc, owner);
        PersonalSetResult created = personalFlashcardService.createSet(new SavePersonalSetCommand("Words", null,
                "general", null, FlashcardSetVisibility.PRIVATE, List.of(), List.of(), null));

        SignedIn.as(jdbc, stranger);
        assertThatThrownBy(() -> personalFlashcardService.importCards(created.id(),
                new ImportPersonalCardsCommand(List.of(card("hidden", "meaning")), PersonalCardDuplicatePolicy.KEEP)))
                        .isInstanceOf(NotFoundException.class);

        assertThat(count("flashcards where flashcard_set_id = :id", created.id())).isZero();
    }

    @Test
    void concurrentSingleAndBulkAppendsAndTwoBulkAppendsGetUniqueStableOrders() throws Exception {
        SignedIn.as(jdbc, owner);
        PersonalSetResult first = personalFlashcardService.createSet(new SavePersonalSetCommand("First", null,
                "general", null, FlashcardSetVisibility.PRIVATE, List.of(), List.of(), null));
        runConcurrently(addCardTask(first.id(), card("single", "one")), importTask(first.id(), cards("bulk", 80)));
        assertOrder(first.id(), 81);

        PersonalSetResult second = personalFlashcardService.createSet(new SavePersonalSetCommand("Second", null,
                "general", null, FlashcardSetVisibility.PRIVATE, List.of(), List.of(), null));
        runConcurrently(importTask(second.id(), cards("left", 60)), importTask(second.id(), cards("right", 60)));
        assertOrder(second.id(), 120);
    }

    private static PersonalCardCommand card(String lemma, String meaning) {
        return new PersonalCardCommand(lemma, meaning, null, null, null, null, null, null);
    }

    private long count(String fromWhere, UUID id) {
        return jdbc.sql("select count(*) from " + fromWhere).param("id", id).query(Long.class).single();
    }

    private Callable<?> addCardTask(UUID setId, PersonalCardCommand card) {
        return () -> {
            SignedIn.as(jdbc, owner);
            try {
                return personalFlashcardService.addCard(setId, card);
            } finally {
                SignedIn.out();
            }
        };
    }

    private Callable<?> importTask(UUID setId, List<PersonalCardCommand> cards) {
        return () -> {
            SignedIn.as(jdbc, owner);
            try {
                return personalFlashcardService.importCards(setId,
                        new ImportPersonalCardsCommand(cards, PersonalCardDuplicatePolicy.KEEP));
            } finally {
                SignedIn.out();
            }
        };
    }

    private void runConcurrently(Callable<?>... tasks) throws Exception {
        CountDownLatch ready = new CountDownLatch(tasks.length);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(tasks.length);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (Callable<?> task : tasks) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Concurrent append start timed out");
                    }
                    return task.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private void assertOrder(UUID setId, int expectedCount) {
        SignedIn.as(jdbc, owner);
        PersonalSetResult result = personalFlashcardService.ownSet(setId);
        assertThat(result.cards()).hasSize(expectedCount).extracting(c -> c.orderNo())
                .containsExactlyElementsOf(IntStream.rangeClosed(1, expectedCount).boxed().toList());
    }

    private static List<PersonalCardCommand> cards(String prefix, int count) {
        return IntStream.range(0, count).mapToObj(i -> card(prefix + i, "meaning " + prefix + i)).toList();
    }

    private static List<UUID> ids(org.springframework.data.domain.Page<FlashcardSetSummaryResult> page) {
        return page.getContent().stream().map(FlashcardSetSummaryResult::id).toList();
    }
}
