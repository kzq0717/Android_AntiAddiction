#!/usr/bin/env python3
"""
Automated CI Content Quality Gate for TV Guardian (V1.4 Multi-Subject: English, Chinese, Math).
Verifies:
1. content_manifest.json & audio_manifest.json SHA-256 checksums match actual files.
2. Every published question has exactly 4 distinct options and exactly 1 correct answer.
3. No audio path contains traversal ('..', leading '/', or '\\').
4. Every enabled subject (ENGLISH, CHINESE, MATH) across every grade 1..9 meets its strict
   30-question type quota without silent fallback.
"""

from __future__ import annotations

import hashlib
import json
import sqlite3
import sys
from pathlib import Path

SUBJECT_GRADE_QUOTAS: dict[str, dict[tuple[int, int], dict[str, int]]] = {
    "ENGLISH": {
        (1, 2): {
            "WORD_MEANING": 10,
            "SOCIAL_PHRASE": 8,
            "WORD_FILL": 4,
            "SPELLING_COMPLETION": 3,
            "SOUND_RECOGNITION": 2,
            "WORD_CLASS": 0,
            "LISTENING_MEANING": 3,
        },
        (3, 4): {
            "WORD_MEANING": 8,
            "SOCIAL_PHRASE": 6,
            "WORD_FILL": 5,
            "SPELLING_COMPLETION": 4,
            "SOUND_RECOGNITION": 2,
            "WORD_CLASS": 1,
            "LISTENING_MEANING": 4,
        },
        (5, 6): {
            "WORD_MEANING": 7,
            "SOCIAL_PHRASE": 5,
            "WORD_FILL": 5,
            "SPELLING_COMPLETION": 4,
            "SOUND_RECOGNITION": 3,
            "WORD_CLASS": 2,
            "LISTENING_MEANING": 4,
        },
        (7, 9): {
            "WORD_MEANING": 7,
            "SOCIAL_PHRASE": 5,
            "WORD_FILL": 5,
            "SPELLING_COMPLETION": 4,
            "SOUND_RECOGNITION": 4,
            "WORD_CLASS": 3,
            "LISTENING_MEANING": 2,
        },
    },
    "CHINESE": {
        (1, 2): {
            "CN_PINYIN": 10,
            "CN_IDIOM": 5,
            "CN_POETRY": 7,
            "CN_WORD_CHOICE": 5,
            "CN_LITERATURE": 3,
        },
        (3, 6): {
            "CN_PINYIN": 6,
            "CN_IDIOM": 8,
            "CN_POETRY": 6,
            "CN_WORD_CHOICE": 6,
            "CN_LITERATURE": 4,
        },
        (7, 9): {
            "CN_PINYIN": 5,
            "CN_IDIOM": 7,
            "CN_POETRY": 7,
            "CN_WORD_CHOICE": 5,
            "CN_LITERATURE": 6,
        },
    },
    "MATH": {
        (1, 2): {
            "MATH_ARITHMETIC": 14,
            "MATH_FRACTION_RATIO": 0,
            "MATH_EQUATION": 4,
            "MATH_GEOMETRY": 6,
            "MATH_WORD_PROBLEM": 6,
        },
        (3, 6): {
            "MATH_ARITHMETIC": 8,
            "MATH_FRACTION_RATIO": 6,
            "MATH_EQUATION": 4,
            "MATH_GEOMETRY": 6,
            "MATH_WORD_PROBLEM": 6,
        },
        (7, 9): {
            "MATH_ARITHMETIC": 5,
            "MATH_FRACTION_RATIO": 6,
            "MATH_EQUATION": 7,
            "MATH_GEOMETRY": 6,
            "MATH_WORD_PROBLEM": 6,
        },
    },
}


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def quota_for_subject_grade(subject: str, grade: int) -> dict[str, int]:
    for (lo, hi), quota in SUBJECT_GRADE_QUOTAS[subject].items():
        if lo <= grade <= hi:
            return quota
    raise ValueError(f"Unsupported subject/grade: {subject} {grade}")


def verify(content_dir: Path) -> None:
    manifest_path = content_dir / "content_manifest.json"
    audio_manifest_path = content_dir / "audio_manifest.json"
    db_path = content_dir / "content.db"

    for p in (manifest_path, audio_manifest_path, db_path):
        if not p.exists():
            raise SystemExit(f"[FAIL] Missing required content artifact: {p}")

    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if sha256_file(db_path) != manifest["databaseSha256"]:
        raise SystemExit("[FAIL] content.db SHA-256 mismatch against content_manifest.json")
    if sha256_file(audio_manifest_path) != manifest["audioManifestSha256"]:
        raise SystemExit("[FAIL] audio_manifest.json SHA-256 mismatch against content_manifest.json")

    conn = sqlite3.connect(str(db_path))
    cur = conn.cursor()

    # Check enabled subjects
    enabled_subjects = {
        row[0] for row in cur.execute("SELECT subject_code FROM Subject WHERE enabled = 1").fetchall()
    }
    for required_subject in ("ENGLISH", "CHINESE", "MATH"):
        if required_subject not in enabled_subjects:
            raise SystemExit(f"[FAIL] Subject {required_subject} is not enabled in content.db")

    # Check audio paths safety
    for audio_id, rel_path in cur.execute("SELECT audio_id, relative_path FROM AudioAsset"):
        if not rel_path or rel_path.startswith("/") or "\\" in rel_path or ".." in rel_path:
            raise SystemExit(f"[FAIL] Unsafe audio relative_path for {audio_id}: {rel_path}")

    # Check every published question has exactly 4 distinct options and exactly 1 correct answer
    questions = cur.execute(
        "SELECT question_id, subject_code, type_code, grade_min, grade_max, prompt_audio_id FROM Question WHERE status = 'PUBLISHED'"
    ).fetchall()
    if len(questions) != manifest["questionCount"]:
        raise SystemExit(
            f"[FAIL] Manifest questionCount ({manifest['questionCount']}) != DB published count ({len(questions)})"
        )

    audio_ids = {row[0] for row in cur.execute("SELECT audio_id FROM AudioAsset")}

    for qid, subj, type_code, gmin, gmax, audio_id in questions:
        if audio_id not in audio_ids:
            raise SystemExit(f"[FAIL] Question {qid} ({subj}) references missing audio_id {audio_id}")
        if not (1 <= gmin <= gmax <= 9):
            raise SystemExit(f"[FAIL] Question {qid} ({subj}) has invalid grade range {gmin}..{gmax}")
        opts = cur.execute(
            "SELECT option_text, is_correct FROM AnswerOption WHERE question_id = ?", (qid,)
        ).fetchall()
        if len(opts) != 4:
            raise SystemExit(f"[FAIL] Question {qid} ({subj}) has {len(opts)} options (expected 4)")
        texts = {o[0].strip().lower() for o in opts}
        if len(texts) != 4:
            raise SystemExit(f"[FAIL] Question {qid} ({subj}) has duplicate option texts")
        correct_cnt = sum(1 for o in opts if o[1] == 1)
        if correct_cnt != 1:
            raise SystemExit(f"[FAIL] Question {qid} ({subj}) has {correct_cnt} correct options (expected 1)")

    # Verify grade 1..9 quota satisfaction across all 3 subjects
    subject_totals: dict[str, int] = {}
    for subject in ("ENGLISH", "CHINESE", "MATH"):
        subject_totals[subject] = cur.execute(
            "SELECT COUNT(*) FROM Question WHERE subject_code = ? AND status = 'PUBLISHED'",
            (subject,),
        ).fetchone()[0]
        for grade in range(1, 10):
            quotas = quota_for_subject_grade(subject, grade)
            assert sum(quotas.values()) == 30, f"{subject} Grade {grade} quota sum != 30"
            for type_code, req in quotas.items():
                if req == 0:
                    continue
                avail = cur.execute(
                    """
                    SELECT COUNT(*) FROM Question
                    WHERE subject_code = ?
                      AND status = 'PUBLISHED'
                      AND type_code = ?
                      AND grade_min <= ? AND grade_max >= ?
                    """,
                    (subject, type_code, grade, grade),
                ).fetchone()[0]
                if avail < req:
                    raise SystemExit(
                        f"[FAIL] {subject} Grade {grade} type {type_code} has only {avail} questions, need >= {req}"
                    )

    conn.close()
    print(
        f"[PASS] Content gate passed: {len(questions)} validated questions "
        f"(ENGLISH={subject_totals['ENGLISH']}, CHINESE={subject_totals['CHINESE']}, MATH={subject_totals['MATH']}) "
        f"across Grades 1-9, SHA-256 verified."
    )


if __name__ == "__main__":
    repo_root = Path(__file__).resolve().parent.parent
    content_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else repo_root / "app" / "src" / "main" / "assets" / "content"
    verify(content_dir)
