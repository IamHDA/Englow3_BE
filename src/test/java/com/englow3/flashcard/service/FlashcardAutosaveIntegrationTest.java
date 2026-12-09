package com.englow3.flashcard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.authoringdraft.api.DraftContentType;
import com.englow3.authoringdraft.service.AuthoringDraftService;
import com.englow3.flashcard.dto.command.CreateFlashcardSetCommand;
import com.englow3.flashcard.dto.command.SaveAuthoringCommand;
import com.englow3.shared.error.ConflictException;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.support.SignedIn;

import tools.jackson.databind.ObjectMapper;

/**
 * "Save draft" and the autosave it makes obsolete, against real PostgreSQL. The autosave goes in the same transaction
 * as the save: it disappears only if the save commits, and a save that fails leaves it for the author to retry from.
 */
class FlashcardAutosaveIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private AdminFlashcardService service;

    @Autowired
    private AuthoringDraftService drafts;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcClient jdbc;

    private LearnerFixture fixture;
    private UUID author;
    private UUID setId;

    @BeforeEach
    void setUp() {
        fixture = new LearnerFixture(jdbc);
        author = fixture.staff("Author");
        setId = fixture.draftFlashcardSet("Before the save", author);
        SignedIn.as(jdbc, author, "STAFF");
    }

    @AfterEach
    void signOut() {
        SignedIn.out();
    }

    @Test
    void savingASetDropsTheCallersAutosaveOfItAndNobodyElses() {
        autosave(setId);
        autosave(null);
        UUID colleague = fixture.staff("Colleague");
        SignedIn.as(jdbc, colleague, "STAFF");
        autosave(setId);
        SignedIn.as(jdbc, author, "STAFF");

        service.saveAuthoring(saveAt(0L));

        assertThat(autosavesOf(author, setId)).isZero();
        assertThat(newSetAutosavesOf(author)).isEqualTo(1);
        assertThat(autosavesOf(colleague, setId)).isEqualTo(1);
    }

    /** The editor autosaved the new set under "new"; the id it is given by the save is not the draft's key. */
    @Test
    void creatingASetDropsTheCallersNewSetAutosaveNotTheOneOfAnotherSet() {
        autosave(null);
        autosave(setId);

        service.saveAuthoring(new SaveAuthoringCommand(null, null, metadata("A new set"), List.of()));

        assertThat(newSetAutosavesOf(author)).isZero();
        assertThat(autosavesOf(author, setId)).isEqualTo(1);
    }

    @Test
    void aSaveRefusedForAStaleVersionLeavesTheAutosaveAsItWas() {
        autosave(setId);

        assertThatThrownBy(() -> service.saveAuthoring(saveAt(7L))).isInstanceOfSatisfying(ConflictException.class,
                e -> assertThat(e.getCode()).isEqualTo("CONTENT_CHANGED"));

        assertThat(autosavesOf(author, setId)).isEqualTo(1);
        assertThat(setName()).isEqualTo("Before the save");
    }

    /** The drop joins the caller's transaction, so whatever fails after it takes it back along with the content. */
    @Test
    void aFailureAfterTheDropRollsTheAutosaveBackWithTheSave() {
        autosave(setId);

        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            service.saveAuthoring(saveAt(0L));
            throw new IllegalStateException("the commit never happens");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(autosavesOf(author, setId)).isEqualTo(1);
        assertThat(setName()).isEqualTo("Before the save");
    }

    private void autosave(UUID contentId) {
        drafts.save(DraftContentType.FLASHCARD_SET, contentId, null, mapper.readTree("{\"name\":\"typed\"}"));
    }

    private SaveAuthoringCommand saveAt(long version) {
        return new SaveAuthoringCommand(setId, version, metadata("After the save"), List.of());
    }

    private CreateFlashcardSetCommand metadata(String name) {
        return new CreateFlashcardSetCommand("slug-" + UUID.randomUUID(), name, "", "general", "B1");
    }

    private int autosavesOf(UUID user, UUID contentId) {
        return jdbc.sql("select count(*) from authoring_drafts where author_user_id = :user and content_id = :content")
                .param("user", user).param("content", contentId).query(Integer.class).single();
    }

    private int newSetAutosavesOf(UUID user) {
        return jdbc.sql("""
                select count(*) from authoring_drafts
                 where author_user_id = :user and content_type = 'FLASHCARD_SET' and content_id is null
                """).param("user", user).query(Integer.class).single();
    }

    private String setName() {
        return jdbc.sql("select name from flashcard_sets where id = :id").param("id", setId).query(String.class)
                .single();
    }
}
