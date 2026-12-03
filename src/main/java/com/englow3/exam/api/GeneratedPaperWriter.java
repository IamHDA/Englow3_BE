package com.englow3.exam.api;

import java.util.UUID;

/**
 * How generated content becomes papers: drafts authored by the person who asked for them, built from the same JSON the
 * admin editor saves, then sent for review like any paper. Nothing written here reaches learners until an administrator
 * approves it.
 * <p>
 * Every method names its author or target explicitly: the generation worker runs with no signed-in user.
 */
public interface GeneratedPaperWriter {

    /**
     * A draft paper from the editor's authoring JSON ({@code {version, metadata, content}}), checked exactly as a save
     * from the editor is. Returns its id.
     */
    UUID createDraft(UUID authorId, String authoringJson);

    /** Stores audio for a draft paper and returns its key. Storage only - call it outside a transaction. */
    String uploadAudio(UUID examId, byte[] mp3);

    /** Attaches uploaded audio to the Listening part with this order number, while the paper is a draft. */
    void attachListeningAudio(UUID authorId, UUID examId, int partOrderNo, String objectKey);

    /**
     * Stores the Writing Task 1 chart for a draft paper and returns its key. Storage only - call it outside a
     * transaction.
     */
    String uploadImage(UUID examId, byte[] png);

    /**
     * Attaches an uploaded chart to the question set holding the paper's Writing Task 1 question, while the paper is a
     * draft. Fails when the paper has no such question set.
     */
    void attachTask1Chart(UUID authorId, UUID examId, String objectKey);

    void submitForReview(UUID examId);
}
