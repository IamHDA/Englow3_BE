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
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import com.englow3.exam.dto.result.RecordingTicketResult;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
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
    private static final long RECORDING_BYTES = 480_000;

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
        spoken = question(SectionType.SPEAKING, QuestionType.SPOKEN_RESPONSE);
        when(attemptRepo.findById(attempt.getId())).thenReturn(Optional.of(attempt));
        when(sectionResultRepo.findByExamAttemptId(attempt.getId())).thenReturn(sections);
        when(gradingQuery.load(attempt)).thenReturn(List.of(question(SectionType.LISTENING, QuestionType.SINGLE_CHOICE),
                spoken, question(SectionType.WRITING, QuestionType.WRITTEN_RESPONSE)));
        when(storage.presignPut(anyString(), anyString(), anyString(), anyLong(), any()))
                .thenReturn(URI.create("https://storage.example/put").toURL());
    }

    private static GradingQuestion question(SectionType sectionType, QuestionType type) {
        return new GradingQuestion(UUID.randomUUID(), type, BigDecimal.ONE, null, List.of(), UUID.randomUUID(),
                sectionType, List.of(), null, null, null, null);
    }

    private void speakingOpened() {
        attempt.openSection(speakingSection(), SECTION_SECONDS, NOW.minusSeconds(60));
    }

    private AttemptSectionResult speakingSection() {
        return sections.stream().filter(section -> section.getSectionType() == SectionType.SPEAKING).findFirst()
                .orElseThrow();
    }

    private RecordingTicketResult ticket(String contentType, long contentLength) {
        return service.issueTicket(attempt.getId(), spoken.id(), contentType, contentLength);
    }

    private void assertRefused(ThrowingCallable call, Class<? extends DomainException> type, String code) {
        assertThatThrownBy(call).isInstanceOf(type).extracting(e -> ((DomainException) e).getCode()).isEqualTo(code);
        verify(storage, never()).presignPut(anyString(), anyString(), anyString(), anyLong(), any());
    }

    @Test
    void theTicketStopsWorkingWhenTheSectionsClockDoes() {
        attempt.openSection(speakingSection(), SECTION_SECONDS, NOW.minusSeconds(SECTION_SECONDS - 120));

        RecordingTicketResult result = ticket("audio/wav", RECORDING_BYTES);

        assertThat(result.expiresInSeconds()).isEqualTo(120);
        verify(storage).presignPut(eq(BUCKET), eq(uploadKey(spoken)), eq("audio/wav"), eq(RECORDING_BYTES),
                eq(Duration.ofSeconds(120)));
    }

    @Test
    void signsAnUploadOfTheDeclaredTypeAndSizeForTheTicketsLifetime() {
        speakingOpened();

        RecordingTicketResult result = ticket("audio/wav", RECORDING_BYTES);

        assertThat(result.uploadUrl()).isEqualTo("https://storage.example/put");
        assertThat(result.expiresInSeconds()).isEqualTo(TTL.getSeconds());
        verify(storage).presignPut(eq(BUCKET), eq(uploadKey(spoken)), eq("audio/wav"), eq(RECORDING_BYTES), eq(TTL));
    }

    @Test
    void aSecondTicketForTheSameQuestionSignsTheSameKeyAndAnotherQuestionAnother() {
        speakingOpened();
        GradingQuestion other = question(SectionType.SPEAKING, QuestionType.SPOKEN_RESPONSE);
        when(gradingQuery.load(attempt)).thenReturn(List.of(spoken, other));

        ticket("audio/wav", RECORDING_BYTES);
        ticket("audio/wav", RECORDING_BYTES + 1);
        service.issueTicket(attempt.getId(), other.id(), "audio/wav", RECORDING_BYTES);

        var keys = ArgumentCaptor.forClass(String.class);
        verify(storage, times(3)).presignPut(eq(BUCKET), keys.capture(), anyString(), anyLong(), any());
        assertThat(keys.getAllValues().get(0)).isEqualTo(uploadKey(spoken)).isEqualTo(keys.getAllValues().get(1));
        assertThat(keys.getAllValues().get(2)).isEqualTo(uploadKey(other)).isNotEqualTo(uploadKey(spoken));
    }

    @Test
    void hidesAnAttemptOwnedByAnotherLearner() {
        speakingOpened();
        when(userDirectory.requireCurrentUserId()).thenReturn(UUID.randomUUID());

        assertRefused(() -> ticket("audio/wav", RECORDING_BYTES), NotFoundException.class, "EXAM_ATTEMPT_NOT_FOUND");
    }

    @Test
    void refusesAnAttemptThatDoesNotExist() {
        assertRefused(() -> service.issueTicket(UUID.randomUUID(), spoken.id(), "audio/wav", RECORDING_BYTES),
                NotFoundException.class, "EXAM_ATTEMPT_NOT_FOUND");
    }

    @Test
    void refusesATicketOnceTheAttemptIsOver() {
        speakingOpened();
        attempt.score(new BigDecimal("8"), 8, NOW);

        assertRefused(() -> ticket("audio/wav", RECORDING_BYTES), ConflictException.class, "ATTEMPT_NOT_OPEN");
    }

    @Test
    void refusesATicketForASectionNobodyOpened() {
        assertRefused(() -> ticket("audio/wav", RECORDING_BYTES), ConflictException.class, "SECTION_NOT_OPEN");
    }

    @Test
    void refusesATicketOnceTheSectionsClockHasRunOut() {
        attempt.openSection(speakingSection(), SECTION_SECONDS, NOW.minusSeconds(SECTION_SECONDS));

        assertRefused(() -> ticket("audio/wav", RECORDING_BYTES), ConflictException.class, "SECTION_TIME_UP");
    }

    @Test
    void refusesATicketForAnAttemptThatHasNoSectionStateForTheQuestion() {
        sections.clear();

        assertRefused(() -> ticket("audio/wav", RECORDING_BYTES), NotFoundException.class, "ATTEMPT_SECTION_NOT_FOUND");
    }

    @Test
    void refusesATicketForAQuestionThatIsNotAnswerableByRecording() {
        speakingOpened();
        GradingQuestion written = question(SectionType.SPEAKING, QuestionType.WRITTEN_RESPONSE);
        when(gradingQuery.load(attempt)).thenReturn(List.of(written));

        assertRefused(() -> service.issueTicket(attempt.getId(), written.id(), "audio/wav", RECORDING_BYTES),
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

        RecordingTicketResult result = service.issueTicket(practice.getId(), spoken.id(), "audio/wav", RECORDING_BYTES);

        // The practice ends 240 seconds from now, well inside the section's own clock.
        assertThat(result.expiresInSeconds()).isEqualTo(240);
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

        assertRefused(() -> service.issueTicket(practice.getId(), notChosen.id(), "audio/wav", RECORDING_BYTES),
                BadRequestException.class, "QUESTION_NOT_IN_EXAM");
    }

    @Test
    void refusesATicketForAQuestionOfAnotherPaper() {
        speakingOpened();

        assertRefused(() -> service.issueTicket(attempt.getId(), UUID.randomUUID(), "audio/wav", RECORDING_BYTES),
                BadRequestException.class, "QUESTION_NOT_IN_EXAM");
    }

    @ParameterizedTest
    @ValueSource(strings = { "audio/mpeg", "audio/x-wav", "AUDIO/WAV", "" })
    void refusesARecordingThatIsNotWav(String contentType) {
        speakingOpened();

        assertRefused(() -> ticket(contentType, RECORDING_BYTES), BadRequestException.class, "RECORDING_INVALID");
    }

    @ParameterizedTest
    @ValueSource(longs = { Long.MIN_VALUE, -1, 0, 44, 10_485_761, Long.MAX_VALUE })
    void refusesARecordingOutsideTheSizeLimits(long contentLength) {
        speakingOpened();

        assertRefused(() -> ticket("audio/wav", contentLength), BadRequestException.class, "RECORDING_INVALID");
    }

    @ParameterizedTest
    @ValueSource(longs = { 45, 10_485_760 })
    void acceptsARecordingAtEitherLimit(long contentLength) {
        speakingOpened();

        assertThat(ticket("audio/wav", contentLength).uploadUrl()).isNotNull();
    }

    @Test
    void sealsTheUploadTheTicketWasSignedForUnderAKeyNoTicketSigns() {
        speakingOpened();
        ticket("audio/wav", RECORDING_BYTES);
        var signed = ArgumentCaptor.forClass(String.class);
        verify(storage).presignPut(eq(BUCKET), signed.capture(), anyString(), anyLong(), any());
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav((int) RECORDING_BYTES));

        String sealedKey = service.sealRecording(attempt.getId(), spoken.id());

        assertThat(sealedKey).isEqualTo(sealedKey(spoken)).isNotEqualTo(signed.getValue());
        verify(storage).copy(BUCKET, signed.getValue(), sealedKey);
    }

    @Test
    void removesTheUploadOnceItIsSealedAndKeepsTheSealedCopy() {
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav((int) RECORDING_BYTES));

        service.sealRecording(attempt.getId(), spoken.id());

        verify(storage).delete(BUCKET, uploadKey(spoken));
        verify(storage, never()).delete(BUCKET, sealedKey(spoken));
    }

    @Test
    void sealsAgainAfterTheUploadWasRemovedAndReturnsTheSameKeyWithoutCopyingAgain() {
        when(storage.metadata(BUCKET, uploadKey(spoken)))
                .thenReturn(new StoredObjectMetadata(RECORDING_BYTES, "audio/wav")).thenThrow(notFound());
        when(storage.metadata(BUCKET, sealedKey(spoken)))
                .thenReturn(new StoredObjectMetadata(RECORDING_BYTES, "audio/wav"));
        sealedCopyIs(wav((int) RECORDING_BYTES));

        String first = service.sealRecording(attempt.getId(), spoken.id());
        String second = service.sealRecording(attempt.getId(), spoken.id());

        assertThat(second).isEqualTo(first);
        verify(storage, times(1)).copy(anyString(), anyString(), anyString());
    }

    @Test
    void anUploadMadeAfterASealIsSealedOverItBecauseTheLatestRecordingWins() {
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav((int) RECORDING_BYTES));

        service.sealRecording(attempt.getId(), spoken.id());
        service.sealRecording(attempt.getId(), spoken.id());

        verify(storage, times(2)).copy(BUCKET, uploadKey(spoken), sealedKey(spoken));
    }

    @Test
    void refusesToSealWhenNothingWasUploadedAndNothingWasSealed() {
        when(storage.metadata(eq(BUCKET), anyString())).thenThrow(notFound());

        assertThatThrownBy(() -> service.sealRecording(attempt.getId(), spoken.id()))
                .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                .isEqualTo("RECORDING_MISSING");
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @Test
    void doesNotTakeAStorageOutageForAMissingRecording() {
        when(storage.metadata(eq(BUCKET), anyString()))
                .thenThrow(S3Exception.builder().statusCode(503).message("slow down").build());

        assertThatThrownBy(() -> service.sealRecording(attempt.getId(), spoken.id())).isInstanceOf(S3Exception.class);
        verify(storage, never()).copy(anyString(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = { "audio/mpeg", "application/octet-stream" })
    void refusesToSealAnUploadOfTheWrongType(String contentType) {
        uploaded(contentType, RECORDING_BYTES);

        assertInvalidAndNothingSealed();
    }

    @ParameterizedTest
    @ValueSource(longs = { 44, 10_485_761 })
    void refusesToSealAnUploadOutsideTheSizeLimits(long contentLength) {
        uploaded("audio/wav", contentLength);

        assertInvalidAndNothingSealed();
    }

    @Test
    void refusesToSealAFileThatIsNotWavAndDiscardsTheCopyButKeepsTheUpload() {
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(new byte[(int) RECORDING_BYTES]);

        assertThatThrownBy(() -> service.sealRecording(attempt.getId(), spoken.id()))
                .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                .isEqualTo("RECORDING_INVALID");
        verify(storage).delete(BUCKET, sealedKey(spoken));
        verify(storage, never()).delete(BUCKET, uploadKey(spoken));
    }

    @Test
    void refusesToSealAnUploadThatChangedWhileItWasCopiedAndDiscardsTheCopy() {
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav((int) RECORDING_BYTES + 100));

        assertThatThrownBy(() -> service.sealRecording(attempt.getId(), spoken.id()))
                .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                .isEqualTo("RECORDING_INVALID");
        verify(storage).delete(BUCKET, sealedKey(spoken));
        verify(storage, never()).delete(BUCKET, uploadKey(spoken));
    }

    @Test
    void aSealSucceedsEvenWhenTheUploadCannotBeRemoved() {
        uploaded("audio/wav", RECORDING_BYTES);
        sealedCopyIs(wav((int) RECORDING_BYTES));
        doThrow(S3Exception.builder().statusCode(503).message("slow down").build()).when(storage).delete(BUCKET,
                uploadKey(spoken));

        assertThat(service.sealRecording(attempt.getId(), spoken.id())).isEqualTo(sealedKey(spoken));
    }

    private void assertInvalidAndNothingSealed() {
        assertThatThrownBy(() -> service.sealRecording(attempt.getId(), spoken.id()))
                .isInstanceOf(BadRequestException.class).extracting(e -> ((BadRequestException) e).getCode())
                .isEqualTo("RECORDING_INVALID");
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

    private static byte[] wav(int length) {
        byte[] bytes = new byte[length];
        System.arraycopy("RIFF".getBytes(StandardCharsets.US_ASCII), 0, bytes, 0, 4);
        System.arraycopy("WAVE".getBytes(StandardCharsets.US_ASCII), 0, bytes, 8, 4);
        return bytes;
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
