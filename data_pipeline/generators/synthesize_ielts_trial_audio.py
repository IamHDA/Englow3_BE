#!/usr/bin/env python3
"""Record the IELTS trial paper's Listening audio from its transcript.

Reads src/test/resources/ielts/academic-trial-paper-1.listening-transcript.md and writes one MP3 per part
to data_pipeline/output/audio/ielts/ (git-ignored), named academic-trial-paper-1-part-<n>.mp3. Each
speaker gets their own neural voice - British, Australian and American accents, as IELTS mixes them.
scripts/load_ielts_trial.py then uploads the four files and attaches them to the paper's parts.

    pip install edge-tts
    python data_pipeline/generators/synthesize_ielts_trial_audio.py            # record
    python data_pipeline/generators/synthesize_ielts_trial_audio.py --dry-run  # only show who says what

An AI-written set records the same way from its own folder (an IELTS set, or a level-check paper, whose five
recordings are each spoken at the rate in its rates.json):

    python data_pipeline/generators/synthesize_ielts_trial_audio.py --set-dir data_pipeline/output/ielts/<set>
    python data_pipeline/generators/synthesize_ielts_trial_audio.py --set-dir data_pipeline/output/level_check/<set>

Needs internet access to Microsoft's free voice service (speech.platform.bing.com). No ffmpeg: the
segments come out as MP3 frames of one format, so joining the bytes gives one playable file.
"""
from __future__ import annotations

import argparse
import asyncio
import re
from collections.abc import Sequence
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TRANSCRIPT = ROOT.parent / "src" / "test" / "resources" / "ielts" / "academic-trial-paper-1.listening-transcript.md"
OUT = ROOT / "output" / "audio" / "ielts"
STEM = "academic-trial-paper-1-part-{}.mp3"

NARRATOR = "Narrator"
RATE = "+0%"  # edge-tts speech rate; a set may slow or quicken a recording (rates.json)
# Part 1 and Part 3 are conversations, Part 2 and Part 4 monologues.
VOICES = {
    1: {"Receptionist": "en-GB-SoniaNeural", "Maria": "en-AU-NatashaNeural"},
    2: {NARRATOR: "en-GB-RyanNeural"},
    3: {"Tutor": "en-GB-LibbyNeural", "Tom": "en-GB-ThomasNeural", "Aisha": "en-US-JennyNeural"},
    4: {NARRATOR: "en-GB-SoniaNeural"},
}

PART_HEADING = re.compile(r"^##\s+Part\s+(\d+)\b")
SPOKEN_LINE = re.compile(r"^\*\*([^*:]+):\*\*\s*(.+)$")
# The answer cues in the transcript, e.g. **(Q1 Kowalski)** or **(Q21–22 B)**, are for authors only.
ANSWER_CUE = re.compile(r"\s*\*\*\(Q[^)]*\)\*\*")


@dataclass(frozen=True)
class Segment:
    speaker: str
    text: str


def parse_transcript(markdown: str) -> dict[int, list[Segment]]:
    """Who says what in each part, answer cues removed. A line without a speaker is the narrator's."""
    parts: dict[int, list[Segment]] = {}
    current: int | None = None
    for raw in markdown.splitlines():
        line = raw.strip()
        heading = PART_HEADING.match(line)
        if heading:
            current = int(heading.group(1))
            parts[current] = []
            continue
        if current is None or not line or line.startswith("#"):
            continue
        spoken = SPOKEN_LINE.match(line)
        speaker, text = (spoken.group(1).strip(), spoken.group(2)) if spoken else (NARRATOR, line)
        text = ANSWER_CUE.sub("", text).replace("**", "").strip()
        if text:
            parts[current].append(Segment(speaker, text))
    return parts


def voice_for(part: int, speaker: str, table: dict | None = None) -> str:
    voices = (table or VOICES).get(part, {})
    if speaker not in voices:
        raise SystemExit(f"Part {part}: no voice for speaker {speaker!r}; add one to VOICES.")
    return voices[speaker]


async def record(part: int, segments: list[Segment], out: Path, table: dict | None = None,
                 rate: str = RATE) -> None:
    import edge_tts  # only needed when actually recording

    audio = bytearray()
    for segment in segments:
        stream = edge_tts.Communicate(segment.text, voice_for(part, segment.speaker, table), rate=rate).stream()
        async for chunk in stream:
            if chunk["type"] == "audio":
                audio.extend(chunk["data"])
    out.write_bytes(bytes(audio))


def record_all(transcript: Path, out_dir: Path, stem: str, table: dict | None = None, dry_run: bool = False,
               expected: Sequence[int] = (1, 2, 3, 4), rates: dict[int, str] | None = None) -> list[Path]:
    """Every part of a transcript to its own MP3; checks every speaker has a voice before recording any.

    `expected` are the part numbers the transcript must hold (an IELTS paper has four, a level check five) and
    `rates` the edge-tts speech rate of a part, by number, where it is not the normal one.
    """
    wanted = sorted(expected)
    parts = parse_transcript(transcript.read_text(encoding="utf-8"))
    if sorted(parts) != wanted:
        raise SystemExit(f"Expected Parts {wanted[0]}-{wanted[-1]} in the transcript, found {sorted(parts)}")
    for part, segments in parts.items():
        for segment in segments:
            voice_for(part, segment.speaker, table)
    if dry_run:
        for part, segments in parts.items():
            print(f"Part {part}: {len(segments)} segments")
            for segment in segments:
                print(f"  {segment.speaker} ({voice_for(part, segment.speaker, table)}): {segment.text[:70]}")
        return []
    out_dir.mkdir(parents=True, exist_ok=True)
    written = []
    for part, segments in parts.items():
        out = out_dir / stem.format(part)
        asyncio.run(record(part, segments, out, table, (rates or {}).get(part, RATE)))
        print(f"Part {part}: {out} ({out.stat().st_size // 1024} KB)")
        written.append(out)
    return written


def voices_from(path: Path) -> dict[int, dict[str, str]]:
    """voices.json of an AI-written set: {"1": {"Speaker": "en-GB-SoniaNeural"}, ...}."""
    import json

    return {int(part): table for part, table in json.loads(path.read_text(encoding="utf-8")).items()}


def rates_from(path: Path) -> dict[int, str]:
    """rates.json of an AI-written set, where it has one: {"1": "-25%", ...}; none when the file is missing."""
    import json

    if not path.is_file():
        return {}
    return {int(part): rate for part, rate in json.loads(path.read_text(encoding="utf-8")).items()}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--dry-run", action="store_true", help="print who says what, record nothing")
    parser.add_argument("--set-dir", type=Path,
                        help="an AI-written set folder (transcript.md, voices.json, and rates.json if it has one)")
    args = parser.parse_args()
    if args.set_dir:
        table = voices_from(args.set_dir / "voices.json")
        record_all(args.set_dir / "transcript.md", args.set_dir / "audio", "part-{}.mp3", table, args.dry_run,
                   expected=sorted(table), rates=rates_from(args.set_dir / "rates.json"))
    else:
        record_all(TRANSCRIPT, OUT, STEM, None, args.dry_run)


if __name__ == "__main__":
    main()
