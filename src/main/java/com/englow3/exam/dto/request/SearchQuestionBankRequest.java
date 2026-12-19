package com.englow3.exam.dto.request;

import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.SkillType;

public record SearchQuestionBankRequest(SkillType skillType, DifficultyLevel difficultyLevel, String keyword) {
}
