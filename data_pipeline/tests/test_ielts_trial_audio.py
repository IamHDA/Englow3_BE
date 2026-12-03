"""The IELTS trial paper's transcript, split into who says what before it is recorded; and how the parts of any
paper (four for IELTS, five for a level check) are recorded, each at its own speech rate."""

from __future__ import annotations

import json
import sys
import types

import pytest
from generators.synthesize_ielts_trial_audio import (
    NARRATOR,
    RATE,
    TRANSCRIPT,
    Segment,
    parse_transcript,
    rates_from,
    record_all,
    voice_for,
    voices_from,
)

SAMPLE = """# Title

Notes before the first part are not spoken.

## Part 1 — A call

**Receptionist:** Can I take your name?
**Maria:** It's Maria Kowalski. **(Q1 Kowalski)**

## Part 2 — A talk

Welcome to the wood. **(Q11 B)** It opened in 1985.
"""


def test_speakers_lines_and_narration_are_split_without_answer_cues():
    parts = parse_transcript(SAMPLE)

    assert parts == {
        1: [
            Segment("Receptionist", "Can I take your name?"),
            Segment("Maria", "It's Maria Kowalski."),
        ],
        2: [Segment(NARRATOR, "Welcome to the wood. It opened in 1985.")],
    }


def test_every_speaker_of_the_real_transcript_has_a_voice():
    parts = parse_transcript(TRANSCRIPT.read_text(encoding="utf-8"))

    assert sorted(parts) == [1, 2, 3, 4]
    for part, segments in parts.items():
        assert segments, f"Part {part} has nothing to say"
        for segment in segments:
            assert voice_for(part, segment.speaker)
            assert "(Q" not in segment.text


# --- Recording a paper's parts: how many, and how fast ---------------------------------------------------

FIVE_PARTS = "\n".join(f"## Part {n} — Topic\n\n**Ann:** Line {n}.\n**Bob:** Reply {n}.\n" for n in range(1, 6))
VOICES = {n: {"Ann": "en-GB-SoniaNeural", "Bob": "en-US-GuyNeural"} for n in range(1, 6)}


@pytest.fixture
def edge(monkeypatch):
    """A stand-in for edge_tts that records what it was asked to say, at which rate, and returns two bytes."""
    asked = []

    class Communicate:
        def __init__(self, text, voice, rate="+0%"):
            asked.append({"text": text, "voice": voice, "rate": rate})

        async def stream(self):
            yield {"type": "WordBoundary"}
            yield {"type": "audio", "data": b"ab"}

    monkeypatch.setitem(sys.modules, "edge_tts", types.SimpleNamespace(Communicate=Communicate))
    return asked


def transcript_file(tmp_path, text=FIVE_PARTS):
    path = tmp_path / "transcript.md"
    path.write_text(text, encoding="utf-8")
    return path


def test_a_paper_of_five_recordings_is_recorded_when_five_are_expected(tmp_path, edge):
    written = record_all(transcript_file(tmp_path), tmp_path / "audio", "part-{}.mp3", VOICES, expected=range(1, 6))

    assert [p.name for p in written] == [f"part-{n}.mp3" for n in range(1, 6)]
    assert all(p.read_bytes() == b"abab" for p in written)  # a chunk for each of the two lines
    assert len(edge) == 10 and {call["rate"] for call in edge} == {RATE}


def test_the_ielts_default_still_wants_exactly_four_parts(tmp_path, edge):
    with pytest.raises(SystemExit, match=r"Expected Parts 1-4 in the transcript, found \[1, 2, 3, 4, 5\]"):
        record_all(transcript_file(tmp_path), tmp_path / "audio", "part-{}.mp3", VOICES)

    assert edge == [] and not (tmp_path / "audio").exists()


def test_a_part_with_a_rate_is_spoken_at_it_and_the_others_at_the_normal_one(tmp_path, edge):
    rates = {1: "-25%", 5: "+5%"}

    record_all(transcript_file(tmp_path), tmp_path / "audio", "part-{}.mp3", VOICES, expected=range(1, 6), rates=rates)

    by_part = {call["text"].split()[1].rstrip("."): call["rate"] for call in edge}
    assert by_part == {"1": "-25%", "2": RATE, "3": RATE, "4": RATE, "5": "+5%"}


def test_a_speaker_without_a_voice_stops_the_run_before_anything_is_recorded(tmp_path, edge):
    voices = {**VOICES, 3: {"Ann": "en-GB-SoniaNeural"}}

    with pytest.raises(SystemExit, match="Part 3: no voice for speaker 'Bob'"):
        record_all(transcript_file(tmp_path), tmp_path / "audio", "part-{}.mp3", voices, expected=range(1, 6))

    assert edge == [] and not (tmp_path / "audio").exists()


def test_a_dry_run_records_nothing(tmp_path, edge, capsys):
    written = record_all(transcript_file(tmp_path), tmp_path / "audio", "part-{}.mp3", VOICES, dry_run=True,
                         expected=range(1, 6))

    assert written == [] and edge == [] and not (tmp_path / "audio").exists()
    assert "Part 5: 2 segments" in capsys.readouterr().out


def test_voices_and_rates_are_read_from_the_set_folder_with_part_numbers_as_integers(tmp_path):
    (tmp_path / "voices.json").write_text(json.dumps({"1": {"Ann": "v"}, "2": {"Bob": "w"}}), encoding="utf-8")
    (tmp_path / "rates.json").write_text(json.dumps({"1": "-25%", "5": "+5%"}), encoding="utf-8")

    assert voices_from(tmp_path / "voices.json") == {1: {"Ann": "v"}, 2: {"Bob": "w"}}
    assert rates_from(tmp_path / "rates.json") == {1: "-25%", 5: "+5%"}


def test_a_set_without_rates_is_recorded_at_the_normal_rate(tmp_path):
    assert rates_from(tmp_path / "rates.json") == {}
