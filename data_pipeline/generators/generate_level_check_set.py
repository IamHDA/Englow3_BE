#!/usr/bin/env python3
"""Write LEVEL_CHECK exam papers (the roadmap's level test) with an AI model, check them, and get them ready to load.

One paper = Reading (30 vocabulary and grammar questions, six at each of A1-C1), Listening (five short recordings,
four questions each, A1 to C1) and Speaking (Part 1-3), always to the same blueprint (level_check/blueprint.py), so
the papers a learner is given one after another are equally hard. One run writes --count papers:

    plan fresh topics (none from seeds/level_check/topics.json) -> write the five Reading blocks, the five
    Listening recordings and the Speaking tasks -> check each against level_check.rules, sending the problems
    back to the model until it is right (up to --attempts) -> build the paper exactly as the admin editor saves
    it -> optionally record the Listening audio (edge-tts, slower for the lower levels)

Output, in data_pipeline/output/level_check/<set>/ (git-ignored):
    paper.json  transcript.md  voices.json  rates.json  components.json  report.md  audio/part-N.mp3

    export IELTS_LLM_BASE_URL=<provider url> IELTS_LLM_API_KEY=<key> IELTS_LLM_MODEL=<model>
    python data_pipeline/generators/generate_level_check_set.py --count 5 --record

Then load them (the command is printed at the end): scripts/load_level_check.py creates each paper as a draft, attaches
the audio and sends it for review; an administrator approves it in the admin. Nothing is published by the scripts.
A component the model cannot get right is written to data_pipeline/rejects/level_check/<set>/ and that paper is
dropped (the others of the run are kept); the topics and question stems are only recorded when a whole paper passes.
--dry-run calls nothing: it shows the blueprint and the prompts that would be sent.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
from collections.abc import Callable
from datetime import UTC, datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
sys.path.insert(0, str(ROOT / "generators"))

from generate_ielts_set import Rejected, slugify, write  # noqa: E402  (the write -> check -> fix loop)
from ielts import topics as ielts_topics  # noqa: E402
from ielts.llm import OpenAiCompatible, Writer  # noqa: E402
from level_check import blueprint, build, history, prompts, rules, steps  # noqa: E402

OUTPUT = ROOT / "output" / "level_check"
REJECTS = ROOT / "rejects" / "level_check"
ENV = ("IELTS_LLM_BASE_URL", "IELTS_LLM_API_KEY", "IELTS_LLM_MODEL")  # the IELTS pipeline's, shared


class PaperRejected(Exception):
    """One paper could not be made right; `folder` holds what the model last said and the problems."""

    def __init__(self, folder: Path, component: str, problems: list[str]):
        super().__init__(f"{component} still failed: {len(problems)} problem(s); see {folder}")
        self.folder, self.component, self.problems = folder, component, problems


def _set_id(started: datetime, title: str, taken: Callable[[str], bool]) -> str:
    base = f"lc-{started:%Y%m%d-%H%M%S}-{slugify(title)}"
    candidate, n = base, 1
    while taken(candidate):
        n += 1
        candidate = f"{base}-{n}"
    return candidate


def _reject(folder: Path, component: str, problems: list[str], reply: dict | None) -> PaperRejected:
    folder.mkdir(parents=True, exist_ok=True)
    (folder / f"{component}.json").write_text(
        json.dumps({"problems": problems, "last_reply": reply}, indent=2, ensure_ascii=False), encoding="utf-8")
    return PaperRejected(folder, component, problems)


def generate(writer: Writer, out_root: Path = OUTPUT, rejects_root: Path = REJECTS,
             topics_registry: Path = history.TOPICS, stems_registry: Path = history.STEMS, attempts: int = 3,
             brief: str | None = None, now: datetime | None = None) -> Path:
    """One paper. Raises PaperRejected, writing nothing under out_root and recording nothing, when a component
    never passes."""
    started = now or datetime.now(UTC)
    log: list[str] = []
    memory = steps.Memory(ielts_topics.load(topics_registry), history.load_stems(stems_registry))
    components: dict[str, dict] = {}
    accepted: list[dict] = []
    plan: dict | None = None
    set_id: str | None = None
    try:
        for step in steps.STEPS:
            reply = write(writer, step, steps.messages(step, plan, memory, brief),
                          lambda r, s=step: steps.check(s, r, memory), attempts, log)
            components[step] = reply
            if step == steps.PLAN:
                plan = reply
                set_id = _set_id(started, plan["title"],
                                 lambda c: (out_root / c).exists() or (rejects_root / c).exists())
            else:
                found = steps.stems_of(step, reply)
                accepted += found
                memory.paper += [entry["stem"] for entry in found]
    except Rejected as rejected:
        folder = rejects_root / (set_id or f"lc-{started:%Y%m%d-%H%M%S}-unplanned")
        raise _reject(folder, rejected.component, rejected.problems, rejected.reply) from rejected

    assert plan is not None and set_id is not None
    reading = {level: components[f"reading-{level}"] for level in blueprint.LEVELS}
    listening = {level: components[f"listening-{level}"] for level in blueprint.LEVELS}
    paper = build.build_paper(plan["title"], reading, listening, components[steps.SPEAKING], set_id)
    problems = rules.check_paper(paper, [entry["stem"] for entry in memory.stems])
    if problems:  # a mistake in the builder, not the model: nothing to send back
        raise _reject(rejects_root / set_id, "paper", problems, paper)
    log.append("paper: blueprint, options, explanations, speaking tasks, points and clocks verified")
    folder = save_set(out_root / set_id, set_id, plan, reading, listening, components[steps.SPEAKING], paper, log,
                      started)
    ielts_topics.record(set_id, rules.topics_of(plan), topics_registry)
    history.record_stems(set_id, accepted, stems_registry)
    return folder


def save_set(folder: Path, set_id: str, plan: dict, reading: dict, listening: dict, speaking: dict, paper: dict,
             log: list[str], written: datetime) -> Path:
    """Write a checked paper's files: paper.json, transcript.md, voices.json, rates.json, components.json, report.md."""
    folder.mkdir(parents=True, exist_ok=True)
    title = paper["metadata"]["title"]
    (folder / "paper.json").write_text(json.dumps(paper, indent=2, ensure_ascii=False), encoding="utf-8")
    (folder / "transcript.md").write_text(build.transcript_markdown(title, listening), encoding="utf-8")
    (folder / "voices.json").write_text(json.dumps(build.voices(listening), indent=2), encoding="utf-8")
    (folder / "rates.json").write_text(json.dumps({str(n): r for n, r in build.rates().items()}, indent=2),
                                       encoding="utf-8")
    (folder / "components.json").write_text(json.dumps(
        {"plan": plan, "reading": reading, "listening": listening, "speaking": speaking}, indent=2,
        ensure_ascii=False), encoding="utf-8")
    (folder / "report.md").write_text(
        build.report_markdown(title, set_id, f"{written:%Y-%m-%d %H:%M}", plan, reading, listening, paper, log),
        encoding="utf-8")
    return folder


def record_listening(folder: Path) -> None:
    """The Listening audio of a written paper, one MP3 per recording, each at its level's speech rate."""
    from synthesize_ielts_trial_audio import rates_from, record_all, voices_from

    table = voices_from(folder / "voices.json")
    record_all(folder / "transcript.md", folder / "audio", "part-{}.mp3", table, expected=sorted(table),
               rates=rates_from(folder / "rates.json"))


def run(writer: Writer, count: int = 1, record: bool = False, recorder: Callable[[Path], None] = record_listening,
        **places) -> tuple[list[Path], list[PaperRejected]]:
    """`count` papers, one after another: each pass records its topics and stems, so the next paper avoids them.
    A paper that fails is set aside; the others are kept."""
    written: list[Path] = []
    rejected: list[PaperRejected] = []
    for n in range(1, count + 1):
        print(f"\nPaper {n} of {count}", flush=True)
        try:
            folder = generate(writer, **places)
        except PaperRejected as error:
            print(f"  rejected: {error}", flush=True)
            rejected.append(error)
            continue
        print(f"  written: {folder}", flush=True)
        written.append(folder)
        if record:
            try:
                recorder(folder)
            except Exception as error:  # the paper is fine; recording can be redone
                print(f"  recording failed ({error}); record it later with\n  python "
                      f"data_pipeline/generators/synthesize_ielts_trial_audio.py --set-dir {folder}", flush=True)
    return written, rejected


def dry_run(count: int, attempts: int, record: bool, brief: str | None) -> str:
    """What a run would do, without calling the model or writing a file: the blueprint and the prompts."""
    memory = steps.Memory(ielts_topics.load(history.TOPICS), history.load_stems(history.STEMS))
    placeholder = {"title": "(planned title)", "reading": [f"(topic for reading {lv})" for lv in blueprint.LEVELS],
                   "listening": [f"(topic for listening {lv})" for lv in blueprint.LEVELS],
                   "speaking": "(speaking theme)"}
    shown = [steps.PLAN, steps.READING[0], steps.LISTENING[0], steps.SPEAKING]
    configured = "set" if all(os.environ.get(k) for k in ENV) else "NOT set: " + ", ".join(
        k for k in ENV if not os.environ.get(k))
    lines = [
        blueprint.describe(), "",
        f"{count} paper(s), up to {attempts} attempts per component, {len(steps.STEPS)} components each "
        f"({len(steps.STEPS)} model calls at least per paper); record Listening: {'yes' if record else 'no'}.",
        f"Topics already used: {len(memory.topics)}; question stems already used: {len(memory.stems)}.",
        f"Model environment ({', '.join(ENV)}): {configured}.",
        f"Output: {OUTPUT}/<set>/   Rejects: {REJECTS}/<set>/", "",
        "Components, in order: " + ", ".join(steps.STEPS), "",
        "--- system prompt (sent with every component) ---", prompts.SYSTEM,
    ]
    for step in shown:
        user = steps.messages(step, None if step == steps.PLAN else placeholder, memory, brief)[1]["content"]
        lines += ["", f"--- {step}: the prompt (the others differ only in level and topic) ---", user]
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--count", type=int, default=1, help="how many papers to write (default 1)")
    parser.add_argument("--attempts", type=int, default=3, help="tries per component before giving up")
    parser.add_argument("--record", action="store_true", help="also record the Listening audio (edge-tts)")
    parser.add_argument("--dry-run", action="store_true", help="call nothing: show the blueprint and the prompts")
    parser.add_argument("--brief", help="what you want: topics, difficulty (the blueprint and the rules still apply)")
    args = parser.parse_args(argv)
    if args.count < 1 or args.attempts < 1:
        parser.error("--count and --attempts are at least 1")
    if args.dry_run:
        print(dry_run(args.count, args.attempts, args.record, args.brief))
        return 0

    written, rejected = run(OpenAiCompatible.from_env(), args.count, args.record, attempts=args.attempts,
                            brief=args.brief)
    print(f"\n{len(written)} of {args.count} paper(s) written, {len(rejected)} rejected.")
    if written:
        shown = []
        for folder in written:
            try:
                shown.append(str(folder.relative_to(ROOT.parent)))
            except ValueError:
                shown.append(str(folder))
        print("\nLoad them as drafts sent for review (with an admin token in ENGLOW_TOKEN):")
        print(f"  python scripts/load_level_check.py --base-url <backend> --set-dir {' '.join(shown)}")
        print("Then read every question and listen to every recording in the admin before approving: "
              "the model can still be wrong, and an approved paper goes straight to learners.")
        if not args.record:
            print("No audio yet: record it with --record, or "
                  "python data_pipeline/generators/synthesize_ielts_trial_audio.py --set-dir <set>.")
    return 1 if rejected else 0


if __name__ == "__main__":
    sys.exit(main())
