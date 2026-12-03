package com.englow3.generation.entity;

/** What a request generates. One kind today; the module is named for the ones expected next. */
public enum GenerationKind {
    /**
     * One IELTS Academic mock paper with four sections: Listening, Reading, Writing and Speaking. The name is from the
     * time a "full test" wrapped a paper and tasks; clients send it as is, but what is produced is a single exam.
     */
    IELTS_FULL_TEST
}
