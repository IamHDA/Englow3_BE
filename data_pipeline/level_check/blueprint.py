"""The one blueprint every LEVEL_CHECK paper is written to.

A learner is given whichever published level-check paper they have not sat yet, so the papers are
interchangeable: they have the same counts, the same level at the same position, the same word ranges and
the same clocks. Only the topics and the questions differ. Everything the prompts ask for and the rules
check is read from here, so changing a number here changes both.

How a paper is scored (verified in the Java: exam/helper/IeltsBand, ExamAttemptSectionServiceImpl,
roadmap/helper/LevelCheckReading):

* READING and LISTENING: one point per question; the section's share of its points becomes a band
  through the certificate-less score_conversions rows (0-24 A1, 25-44 A2, 45-59 B1, 60-74 B2, 75-89 C1,
  90-100 C2). The paper is a ladder of equal rungs (six Reading questions per level, four Listening), so
  a learner's share is about the share of the ladder they can climb. Four options mean guessing adds
  about a quarter of what they do not know; that, not the blueprint, is why the upper bands start where
  they do.
* SPEAKING: each SPOKEN_RESPONSE question is graded by `grading` as a band on the 9-band scale, and the
  question is awarded `band * maxRawScore / 9` points. With maxRawScore 9 the points ARE the band, so the
  section's share of its points is the mean band over 9 - exactly what the SPEAKING rows (0-32 A1 ...
  94-100 C2, derived from band * 100 / 9) are written for - and nothing is rounded on the way.
"""

from __future__ import annotations

from dataclasses import dataclass

LEVELS = ("A1", "A2", "B1", "B2", "C1")

OPTIONS = 4  # A-D; exactly one is correct
POINT = 1  # one point per Reading and Listening question

# --- Reading: vocabulary and grammar -------------------------------------------------------------------
# Per level: two grammar items, two vocabulary items and one short passage with two questions. The
# same mix at every level keeps the levels comparable; the section is "vocabulary and grammar", so two
# thirds of it is single-sentence items and a third reads a passage.
READING_KINDS = {"grammar": 2, "vocabulary": 2, "comprehension": 2}
READING_PER_LEVEL = sum(READING_KINDS.values())  # 6
READING_TOTAL = READING_PER_LEVEL * len(LEVELS)  # 30

# --- Listening -----------------------------------------------------------------------------------------
# One short recording per level, four questions each, so the recordings climb from A1 to C1 and a
# question's level is its recording's level.
LISTENING_PER_LEVEL = 4
LISTENING_TOTAL = LISTENING_PER_LEVEL * len(LEVELS)  # 20
GENDERS = ("female", "male")
MAX_LINE_WORDS = 150  # one transcript line is one request to the voice service

# --- Speaking ------------------------------------------------------------------------------------------
SPEAKING_TASKS = ("PART_1", "PART_2", "PART_3")
PART1_QUESTIONS = 3
PART1_MAX_WORDS = 15  # a Part 1 question is short and about the candidate
PART2_POINTS = 3  # the cue card's bullet points
PART3_QUESTIONS = 3
PART3_MIN_WORDS = 8  # a Part 3 question is abstract: it takes a sentence to ask
SPEAKING_POINTS = 9  # per question: points = the band the grader gives (see the module docstring)

# --- Clocks, scale and window --------------------------------------------------------------------------
READING_SECONDS = 30 * 60
LISTENING_SECONDS = 25 * 60  # five recordings of 1-3 minutes, with time to read and to answer
SPEAKING_SECONDS = 10 * 60  # one minute to prepare Part 2, then three answers of one to three minutes
DURATION_SECONDS = READING_SECONDS + LISTENING_SECONDS + SPEAKING_SECONDS
# A paper with a Speaking section is marked after hand-in, so Exam.requireSittable wants a submission
# window. A level check is one sitting of about an hour: a day is room for a break between the sections
# and short enough that an abandoned attempt closes and the learner can start again.
SUBMISSION_WINDOW_SECONDS = 24 * 3600
READING_MAX = READING_TOTAL * POINT
LISTENING_MAX = LISTENING_TOTAL * POINT
SPEAKING_MAX = len(SPEAKING_TASKS) * SPEAKING_POINTS
PAPER_MAX = READING_MAX + LISTENING_MAX + SPEAKING_MAX  # 77

# The schema stores a question's difficulty as EASY / MEDIUM / HARD only, so a level is folded the way
# the placement test does it; the exact level is kept in question_category (see `category`).
DIFFICULTY = {"A1": "EASY", "A2": "EASY", "B1": "MEDIUM", "B2": "HARD", "C1": "HARD"}


@dataclass(frozen=True)
class ReadingLevel:
    level: str
    passage_words: tuple[int, int]
    sentence_words: tuple[int, int]  # mean words per sentence of the passage, (floor, ceiling)
    grammar: str
    vocabulary: str
    passage: str
    comprehension: str


@dataclass(frozen=True)
class ListeningLevel:
    level: str
    words: tuple[int, int]  # the whole recording
    rate: str  # edge-tts speech rate for this recording
    speakers: tuple[int, int]
    accents: tuple[str, ...]
    sentence_words: tuple[int, int]  # mean words per spoken sentence, (floor, ceiling)
    format: str
    questions: str
    vocabulary: str


READING = {
    r.level: r
    for r in (
        ReadingLevel(
            "A1", (30, 60), (0, 9),
            grammar="to be, have got, there is/are, present simple, can/can't, a/an/the, this/that, "
            "possessives, in/on/at for place and time",
            vocabulary="the few hundred commonest words: family, food, home, school, days, numbers, "
            "colours, simple verbs and adjectives",
            passage="a very short personal description, note, message or notice of 4-6 short sentences",
            comprehension="two stated facts (who, what, when, where, how many); the answer is in the text "
            "almost word for word",
        ),
        ReadingLevel(
            "A2", (60, 100), (0, 12),
            grammar="past simple, present continuous, comparatives and superlatives, going to and will, "
            "some/any/much/many, have to, prepositions of movement and time",
            vocabulary="common words of daily life (shopping, travel, work, health, hobbies), simple phrasal "
            "verbs (turn on, get up), common collocations (make a mistake, take a photo)",
            passage="a short email, advert, simple article or story about everyday life",
            comprehension="one stated detail and one simple reason or sequence, in slightly different words "
            "from the text",
        ),
        ReadingLevel(
            "B1", (100, 150), (0, 16),
            grammar="present perfect with for/since/yet/already, first and second conditionals, passive "
            "(present and past simple), defining relative clauses, reported statements, used to, gerund or "
            "infinitive, must/can't/might for deduction",
            vocabulary="everyday, study and work vocabulary beyond the basics: common phrasal verbs, word "
            "families (decide, decision), prepositions after verbs and adjectives, common synonyms",
            passage="a magazine article, blog post or letter about experiences, plans or opinions",
            comprehension="one reworded detail and one main idea or the writer's reason",
        ),
        ReadingLevel(
            "B2", (150, 200), (12, 22),
            grammar="third and mixed conditionals, passive with modals and continuous forms, reported "
            "questions, wish/if only, past perfect continuous, future perfect, causative have/get, "
            "contrast and concession (despite, whereas, unless)",
            vocabulary="less common and abstract words: phrasal verbs, collocations, word formation, "
            "near-synonyms that differ in use (affect/effect, raise/rise), verb + preposition pairs",
            passage="a feature article or opinion piece with a clear argument and some contrast",
            comprehension="one inference or the writer's attitude, and one question on what a reference or "
            "a paragraph is for; the correct option is a paraphrase",
        ),
        ReadingLevel(
            "C1", (190, 260), (15, 30),
            grammar="inversion after negative adverbials, cleft sentences, subjunctive (it's time he left; I "
            "suggest that she go), participle and reduced clauses, ellipsis, modal perfects, fixed "
            "expressions with prepositions",
            vocabulary="precise, low-frequency and register-sensitive words: idioms and fixed phrases, "
            "connotation (slim/skinny/slender), formal against informal, words with several meanings, "
            "collocations such as draw a distinction",
            passage="an argued, analytical text (essay, review, report extract) that hedges and concedes",
            comprehension="one question on the writer's implied view or tone and one on the function of a "
            "phrase or paragraph; every wrong option is plausible and partly supported by the text",
        ),
    )
}

LISTENING = {
    s.level: s
    for s in (
        ListeningLevel(
            "A1", (70, 110), "-25%", (2, 2), ("UK", "US"), (0, 9),
            format="a very simple dialogue between two people (a shop, a station, a hotel desk, family); "
            "short turns, short sentences",
            questions="catch one number, time, price, place or name that is said once, plainly",
            vocabulary="the commonest everyday words",
        ),
        ListeningLevel(
            "A2", (110, 160), "-15%", (1, 2), ("UK", "US"), (0, 12),
            format="a phone message, an announcement or a conversation making plans",
            questions="one stated detail per question; a number or time is corrected once",
            vocabulary="common words of daily life",
        ),
        ListeningLevel(
            "B1", (160, 230), "-5%", (1, 2), ("UK", "US", "AU"), (0, 16),
            format="a radio item, a short interview or a conversation about experiences or opinions",
            questions="detail and gist, one simple opinion; a wrong option is mentioned and then dropped",
            vocabulary="everyday and study vocabulary, some phrasal verbs",
        ),
        ListeningLevel(
            "B2", (230, 320), "+0%", (2, 3), ("UK", "US", "AU", "CA"), (0, 20),
            format="a discussion between friends or colleagues weighing options, with hesitations and "
            "interruptions, at natural speed",
            questions="attitude, agreement, reasons and implied meaning; every wrong option echoes something "
            "that was said",
            vocabulary="less common and abstract words, idiomatic phrases",
        ),
        ListeningLevel(
            "C1", (300, 420), "+5%", (1, 3), ("UK", "US", "AU", "CA"), (0, 26),
            format="an interview or a lecture extract on an abstract subject, at natural pace, with long "
            "sentences, hedging and asides",
            questions="the speaker's implied opinion, purpose or a subtle contrast; the answer is never "
            "announced",
            vocabulary="precise, low-frequency and register-sensitive words, idioms",
        ),
    )
}

# What the grader and any teacher are told about each Speaking task (rubricNotes); the same for every
# paper, so the papers are marked the same way. The candidate may be anywhere from A1 to C1.
SPEAKING_NOTES = {
    "PART_1": "Level check, Part 1: three short everyday questions about the candidate. The candidate may be "
    "anywhere from A1 to C1, so judge fluency, vocabulary, grammar and pronunciation on what they can do "
    "and do not expect length from a beginner.",
    "PART_2": "Level check, Part 2: a cue card. One minute to prepare, then one to two minutes. Credit "
    "keeping going, covering the points and linking ideas; a beginner may manage a few simple sentences.",
    "PART_3": "Level check, Part 3: abstract questions linked to the Part 2 topic. Credit reasons, "
    "comparisons and speculation, and the range of language used; this part is meant to stretch a B2-C1 "
    "speaker.",
}


def category(level: str, kind: str) -> str:
    """A question's exact level and what it tests, in questions.question_category (40 characters at most).

    DifficultyLevel keeps only EASY / MEDIUM / HARD, and the paper's target level is one value, so this is
    where each question's CEFR level survives for a reviewer and for later analysis.
    """
    return f"{level}_{kind.upper()}"


def level_of(question_category: str | None) -> str | None:
    """The level a `category` string carries, or None."""
    level = (question_category or "").split("_", 1)[0]
    return level if level in LEVELS else None


def describe() -> str:
    """The blueprint as text: for --dry-run and the top of every report."""
    lines = [
        f"Paper: {PAPER_MAX} points, {DURATION_SECONDS // 60} minutes, handed in within "
        f"{SUBMISSION_WINDOW_SECONDS // 3600} hours",
        f"READING  {READING_TOTAL} questions x {POINT} point, {READING_SECONDS // 60} min: "
        f"{READING_PER_LEVEL} per level (" + ", ".join(f"{n} {k}" for k, n in READING_KINDS.items()) + ")",
        f"LISTENING {LISTENING_TOTAL} questions x {POINT} point, {LISTENING_SECONDS // 60} min: "
        f"{len(LEVELS)} recordings, {LISTENING_PER_LEVEL} questions each",
        f"SPEAKING {len(SPEAKING_TASKS)} questions x {SPEAKING_POINTS} points (= the band), "
        f"{SPEAKING_SECONDS // 60} min: " + ", ".join(SPEAKING_TASKS),
        "",
        "level  passage words  recording words  speech rate  speakers",
    ]
    for level in LEVELS:
        r, s = READING[level], LISTENING[level]
        lines.append(
            f"{level:<6} {r.passage_words[0]:>3}-{r.passage_words[1]:<10} {s.words[0]:>3}-{s.words[1]:<12} "
            f"{s.rate:<12} {s.speakers[0]}-{s.speakers[1]}"
        )
    return "\n".join(lines)
