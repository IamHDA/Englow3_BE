"""What the model is asked for. Every reply is one JSON object in the shape level_check.rules checks.

The numbers in the prompts are read from `blueprint`, the same place the rules read them from.
"""

from __future__ import annotations

from ielts import prompts as ielts_prompts  # fix() and as_message() are not IELTS-specific

from level_check import blueprint as bp

fix = ielts_prompts.fix
as_message = ielts_prompts.as_message
with_brief = ielts_prompts.with_brief

SYSTEM = """You are a senior item writer for CEFR placement tests. You write ORIGINAL items for a level check that
tells an adult learner of English (first language Vietnamese) where to start, from A1 to C1. Never copy or
paraphrase a published test. Use plain international English with British spelling. Invent people, places and
organisations; no real brands, celebrities or politics. Keep content neutral and suitable for any adult.

Every paper is written to one blueprint so that all papers are equally hard. Each component names its CEFR level
and the language of that level: write AT that level, not easier (it would not tell the levels apart) and not
harder (a learner of that level must be able to answer it). Never test a point of a higher level inside a
lower-level item: an A2 gap is answered with A2 grammar and A2 words only.

A good four-option item:
- Exactly one option is right for a competent speaker of that level. Each of the other three is wrong for ONE
  specific reason, the mistake a learner of that level really makes: a wrong tense or preposition, a word that
  looks right in Vietnamese, a near-synonym that does not fit, the right word in the wrong form. Never absurd,
  never off-topic, never two defensible answers.
- The four options are the same kind of thing and about the same length. The correct option is not the longest
  and not the most carefully worded. Do not try to balance where the correct option sits: the program reorders
  the options after your reply, so no option may point at another ("all of the above", "both A and B").
- The stem does not give the answer away by repeating it or by grammar alone (a/an before the gap, a singular
  verb next to the gap).
- explanation_vi: two or three short sentences in Vietnamese. Say which words or rule decide the answer and why
  the most tempting wrong option fails. Quote the words of the item; never name an option letter.
- Nothing is answered from general knowledge, and no item gives away another.

Rules a checker enforces - break one and your work is sent back:
- Reply with ONE JSON object only, exactly in the shape asked for. No commentary.
- Counts, word ranges and the average sentence length of each text are fixed by the component; stay inside them.
- Every question about a text carries "evidence": the exact words of the text that settle it (a sentence or
  less, copied character for character). From B1 up, the correct option rewords the text: a correct option that
  repeats 4-5 consecutive words of the text is rejected; only a wrong option may echo the text.
- A grammar or vocabulary item is ONE sentence with exactly one gap, written ___ (three underscores).
- Every stem is new: not a variation of a question listed as already used.
- Listening: the recording is read aloud as written. Write speech: contractions, short turns, the odd filler
  at the higher levels. No stage directions, brackets or markdown. An answer is said once, in passing, never
  announced; the speakers never say a question's own words. Questions follow the order of the recording."""

TOPIC_STYLE = {
    "A1": "concrete and personal (family, food, shops, the home, daily routine)",
    "A2": "everyday and practical (travel, weekends, health, a job, plans)",
    "B1": "experience and opinion (a trip, a hobby, studying, technology in daily life)",
    "B2": "society, work and media, with an argument (remote work, city life, social media)",
    "C1": "abstract and analytical (a trend, an idea, a debate, a research finding)",
}

READING_REPLY = (
    'Reply as {"topic": "...", "passage": {"title": "...", "text": "the passage, paragraphs separated by a '
    'blank line"}, "questions": [{"kind": "grammar", "stem": "one sentence with a ___ gap", "options": ["...", '
    '"...", "...", "..."], "answer": 0, "explanation_vi": "..."}, {"kind": "vocabulary", ...}, '
    '{"kind": "comprehension", "stem": "...", "options": [4 x str], "answer": 2, "explanation_vi": "...", '
    '"evidence": "exact words of the passage"}]}. "answer" is the index 0-3 of the correct option.'
)
LISTENING_REPLY = (
    'Reply as {"topic": "...", "speakers": [{"name": "...", "accent": "UK", "gender": "female"}], '
    '"transcript": [{"speaker": "name", "text": "what they say"}], "questions": [{"stem": "...", '
    '"options": [4 x str], "answer": 1, "explanation_vi": "...", "evidence": "exact words from the transcript"}]}. '
    '"answer" is the index 0-3 of the correct option.'
)


def _avoid(stems: list[str]) -> str:
    if not stems:
        return ""
    header = "\nThese questions were used in earlier papers; do not repeat them or write close variations:\n- "
    return header + "\n- ".join(stems)


def plan(avoid: list[str], brief: str | None = None) -> list[dict]:
    levels = "\n".join(f"- {level}: {style}" for level, style in TOPIC_STYLE.items())
    return [
        {"role": "system", "content": SYSTEM},
        {
            "role": "user",
            "content": with_brief(
                "Plan one level check paper. Choose a DIFFERENT topic for each slot: five reading passages and "
                "five listening recordings, one for each level A1-C1 in that order, and one theme for the "
                "speaking tasks. The topics suit their level:\n" + levels + "\n"
                "Vary the field from slot to slot. Do NOT use any of these topics or anything close to them:\n- "
                + "\n- ".join(avoid or ["(none)"])
                + '\n\nReply as {"title": "a short name for the paper", "reading": ["topic for A1", "A2", "B1", '
                '"B2", "C1"], "listening": ["topic for A1", "A2", "B1", "B2", "C1"], "speaking": "the theme"}',
                brief,
            ),
        },
    ]


def reading(level: str, topic: str, avoid: list[str], brief: str | None = None) -> list[dict]:
    r = bp.READING[level]
    low, high = r.sentence_words
    sentences = f"averaging at most {high} words per sentence" + (f" and at least {low}" if low else "")
    return [
        {"role": "system", "content": SYSTEM},
        {
            "role": "user",
            "content": with_brief(
                f"Write the Reading block for CEFR level {level}.\nTopic of the passage: {topic}\n"
                f"The block has exactly {bp.READING_PER_LEVEL} questions: "
                + ", ".join(f"{n} {k}" for k, n in bp.READING_KINDS.items())
                + ".\n"
                f"- grammar: one sentence with one gap ___. It tests: {r.grammar}.\n"
                f"- vocabulary: one sentence with one gap ___. It tests: {r.vocabulary}.\n"
                f"- comprehension: about the passage. {r.comprehension}.\n"
                f"The passage is {r.passage_words[0]}-{r.passage_words[1]} words, {sentences}: {r.passage}. "
                "Write the passage first, so that it stands on its own; nothing is put in only to be asked about. "
                "The grammar and vocabulary sentences are not about the passage." + _avoid(avoid) + "\n"
                + READING_REPLY,
                brief,
            ),
        },
    ]


def listening(level: str, topic: str, avoid: list[str], brief: str | None = None) -> list[dict]:
    s = bp.LISTENING[level]
    speakers = str(s.speakers[0]) if s.speakers[0] == s.speakers[1] else f"{s.speakers[0]} to {s.speakers[1]}"
    return [
        {"role": "system", "content": SYSTEM},
        {
            "role": "user",
            "content": with_brief(
                f"Write the Listening recording for CEFR level {level}.\nTopic: {topic}\n"
                f"It is {s.format}. It is recorded at {'slower than' if s.rate.startswith('-') else 'about'} "
                f"natural speed. Vocabulary: {s.vocabulary}.\n"
                f"The recording is {s.words[0]}-{s.words[1]} words in all, with {speakers} speaker(s) "
                f"(accent one of {', '.join(s.accents)}; gender female or male; invented names, no colons), "
                f"sentences averaging at most {s.sentence_words[1]} words, no transcript line longer than "
                f"{bp.MAX_LINE_WORDS} words (a long turn is several lines by the same speaker).\n"
                f"Exactly {bp.LISTENING_PER_LEVEL} questions, in the order the answers are heard. They test: "
                f"{s.questions}." + _avoid(avoid) + "\n" + LISTENING_REPLY,
                brief,
            ),
        },
    ]


def speaking(theme: str, avoid: list[str], brief: str | None = None) -> list[dict]:
    return [
        {"role": "system", "content": SYSTEM},
        {
            "role": "user",
            "content": with_brief(
                f"Write the Speaking tasks for a level check. Theme: {theme}\n"
                "The learner may be anywhere from A1 to C1 and records one answer to each part, so the demand "
                "rises through the parts.\n"
                f"- Part 1: exactly {bp.PART1_QUESTIONS} questions about the learner's own life, each at most "
                f"{bp.PART1_MAX_WORDS} words, easy enough that an A1 learner can answer in a few words.\n"
                f"- Part 2: a cue card. A cue 'Describe ...' (a person, place, event or object), exactly "
                f"{bp.PART2_POINTS} points to cover, and a last line 'and explain ...'. Concrete: an A2 learner "
                "can say something and a C1 learner has plenty to say.\n"
                f"- Part 3: exactly {bp.PART3_QUESTIONS} abstract questions linked to the Part 2 topic, each at "
                f"least {bp.PART3_MIN_WORDS} words, about society rather than the learner: evaluate, compare past "
                "and present, speculate about the future. The last stretches a C1 speaker." + _avoid(avoid) + "\n"
                'Reply as {"part1": ["question", "..."], "part2": {"cue": "Describe ...", "points": ["what ...", '
                '"when ...", "how ..."], "explain": "and explain why ..."}, "part3": ["question", "..."]}',
                brief,
            ),
        },
    ]
