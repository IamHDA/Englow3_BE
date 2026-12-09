package com.englow3.authoringdraft.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.authoringdraft.dto.result.AuthoringDraftSummaryResult;
import com.englow3.authoringdraft.service.AuthoringDraftService;
import com.englow3.shared.error.ConflictException;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * V134 and the code that leans on it, against real PostgreSQL: the unique indexes that say "one draft per author and
 * content" (a null content id needs an index of its own), the checks, the null-safe queries, and the two tabs that race
 * to create or overwrite the same draft.
 */
class AuthoringDraftIntegrationTest extends PostgresIntegrationTest {

    private static final int ROUNDS = 5;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private AuthoringDraftService service;

    @Autowired
    private ObjectMapper mapper;

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    private void insert(String type, String contentId, UUID author, String document, long version) {
        jdbc.sql("""
                insert into authoring_drafts (id, content_type, content_id, author_user_id, document, version, saved_at)
                values (:id, :type, cast(:content as uuid), :author, cast(:document as jsonb), :version, now())
                """).param("id", UUID.randomUUID()).param("type", type).param("content", contentId)
                .param("author", author).param("document", document).param("version", version).update();
    }

    private JsonNode document(String json) {
        return mapper.readTree(json);
    }

    private int count(String where, Object... params) {
        var statement = jdbc.sql("select count(*) from authoring_drafts where " + where);
        for (int i = 0; i < params.length; i++) {
            statement = statement.param(params[i]);
        }
        return statement.query(Integer.class).single();
    }

    @Nested
    class Migration {

        @Test
        void aSecondDraftOfTheSameSavedContentByTheSameAuthorIsRefused() {
            UUID author = UUID.randomUUID();
            String content = UUID.randomUUID().toString();
            insert("EXAM", content, author, "{}", 0);

            assertThatThrownBy(() -> insert("EXAM", content, author, "{}", 0))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("uq_authoring_draft_content");
        }

        @Test
        void aSecondDraftOfNewContentOfTheSameTypeByTheSameAuthorIsRefused() {
            UUID author = UUID.randomUUID();
            insert("EXAM", null, author, "{}", 0);

            assertThatThrownBy(() -> insert("EXAM", null, author, "{}", 0))
                    .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("uq_authoring_draft_new");
        }

        @Test
        void draftsThatDifferInAuthorTypeOrSavedVersusNewAreAllowed() {
            UUID author = UUID.randomUUID();
            String content = UUID.randomUUID().toString();
            insert("EXAM", null, author, "{}", 0);
            insert("FLASHCARD_SET", null, author, "{}", 0);
            insert("EXAM", null, UUID.randomUUID(), "{}", 0);
            insert("EXAM", content, author, "{}", 0);
            insert("EXAM", content, UUID.randomUUID(), "{}", 0);
            insert("DICTATION_LESSON", content, author, "{}", 0);

            assertThat(count("content_id = cast(? as uuid)", content)).isEqualTo(3);
            assertThat(count("author_user_id = ?", author)).isEqualTo(4);
        }

        @Test
        void aContentTypeOutsideTheThreeKindsIsRefused() {
            assertThatThrownBy(() -> insert("QUIZ", null, UUID.randomUUID(), "{}", 0))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        void aDocumentThatIsNotAnObjectIsRefused() {
            assertThatThrownBy(() -> insert("EXAM", null, UUID.randomUUID(), "[1]", 0))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> insert("EXAM", null, UUID.randomUUID(), "\"text\"", 0))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        void aNegativeVersionIsRefused() {
            assertThatThrownBy(() -> insert("EXAM", null, UUID.randomUUID(), "{}", -1))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }
    }

    @Nested
    class Service {

        private final LearnerFixture fixture = new LearnerFixture(jdbc);

        private UUID signedInStaff() {
            UUID staff = fixture.staff("Author");
            SignedIn.as(jdbc, staff, "STAFF");
            return staff;
        }

        @Test
        void savesReadsAndOverwritesADraftThroughTheJsonbColumn() {
            signedInStaff();
            UUID content = UUID.randomUUID();

            var first = service.save(DraftContentType.EXAM, content, null, document("{\"title\":\"A\"}"));
            var second = service.save(DraftContentType.EXAM, content, first.version(),
                    document("{\"title\":\"B\",\"items\":[1,2]}"));

            assertThat(first.version()).isZero();
            assertThat(second.version()).isEqualTo(1);
            assertThat(service.find(DraftContentType.EXAM, content)).get().satisfies(found -> {
                assertThat(found.version()).isEqualTo(1);
                assertThat(found.document()).isEqualTo(document("{\"title\":\"B\",\"items\":[1,2]}"));
            });
        }

        @Test
        void aStaleVersionIsToldTheDraftChangedAndKeepsTheNewerDocument() {
            signedInStaff();
            UUID content = UUID.randomUUID();
            service.save(DraftContentType.EXAM, content, null, document("{\"title\":\"A\"}"));
            service.save(DraftContentType.EXAM, content, 0L, document("{\"title\":\"B\"}"));

            assertThatThrownBy(() -> service.save(DraftContentType.EXAM, content, 0L, document("{\"title\":\"C\"}")))
                    .isInstanceOfSatisfying(ConflictException.class,
                            e -> assertThat(e.getCode()).isEqualTo("CONTENT_CHANGED"));
            assertThat(service.find(DraftContentType.EXAM, content)).get()
                    .satisfies(found -> assertThat(found.document()).isEqualTo(document("{\"title\":\"B\"}")));
        }

        @Test
        void newContentHasItsOwnDraftPerTypeAndIsNotTheSavedContents() {
            signedInStaff();
            UUID content = UUID.randomUUID();
            service.save(DraftContentType.EXAM, null, null, document("{\"title\":\"new\"}"));
            service.save(DraftContentType.EXAM, content, null, document("{\"title\":\"saved\"}"));
            service.save(DraftContentType.FLASHCARD_SET, null, null, document("{\"title\":\"cards\"}"));

            assertThat(service.find(DraftContentType.EXAM, null)).get()
                    .satisfies(found -> assertThat(found.document()).isEqualTo(document("{\"title\":\"new\"}")));
            assertThat(service.find(DraftContentType.EXAM, content)).get()
                    .satisfies(found -> assertThat(found.document()).isEqualTo(document("{\"title\":\"saved\"}")));
            assertThat(service.find(DraftContentType.DICTATION_LESSON, null)).isEmpty();
        }

        @Test
        void draftsOfOtherAuthorsAreInvisibleAndDoNotClash() {
            UUID content = UUID.randomUUID();
            signedInStaff();
            service.save(DraftContentType.EXAM, content, null, document("{\"title\":\"mine\"}"));

            signedInStaff();

            assertThat(service.find(DraftContentType.EXAM, content)).isEmpty();
            assertThat(service.listMine()).isEmpty();
            assertThat(service.save(DraftContentType.EXAM, content, null, document("{\"title\":\"theirs\"}")).version())
                    .isZero();
        }

        @Test
        void listsTheCallersDraftsNewestFirstIncludingNewContentAsNull() {
            signedInStaff();
            UUID content = UUID.randomUUID();
            service.save(DraftContentType.EXAM, content, null, document("{}"));
            service.save(DraftContentType.FLASHCARD_SET, null, null, document("{}"));

            List<AuthoringDraftSummaryResult> mine = service.listMine();

            assertThat(mine).extracting(AuthoringDraftSummaryResult::type, AuthoringDraftSummaryResult::contentId)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple(DraftContentType.FLASHCARD_SET, null),
                            org.assertj.core.groups.Tuple.tuple(DraftContentType.EXAM, content));
        }

        @Test
        void discardDropsOnlyTheNamedUsersDraftAndANullContentIdOnlyTheNewOne() {
            UUID mine = signedInStaff();
            UUID content = UUID.randomUUID();
            service.save(DraftContentType.EXAM, null, null, document("{}"));
            service.save(DraftContentType.EXAM, content, null, document("{}"));
            UUID other = signedInStaff();
            service.save(DraftContentType.EXAM, null, null, document("{}"));

            service.discard(DraftContentType.EXAM, null, mine);

            assertThat(count("author_user_id = ? and content_id is null", mine)).isZero();
            assertThat(count("author_user_id = ? and content_id = ?", mine, content)).isEqualTo(1);
            assertThat(count("author_user_id = ? and content_id is null", other)).isEqualTo(1);

            service.discard(DraftContentType.EXAM, content, mine);

            assertThat(count("author_user_id = ?", mine)).isZero();
        }

        @Test
        void discardAllDropsEveryAuthorsDraftOfThatContentOnly() {
            UUID content = UUID.randomUUID();
            UUID first = signedInStaff();
            service.save(DraftContentType.EXAM, content, null, document("{}"));
            service.save(DraftContentType.EXAM, null, null, document("{}"));
            UUID second = signedInStaff();
            service.save(DraftContentType.EXAM, content, null, document("{}"));
            service.save(DraftContentType.FLASHCARD_SET, content, null, document("{}"));

            service.discardAll(DraftContentType.EXAM, content);

            assertThat(count("content_id = ? and content_type = 'EXAM'", content)).isZero();
            assertThat(count("content_id = ? and content_type = 'FLASHCARD_SET'", content)).isEqualTo(1);
            assertThat(count("author_user_id = ? and content_id is null", first)).isEqualTo(1);
            assertThat(count("author_user_id = ?", second)).isEqualTo(1);
        }

        @Test
        void removesOnlyDraftsOlderThanTheRetention() {
            UUID author = UUID.randomUUID();
            insert("EXAM", UUID.randomUUID().toString(), author, "{}", 0);
            insert("EXAM", UUID.randomUUID().toString(), author, "{}", 0);
            insert("FLASHCARD_SET", null, author, "{}", 0);
            jdbc.sql("""
                    update authoring_drafts set saved_at = now() - interval '31 days'
                     where author_user_id = :author and content_type = 'FLASHCARD_SET'
                    """).param("author", author).update();
            jdbc.sql(
                    """
                            update authoring_drafts set saved_at = now() - interval '29 days'
                             where id = (select id from authoring_drafts where author_user_id = :author and content_id is not null
                                          limit 1)
                            """)
                    .param("author", author).update();

            service.removeStale();

            assertThat(count("author_user_id = ?", author)).isEqualTo(2);
            assertThat(count("author_user_id = ? and content_type = 'FLASHCARD_SET'", author)).isZero();
        }

        /** Both tabs see no draft and insert; the unique index lets one in and the other must read as a conflict. */
        @Test
        void ofTwoTabsStartingTheSameDraftAtOnceOneWinsAndTheOtherIsToldItChanged() throws Exception {
            UUID author = fixture.staff("Author");
            ExecutorService tabs = Executors.newFixedThreadPool(2);
            try {
                for (int round = 0; round < ROUNDS; round++) {
                    UUID content = round % 2 == 0 ? null : UUID.randomUUID();
                    DraftContentType type = round % 2 == 0 ? DraftContentType.values()[round / 2]
                            : DraftContentType.EXAM;
                    CyclicBarrier together = new CyclicBarrier(2);

                    List<Object> outcomes = race(tabs,
                            () -> savedInTab(author, together, type, content, null, "{\"tab\":1}"),
                            () -> savedInTab(author, together, type, content, null, "{\"tab\":2}"));

                    assertThat(outcomes.stream().filter(Throwable.class::isInstance)).hasSize(1)
                            .allSatisfy(failure -> assertThat(failure).isInstanceOfSatisfying(ConflictException.class,
                                    e -> assertThat(e.getCode()).isEqualTo("CONTENT_CHANGED")));
                    SignedIn.as(jdbc, author, "STAFF");
                    assertThat(service.find(type, content)).isPresent();
                }
            } finally {
                tabs.shutdownNow();
            }
        }

        /** Both tabs read version 0 and write; the loser's update matches no row and must not surface as a 500. */
        @Test
        void ofTwoTabsOverwritingTheSameVersionAtOnceOneWinsAndTheOtherFailsAsAStaleWrite() throws Exception {
            UUID author = fixture.staff("Author");
            ExecutorService tabs = Executors.newFixedThreadPool(2);
            try {
                for (int round = 0; round < ROUNDS; round++) {
                    UUID content = UUID.randomUUID();
                    SignedIn.as(jdbc, author, "STAFF");
                    service.save(DraftContentType.EXAM, content, null, document("{}"));
                    CyclicBarrier together = new CyclicBarrier(2);

                    List<Object> outcomes = race(tabs,
                            () -> savedInTab(author, together, DraftContentType.EXAM, content, 0L, "{\"tab\":1}"),
                            () -> savedInTab(author, together, DraftContentType.EXAM, content, 0L, "{\"tab\":2}"));

                    // The stale write is an OptimisticLockingFailureException, which GlobalExceptionHandler answers as
                    // CONTENT_CHANGED; when the other tab had already committed it is the entity's ConflictException.
                    assertThat(outcomes.stream().filter(Throwable.class::isInstance)).hasSize(1)
                            .allSatisfy(failure -> assertThat(failure).isInstanceOfAny(ConflictException.class,
                                    OptimisticLockingFailureException.class));
                    assertThat(count("content_id = ? and version = 1", content)).isEqualTo(1);
                }
            } finally {
                tabs.shutdownNow();
            }
        }

        private List<Object> race(ExecutorService tabs, Callable<Object> first, Callable<Object> second)
                throws Exception {
            Future<Object> one = tabs.submit(first);
            Future<Object> two = tabs.submit(second);
            return new ArrayList<>(List.of(one.get(), two.get()));
        }

        private Object savedInTab(UUID author, CyclicBarrier together, DraftContentType type, UUID content,
                Long version, String json) throws Exception {
            SignedIn.as(jdbc, author, "STAFF");
            try {
                together.await();
                return service.save(type, content, version, document(json));
            } catch (RuntimeException failure) {
                return failure;
            } finally {
                SignedIn.out();
            }
        }
    }
}
