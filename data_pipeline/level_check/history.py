"""The topics and question stems already used, so a new paper does not repeat an old one.

Two committed files, like the IELTS topic record (seeds/ielts/topics.json), updated only when a whole
paper passes its rules:

    seeds/level_check/topics.json   what every passage, recording and the speaking theme was about
                                    (the IELTS record's format; ielts.topics reads and writes it)
    seeds/level_check/stems.json    every question stem, with its level and kind

A stem counts as repeated when, with case and punctuation folded, it is the same or all but the same
sentence. Topics use the IELTS pipeline's own comparison.
"""

from __future__ import annotations

import json
import re
from collections.abc import Iterable
from pathlib import Path

from rapidfuzz import fuzz

SEEDS = Path(__file__).resolve().parent.parent / "seeds" / "level_check"
TOPICS = SEEDS / "topics.json"
STEMS = SEEDS / "stems.json"
# Two stems this alike are the same question with a word changed. The gap stays in the stem as "___",
# so "She ___ a nurse." and "He ___ a nurse." count as alike, which is the point.
SIMILAR = 90


def normalise(stem: str) -> str:
    """Case, punctuation, gaps and spacing folded, so only the words are compared."""
    return " ".join(re.sub(r"[^\w\s]|_+", " ", str(stem).lower()).split())


def repeated(stem: str, seen: Iterable[str]) -> str | None:
    """The earlier stem this one repeats, if any."""
    mine = normalise(stem)
    if not mine:
        return None
    for other in seen:
        theirs = normalise(other)
        if mine == theirs or (theirs and fuzz.ratio(mine, theirs) >= SIMILAR):
            return other
    return None


def load_stems(path: Path = STEMS) -> list[dict]:
    return json.loads(path.read_text(encoding="utf-8")) if path.is_file() else []


def record_stems(set_id: str, stems: list[dict], path: Path = STEMS) -> None:
    """Adds a passed paper's stems: [{"level": "B1", "kind": "grammar", "stem": "..."}]."""
    used = load_stems(path)
    used += [{"set": set_id, **entry} for entry in stems]
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(used, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def recent(entries: list[dict], level: str, limit: int = 30) -> list[str]:
    """The newest stems of one level, for a prompt to tell the model to avoid."""
    return [e["stem"] for e in entries if e.get("level") == level][-limit:]
