package com.englow3.exam.entity;

/**
 * Not "2 skills" / "4 skills": an IELTS paper can carry two of the skills or all four, so the count says nothing about
 * the variant. The skill coverage of a paper is read off its sections instead.
 */
public enum CertificateVariant {
    LR, ACADEMIC, GENERAL
}
