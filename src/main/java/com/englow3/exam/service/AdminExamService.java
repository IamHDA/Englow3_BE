package com.englow3.exam.service;

import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import com.englow3.exam.dto.command.CreateExamCommand;
import com.englow3.exam.dto.command.SaveAuthoringCommand;
import com.englow3.exam.dto.command.SearchExamCommand;
import com.englow3.exam.dto.result.AuthoringResult;
import com.englow3.exam.dto.result.ExamListItemResult;
import com.englow3.exam.dto.result.ExamResult;

public interface AdminExamService {
    void requireAuthoringAccess(UUID id);

    void requireMediaAccess(UUID id);

    void validateAuthoring(SaveAuthoringCommand command);

    AuthoringResult authoringDetail(UUID id);

    AuthoringResult saveAuthoring(SaveAuthoringCommand command);

    ExamResult create(CreateExamCommand command);

    Page<ExamListItemResult> search(SearchExamCommand command, Pageable pageable);

}
