"""The components of one level-check paper, in order, and what each asks the model and checks.

    plan -> reading-A1 .. reading-C1 -> listening-A1 .. listening-C1 -> speaking

The plan comes first so that every passage, recording and the speaking theme is chosen against the topics
already used; each later component is written for its own topic and checked on its own, so a mistake costs
one component, not the paper.
"""

from __future__ import annotations

from dataclasses import dataclass, field

from level_check import blueprint as bp
from level_check import history, prompts, rules

PLAN = "plan"
READING = [f"reading-{level}" for level in bp.LEVELS]
LISTENING = [f"listening-{level}" for level in bp.LEVELS]
SPEAKING = "speaking"
STEPS = [PLAN, *READING, *LISTENING, SPEAKING]
SPEAKING_KEY = "speaking"  # the `level` under which speaking prompts are kept in stems.json


@dataclass
class Memory:
    """What the prompts and checks know besides the reply: the records, and this paper so far."""

    topics: list[dict] = field(default_factory=list)  # seeds/level_check/topics.json
    stems: list[dict] = field(default_factory=list)  # seeds/level_check/stems.json: earlier papers
    paper: list[str] = field(default_factory=list)  # stems of this paper's accepted components

    def seen(self) -> list[str]:
        return [entry["stem"] for entry in self.stems] + self.paper


def level_of(step: str) -> str:
    return step.split("-", 1)[1]


def messages(step: str, plan: dict | None, memory: Memory, brief: str | None = None) -> list[dict]:
    if step == PLAN:
        return prompts.plan([entry["topic"] for entry in memory.topics], brief)
    if not plan:
        raise ValueError(f"step {step} needs the plan")
    if step in READING:
        level = level_of(step)
        avoid = history.recent(memory.stems, level)
        return prompts.reading(level, plan["reading"][bp.LEVELS.index(level)], avoid, brief)
    if step in LISTENING:
        level = level_of(step)
        avoid = history.recent(memory.stems, level)
        return prompts.listening(level, plan["listening"][bp.LEVELS.index(level)], avoid, brief)
    if step == SPEAKING:
        return prompts.speaking(plan["speaking"], history.recent(memory.stems, SPEAKING_KEY), brief)
    raise ValueError(f"unknown step {step!r}")


def check(step: str, reply: dict, memory: Memory) -> list[str]:
    if step == PLAN:
        return rules.check_plan(reply, memory.topics)
    if step in READING:
        return rules.check_reading(level_of(step), reply, memory.seen())
    if step in LISTENING:
        return rules.check_listening(level_of(step), reply, memory.seen())
    if step == SPEAKING:
        return rules.check_speaking(reply, memory.seen())
    raise ValueError(f"unknown step {step!r}")


def stems_of(step: str, reply: dict) -> list[dict]:
    """The stems of an accepted component, for this paper's memory and, once the paper passes, the record."""
    if step in READING:
        return [{"level": level_of(step), "kind": q["kind"], "stem": q["stem"].strip()} for q in reply["questions"]]
    if step in LISTENING:
        return [{"level": level_of(step), "kind": "listening", "stem": q["stem"].strip()} for q in reply["questions"]]
    if step == SPEAKING:
        card = reply["part2"]["cue"].strip()
        return (
            [{"level": SPEAKING_KEY, "kind": "part1", "stem": q.strip()} for q in reply["part1"]]
            + [{"level": SPEAKING_KEY, "kind": "part2", "stem": card}]
            + [{"level": SPEAKING_KEY, "kind": "part3", "stem": q.strip()} for q in reply["part3"]]
        )
    return []
