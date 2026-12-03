"""AI-written LEVEL_CHECK exam papers, offline.

The roadmap's level check is one full sitting of a published exam of type LEVEL_CHECK (no certificate):
Reading (vocabulary and grammar), Listening and Speaking, each turned into a CEFR band from its share of
the points (score_conversions rows without a certificate). Because `ContentCatalogQuery.levelCheckPaper`
hands a learner a paper they have not sat, several parallel papers are wanted, and they must be equally
hard: every paper is written to the one `blueprint`.

    blueprint  the fixed counts, levels, word ranges, clocks and points
    rules      what a component must satisfy before it is built into a paper (problems go back to the model)
    prompts    what the model is asked for
    steps      the components of one paper, in order, and what each asks and checks
    build      accepted components -> the admin authoring JSON, the transcript and the voices to record
    history    stems and topics already used, so a new paper does not repeat an old one

The model client (`ielts.llm`), the write -> check -> send-the-problems-back loop
(generators/generate_ielts_set.py) and the recorder (generators/synthesize_ielts_trial_audio.py) are the
IELTS pipeline's, reused as they are.
"""
