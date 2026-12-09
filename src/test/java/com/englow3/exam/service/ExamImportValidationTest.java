package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import com.englow3.authoringdraft.api.AuthoringDrafts;
import com.englow3.exam.dto.command.*;
import com.englow3.exam.entity.*;
import com.englow3.exam.query.AdminExamPaperQuery;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.shared.storage.PresignedUrlResolver;
import com.englow3.user.api.UserDirectory;

class ExamImportValidationTest {
    @Test
    void rejectsScoresThatWouldBeRoundedOrOverflowTheDatabase() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var request = new com.englow3.exam.dto.request.CreateExamRequest("Import", "Description", ExamType.MOCK,
                    null, null, TargetLevel.A1, 600, new BigDecimal("1000000"), new BigDecimal("1.25"), null, null);
            assertThat(factory.getValidator().validate(request)).extracting(v -> v.getPropertyPath().toString())
                    .containsExactlyInAnyOrder("maxRawScore", "passScore");
        }
    }

    @Test
    void validatesWithoutCreatingAPaperOrTouchingStorage() {
        var repo = mock(ExamRepository.class);
        var query = mock(AdminExamPaperQuery.class);
        var urls = mock(PresignedUrlResolver.class);
        var content = mock(ExamContentService.class);
        var users = mock(UserDirectory.class);
        when(users.requireCurrentUserId()).thenReturn(UUID.randomUUID());
        var service = new AdminExamService(repo, query, users, mock(AuthoringDrafts.class), urls, "exams", content,
                Duration.ofHours(1), Clock.systemUTC());
        var metadata = new CreateExamCommand("Import preview", "Description", ExamType.MOCK, null, null, TargetLevel.A1,
                600, BigDecimal.ONE, null, null, null);
        service.validateAuthoring(
                new SaveAuthoringCommand(null, 0L, metadata, new UpdateExamContentCommand(null, List.of())));
        verify(content).validateContent(any(UpdateExamContentCommand.class));
        verifyNoInteractions(repo, query, urls);
    }
}
