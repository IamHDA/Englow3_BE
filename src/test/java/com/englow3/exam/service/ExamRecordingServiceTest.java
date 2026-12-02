package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import com.englow3.exam.dto.result.RecordingTicketResult;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.TargetLevel;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.service.impl.ExamRecordingServiceImpl;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.DomainException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.shared.storage.ObjectStorageClient.StoredObjectMetadata;
import com.englow3.user.api.UserDirectory;

import software.amazon.awssdk.services.s3.model.S3Exception;

class ExamRecordingServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T10:00:00Z"), ZoneOffset.UTC);
    private static final Instant NOW = CLOCK.instant();
    private static final String BUCKET = "speaking";
    private static final Duration TTL = Duration.ofMinutes(15);
    private static final int SECTION_SECONDS = 1800;
    private static final long RECORDING_BYTES = 44 + 5 * 32_000;

    private final ExamAttemptRepository attemptRepo = mock(ExamAttemptRepository.class);
    private final AttemptSectionResultRepository sectionResultRepo = mock(AttemptSectionResultRepository.class);
    private final ExamGradingQuery gradingQuery = mock(ExamGradingQuery.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final ObjectStorageClient storage = mock(ObjectStorageClient.class);
    private final ExamRecordingService service = new ExamRecordingServiceImpl(attemptRepo, sectionResultRepo,
            gradingQuery, userDirectory, storage, CLOCK, BUCKET, TTL);

    private final UUID userId = UUID.randomUUID();
    private final List<AttemptSectionResult> sections = new ArrayList<>();
    private ExamAttempt attempt;
    private GradingQuestion spoken;

    @BeforeEach
    void aLearnerWithASpeakingSectionToSit() throws Exception {
        when(userDirectory.requireCurrentUserId()).thenReturn(userId);
        Exam exam = Exam.draft("Paper", "Four skills", ExamType.MOCK, null, null, TargetLevel.B2, 10_800,
                new BigDecimal("10"), null, UUID.randomUUID());
        exam.allowSittingsOver(7 * 24 * 3600);
        attempt = ExamAttempt.start(exam, userId, 2, NOW);
        sections.add(AttemptSectionResult.notStarted(attempt.getId(), SectionType.LISTENING, BigDecimal.TEN, 1));
        sections.add(AttemptSectionResult.notStarted(attempt.getId(), SectionType.SPEAKING, BigDecimal.TEN, 1));
        spoken = question(SectionType.SPEAKING, QuestionType.SPOKEN_RESPONSE, ResponseTaskType.PART_1);
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(sectionResultRepo.findByExamAttemptId(attempt.getId())).thenReturn(sections);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question(SectionType.LISTENING, QuestionType.SINGLE_CHOICE),
                spoken, question(SectionType.WRITING, QuestionType.WRITTEN_RESPONSE)));
        when(storage.presignPut(anyString(), anyString(), anyString(), anyLong(), any()))
                .thenReturn(URI.create("https://storage.example/put").toURL());
    }

    private static GradingQuestion question(SectionType sectionType, QuestionType type) {
        return question(sectionType, type, null);
    }

    private static GradingQuestion question(SectionType sectionType, QuestionType type, ResponseTaskType taskType) {
        return new GradingQuestion(UUID.randomUUID(), type, BigDecimal.ONE, null, List.of(), UUID.randomUUID(),
                sectionType, List.of(), null, null, null, taskType);
    }

    private void speakingOpened() {
        attempt.openSection(speakingSection(), SECTION_SECONDS, NOW.minusSeconds(60));
    }

    private AttemptSectionResult speakingSection() {
        return sections.stream().filter(section -> section.getSectionType() == SectionType.SPEAKING).findFirst()
                .orElseThrow();
    }

    private RecordingTicketResult ticket(long contentLength) {
        return service.issueTicket(attempt.getId(), spoken.id(), contentLength);
    }

    private void assertRefused(ThrowingCallable call, Class<? extends DomainException> type, String code) {
        assertThatThrownBy(call).isInstanceOf(type).extracting(e -> ((DomainException) e).getCode()).isEqualTo(code);
    }

    private void assertNoTicket(ThrowingCallable call, Class<? extends DomainException> type, String code) {
        assertRefused(call, type, code);
        verify(storage, never()).presignPut(anyString(), anyString(), anyString(), anyLong(), any());
    }

    @Test
    void theTicketStopsWorkingWhenTheSectionsClockDoes() {
        attempt.openSection(speakingSection(), SECTION_SECONDS, NOW.minusSeconds(SECTION_SECONDS - 120));

        RecordingTicketResult result = ticket(RECORDING_BYTES);

        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(120));
        verify(storage).presignPut(eq(BUCKET), eq(uploadKey(spoken)), eq("audio/wav"), eq(RECORDING_BYTES),
                eq(Duration.ofSeconds(120)));
    }

    @Test
    void signsAnUploadOfTheDeclaredTypeAndSizeForTheConfiguredLifetime() {
        speakingOpened();

        RecordingTicketResult result = ticket(RECORDING_BYTES);

        assertThat(result.uploadUrl()).isEqualTo("https://storage.example/put");
        assertThat(result.uploadId()).isEqualTo(spoken.id());
        assertThat(result.contentType()).isEqualTo("audio/wav");
        assertThat(result.contentLength()).isEqualTo(RECORDING_BYTES);
        assertThat(result.expiresAt()).isEqualTo(NOW.plus(TTL));
        verify(storage).presignPut(eq(BUCKET), eq(uploadKey(spoken)), eq("audio/wav"), eq(RECORDING_BYTES), eq(TTL));
    }

    @ParameterizedTest
    @CsvSource({ "PART_1,180", "PART_2,120", "PART_3,180" })
    void theMaximumDurationFollowsTheQuestionsTaskType(ResponseTaskType taskType, int seconds) {
        speakingOpened();
        GradingQuestion part = question(SectionType.SPEAKING, QuestionType.SPOKEN_RESPONSE, taskType);
        when(gradingQuery.load(attempt)).thenReturn(List.of(part));

        assertThat(service.issueTicket(attempt.getId(), part.id(), RECORDING_BYTES).maximumSeconds())
                .isEqualTo(seconds);
    }

    @Test
    void aSecondTicketForTheSameQuestionSignsTheSameKeyAndAnotherQuestionAnother() {
        speakingOpened();
        GradingQuestion other = question(SectionType.SPEAKING, QuestionType.SPOKEN_RESPONSE);
        when(gradingQuery.load(attempt)).thenReturn(List.of(spoken, other));

        ticket(RECORDING_BYTES);
        ticket(RECORDING_BYTES + 1);
        service.issueTicket(attempt.getId(), other.id(), RECORDING_BYTES);

        var keys = ArgumentCaptor.forClass(String.class);
        verify(storage, times(3)).presignPut(eq(BUCKET), keys.capture(), anyString(), anyLong(), any());
        assertThat(keys.getAllValues().get(0)).isEqualTo(uploadKey(spoken)).isEqualTo(keys.getAllValues().get(1));
        assertThat(keys.getAllValues().get(2)).isEqualTo(uploadKey(other)).isNotEqualTo(uploadKey(spoken));
    }

    @Test
    void hidesAnAttemptOwnedByAnotherLearner() {
        speakingOpened();
        when(userDirectory.requireCurrentUserId()).thenReturn(UUID.randomUUID());

        assertNoTicket(() -> ticket(RECORDING_BYTES), NotFoundException.class, "ATTEMPT_NOT_FOUND");
    }

    @Test
    void refusesAnAttemptThatDoesNotExist() {
        assertNoTicket(() -> service.issueTicket(UUID.randomUUID(), spoken.id(), RECORDING_BYTES),
                NotFoundException.class, "ATTEMPT_NOT_FOUND");
    }

    @Test
    void refusesATicketOnceTheAttemptIsOver() {
        speakingOpened();
        attempt.score(new BigDecimal("8"), 8, NOW);

        assertNoTicket(() -> ticket(RECORDING_BYTES), ConflictException.class, "ATTEMPT_NOT_OPEN");
    }

    @Test
    void refusesATicketForASectionNobodyOpened() {
        assertNoTicket(() -> ticket(RECORDING_BYTES), ConflictException.class, "SECTION_NOT_OPEN");
    }

    @Test
    void refusesATicketOnceTheSectionsClockHasRunOut() {
        attempt.openSection(speakingSection(), SECTION_SECONDS, NOW.minusSeconds(SECTION_SECONDS));

        assertNoTicket(() -> ticket(RECORDING_BYTES), ConflictException.class, "SECTION_TIME_UP");
    }

    @Test
    void refusesATicketForAnAttemptThatHasNoSectionStateForTheQuestion() {
        sections.clear();

        assertNoTicket(() -> ticket(RECORDING_BYTES), NotFoundException.class, "SECTION_NOT_FOUND");
    }

    @Test
    void refusesATicketForAQuestionThatIsNotAnswerableByRecording() {
        speakingOpened();
        GradingQuestion written = question(SectionType.SPEAKING, QuestionType.WRITTEN_RESPONSE);
        when(gradingQuery.load(attempt)).thenReturn(List.of(written));

        assertNoTicket(() -> service.issueTicket(attempt.getId(), written.id(), RECORDING_BYTES),
                BadRequestException.class, "QUESTION_NOT_SPOKEN");
    }

    /**
     * A practice of one Speaking part: its section is on the practice's own clock, and only its part's questions count.
     */
    private ExamAttempt speakingPractice(Integer limitSeconds) {
        Exam exam = Exam.draft("Paper", "Four skills", ExamType.MOCK, null, null, TargetLevel.B2, 10_800,
                new BigDecimal("10"), null, UUID.randomUUID());
        ExamAttempt practice = ExamAttempt.startSectionedPractice(exam, userId, java.util.Set.of(UUID.randomUUID()), 1,
                BigDecimal.TEN, limitSeconds, NOW.minusSeconds(60));
        sections.clear();
        sections.add(AttemptSectionResult.notStarted(practice.getId(), SectionType.SPEAKING, BigDecimal.TEN, 1));
        when(attemptRepo.findById(practice.getId())).thenReturn(Optional.of(practice));
        when(sectionResultRepo.findByExamAttemptId(practice.getId())).thenReturn(sections);
        practice.openSection(speakingSection(), SECTION_SECONDS, NOW.minusSeconds(60));
        return practice;
    }

    @Test
    void issuesATicketForAQuestionOfAChosenPartOfAPracticeOnTheTimeThePracticeHasLeft() {
        ExamAttempt practice = speakingPractice(300);
        when(gradingQuery.load(practice)).thenReturn(List.of(spoken));

        RecordingTicketResult result = service.issueTicket(practice.getId(), spoken.id(), RECORDING_BYTES);

        // The practice ends 240 seconds from now, well inside the section's own clock.
        assertThat(result.expiresAt()).isEqualTo(NOW.plusSeconds(240));
        verify(storage).presignPut(eq(BUCKET),
                eq("exam-recordings/%s/%s/upload.wav".formatted(practice.getId(), spoken.id())), eq("audio/wav"),
                eq(RECORDING_BYTES), eq(Duration.ofSeconds(240)));
        verify(gradingQuery, never()).load(any(java.util.UUID.class));
    }

    @Test
    void refusesATicketForAQuestionOfAPartThePracticeDidNotChoose() {
        ExamAttempt practice = speakingPractice(null);
        GradingQuestion chosen = question(SectionType.SPEAKING, QuestionType.SPOKEN_RESPONSE);
        GradingQuestion notChosen = question(SectionType.SPEAKING, QuestionType.SPOKEN_RESPONSE);
        when(gradingQuery.load(practice)).thenReturn(List.of(chosen));

        assertNoTicket(() -> service.issueTicket(practice.getId(), notChosen.id(), RECORDING_BYTES),
                BadRequestException.class, "QUESTION_NOT_IN_EXAM");
    }

    @Test
    void refusesATicketForAQuestionOfAnotherPaper() {
        speakingOpened();

        assertNoTicket(() -> service.issueTicket(attempt.getId(), UUID.randomUUID(), RECORDING_BYTES),
                BadRequestException.class, "QUESTION_NOT_IN_EXAM");
    }

    @ParameterizedTest
    @ValueSource(longs = { Long.MIN_VALUE, -1, 0, 44, 32_043, 10_485_761, Long.MAX_VALUE })
    void refusesARecordingOutsideTheSizeLimits(long contentLength) {
        speakingOpened();

        assertNoTicket(() -> ticket(contentLength), BadRequestException.class, "RECORDING_INVALID");
    }

    @ParameterizedTest
    @ValueSource(longs = { 32_044, 10_485_760 })
    void acceptsARecordingAtEitherLimit(long contentLength) {
        speakingOpened();

        assertThat(ticket(contentLength).uploadUrl()).isNotNull();
    }

    // --- sealing from the screen

    private void seal() {
        service.seal(attempt.getId(), spoken.id());
    }

    @Test
    void sealsAValidUploadUnderAKeyNoTicketSignsAndRemovesTheUpload() {
        speakingOpened();
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav(5));

        seal();

        verify(storage).copy(BUCKET, uploadKey(spoken), sealedKey(spoken));
        verify(storage).delete(BUCKET, uploadKey(spoken));
        verify(storage, never()).delete(BUCKET, sealedKey(spoken));
    }

    @Test
    void sealingAgainOnceSealedChangesNothingAndNeedsNoOpenSection() {
        speakingOpened();
        when(storage.metadata(BUCKET, uploadKey(spoken)))
                .thenReturn(new StoredObjectMetadata(RECORDING_BYTES, "audio/wav")).thenThrow(notFound());
        when(storage.metadata(BUCKET, sealedKey(spoken)))
                .thenReturn(new StoredObjectMetadata(RECORDING_BYTES, "audio/wav"));
        sealedCopyIs(wav(5));

        seal();
        // The section is handed in meanwhile: the repeat still answers, because there is nothing left to seal.
        attempt.submitSection(speakingSection(), NOW);
        seal();

        verify(storage, times(1)).copy(anyString(), anyString(), anyString());
    }

    @Test
    void aNewUploadAfterASealIsSealedOverItBecauseTheLatestRecordingWins() {
        speakingOpened();
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav(5));

        seal();
        seal();

        verify(storage, times(2)).copy(BUCKET, uploadKey(spoken), sealedKey(spoken));
    }

    @Test
    void nothingUploadedAndNothingSealedIsRecordingNotFound() {
        speakingOpened();
        when(storage.metadata(eq(BUCKET), anyString())).thenThrow(notFound());

        assertRefused(this::seal, NotFoundException.class, "RECORDING_NOT_FOUND");
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @Test
    void anIdThatIsNoSpokenQuestionOfTheAttemptIsRecordingNotFound() {
        speakingOpened();
        GradingQuestion written = question(SectionType.WRITING, QuestionType.WRITTEN_RESPONSE);
        when(gradingQuery.load(attempt)).thenReturn(List.of(spoken, written));

        assertRefused(() -> service.seal(attempt.getId(), written.id()), NotFoundException.class,
                "RECORDING_NOT_FOUND");
        assertRefused(() -> service.seal(attempt.getId(), UUID.randomUUID()), NotFoundException.class,
                "RECORDING_NOT_FOUND");
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @Test
    void hidesAnotherLearnersAttemptWhenSealing() {
        speakingOpened();
        when(userDirectory.requireCurrentUserId()).thenReturn(UUID.randomUUID());

        assertRefused(this::seal, NotFoundException.class, "ATTEMPT_NOT_FOUND");
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @Test
    void doesNotSealAnUploadOnceTheSectionIsNoLongerOpen() {
        uploaded("audio/wav", RECORDING_BYTES);

        assertRefused(this::seal, ConflictException.class, "SECTION_NOT_OPEN");
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @Test
    void doesNotSealAnUploadOnceTheSectionsClockHasRunOut() {
        attempt.openSection(speakingSection(), SECTION_SECONDS, NOW.minusSeconds(SECTION_SECONDS));
        uploaded("audio/wav", RECORDING_BYTES);

        assertRefused(this::seal, ConflictException.class, "SECTION_TIME_UP");
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = { "audio/mpeg", "application/octet-stream" })
    void refusesToSealAnUploadOfTheWrongType(String contentType) {
        speakingOpened();
        uploaded(contentType, RECORDING_BYTES);

        assertInvalidAndNothingSealed(this::seal);
    }

    @ParameterizedTest
    @ValueSource(longs = { 44, 32_043, 10_485_761 })
    void refusesToSealAnUploadOutsideTheSizeLimits(long contentLength) {
        speakingOpened();
        uploaded("audio/wav", contentLength);

        assertInvalidAndNothingSealed(this::seal);
    }

    private static byte[] changed(int seconds, Consumer<ByteBuffer> change) {
        byte[] bytes = wav(seconds);
        change.accept(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN));
        return bytes;
    }

    @Test
    void refusesToSealAFileThatIsNotAPcmWavAndDiscardsTheCopyButKeepsTheUpload() {
        speakingOpened();
        uploaded("audio/wav", RECORDING_BYTES);
        // Right size, RIFF/WAVE tags, but 44.1 kHz.
        sealedCopyIs(changed(5, b -> b.putInt(24, 44_100)));

        assertRefused(this::seal, BadRequestException.class, "RECORDING_INVALID");
        verify(storage).delete(BUCKET, sealedKey(spoken));
        verify(storage, never()).delete(BUCKET, uploadKey(spoken));
    }

    @Test
    void refusesToSealRandomBytesOfTheRightSize() {
        speakingOpened();
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(new byte[(int) RECORDING_BYTES]);

        assertRefused(this::seal, BadRequestException.class, "RECORDING_INVALID");
        verify(storage).delete(BUCKET, sealedKey(spoken));
    }

    @Test
    void refusesToSealARecordingLongerThanItsQuestionsLimitButAcceptsItForALongerOne() {
        speakingOpened();
        GradingQuestion partTwo = question(SectionType.SPEAKING, QuestionType.SPOKEN_RESPONSE, ResponseTaskType.PART_2);
        when(gradingQuery.load(attempt)).thenReturn(List.of(spoken, partTwo));
        long length = 44 + 150L * 32_000;
        when(storage.metadata(BUCKET, uploadKey(partTwo))).thenReturn(new StoredObjectMetadata(length, "audio/wav"));
        when(storage.metadata(BUCKET, uploadKey(spoken))).thenReturn(new StoredObjectMetadata(length, "audio/wav"));
        when(storage.download(BUCKET, sealedKey(partTwo))).thenReturn(wav(150));
        when(storage.download(BUCKET, sealedKey(spoken))).thenReturn(wav(150));

        assertRefused(() -> service.seal(attempt.getId(), partTwo.id()), BadRequestException.class,
                "RECORDING_INVALID");
        service.seal(attempt.getId(), spoken.id());

        verify(storage).delete(BUCKET, uploadKey(spoken));
    }

    @Test
    void refusesToSealAnUploadThatChangedWhileItWasCopiedAndDiscardsTheCopy() {
        speakingOpened();
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav(6));

        assertRefused(this::seal, BadRequestException.class, "RECORDING_INVALID");
        verify(storage).delete(BUCKET, sealedKey(spoken));
        verify(storage, never()).delete(BUCKET, uploadKey(spoken));
    }

    @Test
    void doesNotTakeAStorageOutageForAMissingRecording() {
        speakingOpened();
        when(storage.metadata(eq(BUCKET), anyString()))
                .thenThrow(S3Exception.builder().statusCode(503).message("slow down").build());

        assertThatThrownBy(this::seal).isInstanceOf(S3Exception.class);
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @Test
    void aSealSucceedsEvenWhenTheUploadCannotBeRemoved() {
        speakingOpened();
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav(5));
        doThrow(S3Exception.builder().statusCode(503).message("slow down").build()).when(storage).delete(BUCKET,
                uploadKey(spoken));

        seal();

        verify(storage).copy(BUCKET, uploadKey(spoken), sealedKey(spoken));
    }

    // --- sealing at hand-in

    @Test
    void theHandInSealsTheUploadAndReturnsTheSealedKeyWithoutAnyStateCheck() {
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav(5));

        assertThat(service.sealRecording(attempt.getId(), spoken)).isEqualTo(sealedKey(spoken));
        verify(storage).copy(BUCKET, uploadKey(spoken), sealedKey(spoken));
    }

    @Test
    void theHandInReturnsTheSameKeyForARecordingTheLearnerAlreadySealed() {
        when(storage.metadata(BUCKET, uploadKey(spoken))).thenThrow(notFound());
        when(storage.metadata(BUCKET, sealedKey(spoken)))
                .thenReturn(new StoredObjectMetadata(RECORDING_BYTES, "audio/wav"));

        assertThat(service.sealRecording(attempt.getId(), spoken)).isEqualTo(sealedKey(spoken));
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @Test
    void theHandInRefusesWhenNothingWasUploadedAndNothingWasSealed() {
        when(storage.metadata(eq(BUCKET), anyString())).thenThrow(notFound());

        assertRefused(() -> service.sealRecording(attempt.getId(), spoken), ConflictException.class,
                "RECORDING_MISSING");
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @Test
    void theHandInRefusesAnUnusableFile() {
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(new byte[(int) RECORDING_BYTES]);

        assertRefused(() -> service.sealRecording(attempt.getId(), spoken), BadRequestException.class,
                "RECORDING_INVALID");
    }

    @Test
    void theLinkToPlayARecordingBackIsPresignedForTheSpeakingBucket() throws Exception {
        when(storage.presignGet(eq(BUCKET), eq("key"), any()))
                .thenReturn(URI.create("https://storage.example/get").toURL());

        assertThat(service.playbackUrl("key")).isEqualTo("https://storage.example/get");
    }

    private void assertInvalidAndNothingSealed(ThrowingCallable call) {
        assertRefused(call, BadRequestException.class, "RECORDING_INVALID");
        verify(storage, never()).copy(anyString(), anyString(), anyString());
        verify(storage, never()).delete(anyString(), anyString());
    }

    private void uploaded(String contentType, long contentLength) {
        when(storage.metadata(BUCKET, uploadKey(spoken)))
                .thenReturn(new StoredObjectMetadata(contentLength, contentType));
    }

    private void sealedCopyIs(byte[] bytes) {
        when(storage.download(BUCKET, sealedKey(spoken))).thenReturn(bytes);
    }

    /** A valid 16 kHz mono PCM WAV of {@code seconds} of audio. */
    private static byte[] wav(int seconds) {
        var b = ByteBuffer.allocate(44 + seconds * 32000).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(b.capacity() - 8)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
        b.putInt(16).putShort((short) 1).putShort((short) 1).putInt(16000).putInt(32000).putShort((short) 2)
                .putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(seconds * 32000);
        return b.array();
    }

    private static RuntimeException notFound() {
        return S3Exception.builder().statusCode(404).message("no such key").build();
    }

    private String uploadKey(GradingQuestion question) {
        return "exam-recordings/%s/%s/upload.wav".formatted(attempt.getId(), question.id());
    }

    private String sealedKey(GradingQuestion question) {
        return "exam-recordings/%s/%s/answer.wav".formatted(attempt.getId(), question.id());
    }
}
