package com.englow3.exam.dto.command;

import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.SkillType;

public record SearchQuestionBankCommand(SkillType skillType, DifficultyLevel difficultyLevel, String keyword) {
}
