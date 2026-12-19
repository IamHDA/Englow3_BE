#!/usr/bin/env python3
"""Nạp một đề kiểm tra trình độ (exam LEVEL_CHECK) từ data_pipeline/level_check/<đề>.json vào bảng đề của app.

Đề LEVEL_CHECK là bài người học không thi chứng chỉ làm ở cuối mỗi giai đoạn lộ trình (và khi bấm "Kiểm tra trình
độ"). Backend đổi phần trăm điểm của từng kỹ năng ra trình độ CEFR theo bảng score_conversions không gắn chứng chỉ, rồi
gộp lại; cần cả READING (từ vựng, ngữ pháp, đọc hiểu) lẫn LISTENING mới có kết quả, SPEAKING thì tuỳ đề.

"learningPurpose" trong file đề (WORK, TRAVEL, ...; bỏ trống là đề chung) cho biết đề viết cho người học có mục đích
chính nào; backend ưu tiên đề đúng mục đích, không có thì dùng đề chung. Đề theo mục đích phải có số câu mỗi trình độ ở
từng kỹ năng giống hệt đề chung (level-check-v1), để cùng một bảng quy đổi đọc được mọi đề; bước kiểm tra sẽ chặn nếu lệch.

File nguồn giữ đáp án đúng ở vị trí "answer"; khi nạp, thứ tự lựa chọn được xếp lại (cố định theo id câu) để đáp án đúng
rải đều A-D trong mỗi kỹ năng. Audio phần nghe không tải lên ở đây: --groups ghi danh sách cho record_toeic_listening.py.

Không xoá gì: id sinh cố định từ khoá đề, chạy lại thì bỏ qua đề đã có.

Chạy:
    python generators/load_level_check_test.py --dry-run
    python generators/load_level_check_test.py --groups output/audio/level-check-v1-groups.json
    python generators/load_level_check_test.py --env-file ../.env                      # nạp bản nháp (DRAFT)
    python generators/load_level_check_test.py --dsn <postgres dsn> --status PUBLISHED

Thứ tự khi đưa lên: --groups, ghi âm và tải audio lên bucket `exams`, nạp đề DRAFT, quản trị viên xem lại rồi phát hành.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import random
import re
import sys
import uuid
from collections import Counter
from decimal import Decimal
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_PAPER = ROOT / "level_check" / "level-check-v1.json"
NAMESPACE = uuid.UUID("6b1f0c52-8e3a-4d7b-a9c4-1f2e5d8a7b36")
POINT = Decimal("1.0")
DIFFICULTY = {"A1": "EASY", "A2": "EASY", "B1": "MEDIUM", "B2": "HARD", "C1": "HARD", "C2": "HARD"}
SKILLS = ("READING", "LISTENING", "SPEAKING")
PURPOSES = ("COMMUNICATION", "WORK", "STUDY_ABROAD", "SCHOOL", "TRAVEL")
LETTER_REFERENCE = re.compile(r"\b(đáp án|phương án|lựa chọn|option|answer)\s+[A-D]\b", re.IGNORECASE)


def uid(*parts: str) -> str:
    return str(uuid.uuid5(NAMESPACE, "/".join(parts)))


def arrange(options: list[str], answer: int, position: int, seed: str) -> list[tuple[str, bool]]:
    """The options with the right one at `position`, the others shuffled the same way on every run."""
    distractors = [o for i, o in enumerate(options) if i != answer]
    random.Random(hashlib.sha256(seed.encode()).hexdigest()).shuffle(distractors)
    distractors.insert(position, options[answer])
    return [(o, o == options[answer]) for o in distractors]


def build(paper: dict) -> dict:
    """Rows for every table, in insert order. Pure: no database access."""
    exam_id = uid(paper["key"])
    rows: dict = {k: [] for k in ("sections", "parts", "sets", "questions", "options", "groups")}
    for s_order, section in enumerate(paper["sections"], 1):
        section_id = uid(exam_id, section["type"])
        position = 0
        count = 0
        for p_order, part in enumerate(section["parts"], 1):
            part_id = uid(section_id, "part", str(p_order))
            rows["parts"].append({"id": part_id, "exam_section_id": section_id, "order_no": p_order,
                                  "title": part["title"], "instruction": part.get("instruction")})
            for set_order, qset in enumerate(part["sets"], 1):
                set_id = uid(part_id, "set", str(set_order))
                rows["sets"].append({"id": set_id, "section_part_id": part_id, "order_no": set_order,
                                     "content": qset.get("content"), "audio_object_key": qset.get("audioKey")})
                if qset.get("recording"):
                    rows["groups"].append({"key": qset["audioKey"], **qset["recording"]})
                for q_order, q in enumerate(qset["questions"], 1):
                    question_id = uid(set_id, "question", str(q_order))
                    rows["questions"].append({
                        "id": question_id, "question_set_id": set_id, "question_type": "SINGLE_CHOICE",
                        "content": q["content"], "difficulty_level": DIFFICULTY[q["level"]],
                        "skill_type": section["type"], "question_category": part.get("category"),
                        "order_no": q_order, "max_raw_score": POINT, "explanation": q["explanation"],
                        "level": q["level"]})
                    for o_order, (content, correct) in enumerate(
                            arrange(q["options"], q["answer"], position % 4, question_id), 1):
                        rows["options"].append({"id": uid(question_id, str(o_order)), "question_id": question_id,
                                                "content": content, "order_no": o_order, "is_correct": correct,
                                                "explanation": None})
                    position += 1
                    count += 1
        rows["sections"].append({"id": section_id, "exam_id": exam_id, "section_type": section["type"],
                                 "order_no": s_order, "max_raw_score": POINT * count})
    # The paper's time is shared evenly by its sections (the last takes any odd seconds); the backend adds them back up.
    share, extra = divmod(paper["durationSeconds"], len(rows["sections"]))
    for i, s in enumerate(rows["sections"]):
        s["time_limit_seconds"] = share + (extra if i == len(rows["sections"]) - 1 else 0)
    total = sum((s["max_raw_score"] for s in rows["sections"]), Decimal("0"))
    rows["exam"] = {"id": exam_id, "title": paper["title"], "description": paper["description"],
                    "learning_purpose": paper.get("learningPurpose"),
                    "duration_seconds": paper["durationSeconds"], "max_raw_score": total,
                    "question_count": len(rows["questions"])}
    return rows


def check(rows: dict) -> list[str]:
    problems = []
    types = [s["section_type"] for s in rows["sections"]]
    if not {"READING", "LISTENING"} <= set(types) or len(set(types)) != len(types) or not set(types) <= set(SKILLS):
        problems.append(f"sections {types}: a level check needs READING and LISTENING once each (SPEAKING optional)")
    if rows["exam"]["learning_purpose"] not in (None, *PURPOSES):
        problems.append(f"learningPurpose {rows['exam']['learning_purpose']!r} is not one of {PURPOSES} (or null)")
    if len(rows["exam"]["title"]) > 100:
        problems.append("title is longer than 100 characters")
    for q in rows["questions"]:
        options = [o for o in rows["options"] if o["question_id"] == q["id"]]
        if len(options) != 4 or sum(o["is_correct"] for o in options) != 1:
            problems.append(f"{q['content']!r}: needs 4 options and exactly one correct")
        if len({o["content"].strip().lower() for o in options}) != len(options):
            problems.append(f"{q['content']!r}: duplicate option text")
        if not (q["explanation"] or "").strip():
            problems.append(f"{q['content']!r}: no explanation")
        elif LETTER_REFERENCE.search(q["explanation"]):
            problems.append(f"{q['content']!r}: the explanation names a letter, which the reordering changes")
    for s in rows["sections"]:
        sets = {r["id"] for r in rows["sets"] if r["section_part_id"] in
                {p["id"] for p in rows["parts"] if p["exam_section_id"] == s["id"]}}
        if s["section_type"] == "LISTENING":
            silent = [r for r in rows["sets"] if r["id"] in sets and not r["audio_object_key"]]
            if silent:
                problems.append(f"{len(silent)} listening set(s) without audioKey")
        right = Counter(o["order_no"] for o in rows["options"] if o["is_correct"] and
                        any(q["id"] == o["question_id"] and q["question_set_id"] in sets for q in rows["questions"]))
        if right and max(right.values()) - min(right.get(n, 0) for n in range(1, 5)) > 1:
            problems.append(f"{s['section_type']}: right answers are not spread across A-D: {dict(right)}")
    if rows["exam"]["learning_purpose"]:
        general = levels_by_skill(build(json.loads(DEFAULT_PAPER.read_text(encoding="utf-8"))))
        if levels_by_skill(rows) != general:
            problems.append(f"levels per skill {levels_by_skill(rows)} differ from the general paper's {general}: a "
                            "purpose paper must spread its questions over the levels the same way, so the same "
                            "conversions read it")
    keys = [g["key"] for g in rows["groups"]]
    if len(set(keys)) != len(keys):
        problems.append("two recordings share an audio key")
    return problems


def levels_by_skill(rows: dict) -> dict:
    """How many questions of each level every section holds."""
    out = {}
    for s in rows["sections"]:
        parts = {p["id"] for p in rows["parts"] if p["exam_section_id"] == s["id"]}
        sets = {r["id"] for r in rows["sets"] if r["section_part_id"] in parts}
        out[s["section_type"]] = dict(sorted(Counter(q["level"] for q in rows["questions"]
                                                     if q["question_set_id"] in sets).items()))
    return out


def summary(rows: dict) -> str:
    lines = [f"{rows['exam']['title']} ({rows['exam']['learning_purpose'] or 'đề chung'}): "
             f"{rows['exam']['question_count']} câu, tối đa {rows['exam']['max_raw_score']} "
             f"điểm, {rows['exam']['duration_seconds'] // 60} phút"]
    for s in rows["sections"]:
        parts = {p["id"] for p in rows["parts"] if p["exam_section_id"] == s["id"]}
        sets = {r["id"] for r in rows["sets"] if r["section_part_id"] in parts}
        levels = Counter(q["level"] for q in rows["questions"] if q["question_set_id"] in sets)
        lines.append(f"  {s['section_type']}: {sum(levels.values())} câu, "
                     + ", ".join(f"{k} {levels[k]}" for k in sorted(levels)))
    return "\n".join(lines)


def insert(cur, rows: dict, status: str, author_sql: str) -> bool:
    exam = rows["exam"]
    cur.execute("select 1 from exams where id = %s", (exam["id"],))
    if cur.fetchone():
        return False
    cur.execute(
        f"""insert into exams (id, title, description, exam_type, certificate_type, certificate_variant,
                        target_level, max_raw_score, pass_score, status,
                        created_by_user_id, published_at, learning_purpose)
                    values (%s, %s, %s, 'LEVEL_CHECK', null, null, null, %s, null, %s, ({author_sql}),
                            case when %s = 'PUBLISHED' then now() end, %s)""",
        (exam["id"], exam["title"], exam["description"], exam["max_raw_score"], status,
         status, exam["learning_purpose"]),
    )
    for r in rows["sections"]:
        cur.execute(
            """insert into exam_sections (id, exam_id, section_type, order_no, max_raw_score, is_scored_by_criteria,
                                          time_limit_seconds)
                       values (%(id)s, %(exam_id)s, %(section_type)s, %(order_no)s, %(max_raw_score)s, false,
                               %(time_limit_seconds)s)""",
            r,
        )
    for r in rows["parts"]:
        cur.execute(
            """insert into section_parts (id, exam_section_id, order_no, title, instruction)
                       values (%(id)s, %(exam_section_id)s, %(order_no)s, %(title)s, %(instruction)s)""",
            r,
        )
    for r in rows["sets"]:
        cur.execute(
            """insert into question_sets (id, section_part_id, order_no, content, audio_object_key)
                       values (%(id)s, %(section_part_id)s, %(order_no)s, %(content)s, %(audio_object_key)s)""",
            r,
        )
    for r in rows["questions"]:
        cur.execute(
            """insert into questions (id, question_set_id, question_type, content, difficulty_level,
                           skill_type, question_category, order_no, max_raw_score, explanation)
                       values (%(id)s, %(question_set_id)s, %(question_type)s, %(content)s, %(difficulty_level)s,
                           %(skill_type)s, %(question_category)s, %(order_no)s, %(max_raw_score)s, %(explanation)s)""",
            r,
        )
    for r in rows["options"]:
        cur.execute(
            """insert into question_options (id, question_id, content, order_no, is_correct, explanation)
                       values (%(id)s, %(question_id)s, %(content)s, %(order_no)s, %(is_correct)s, %(explanation)s)""",
            r,
        )
    return True


def dsn_from_env_file(path: str) -> str:
    """The backend's JDBC settings as a libpq DSN. Nothing read here is printed."""
    from urllib.parse import quote

    env = {}
    for line in open(path, encoding="utf-8").read().splitlines():
        if "=" in line and not line.startswith("#"):
            key, value = line.split("=", 1)
            env[key.strip()] = value.strip().strip('"')
    match = re.match(r"jdbc:postgresql://([^:/?]+):?(\d+)?/([^?]+)", env.get("DB_URL", ""))
    if not match:
        raise SystemExit("DB_URL trong file .env không phải JDBC PostgreSQL")
    user, password = quote(env.get("DB_USERNAME", ""), safe=""), quote(env.get("DB_PASSWORD", ""), safe="")
    sslmode = "disable" if match.group(1) in ("localhost", "127.0.0.1") else "require"
    return f"postgresql://{user}:{password}@{match.group(1)}:{match.group(2) or 5432}/{match.group(3)}?sslmode={sslmode}"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--paper", default=str(DEFAULT_PAPER), help="file đề nguồn (JSON)")
    parser.add_argument("--dsn", default=os.environ.get("LOAD_DSN"), help="postgres DSN (hoặc biến LOAD_DSN)")
    parser.add_argument("--env-file", help="đọc DB_URL, DB_USERNAME, DB_PASSWORD từ .env của backend")
    parser.add_argument("--schema", default="englow3")
    parser.add_argument("--status", default="DRAFT", choices=["DRAFT", "PUBLISHED"])
    parser.add_argument("--groups", help="ghi danh sách ghi âm cho record_toeic_listening.py rồi dừng")
    parser.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()

    rows = build(json.load(open(args.paper, encoding="utf-8")))
    problems = check(rows)
    print(summary(rows))
    if problems:
        print("\n".join(problems), file=sys.stderr)
        return 1
    if args.groups:
        Path(args.groups).parent.mkdir(parents=True, exist_ok=True)
        Path(args.groups).write_text(json.dumps(rows["groups"], ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"Đã ghi {len(rows['groups'])} bản ghi âm vào {args.groups}")
        return 0
    if args.dry_run:
        return 0
    if args.env_file:
        args.dsn = dsn_from_env_file(args.env_file)
    if not args.dsn:
        print("Thiếu --dsn, --env-file hoặc LOAD_DSN", file=sys.stderr)
        return 2
    if args.status == "PUBLISHED":
        print("Lưu ý: phát hành ngay chỉ khi audio phần nghe đã có trên bucket `exams`.")

    import psycopg2

    connection = psycopg2.connect(args.dsn)
    try:
        with connection, connection.cursor() as cur:
            cur.execute(f"set search_path = {args.schema}")
            added = insert(cur, rows, args.status,
                           "select id from users where role = 'ADMIN' order by created_at limit 1")
        print("Đã thêm đề." if added else "Đề đã có, bỏ qua.")
    finally:
        connection.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
