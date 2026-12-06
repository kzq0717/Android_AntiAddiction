#!/usr/bin/env python3
"""
Synthesizes real offline English pronunciation MP3 files for all LEXICON words
and SOCIAL_PHRASES in build_content.py into app/src/main/assets/audio/en/.

Each output MP3 is normalized to universal MPEG-1 Layer III (44.1 kHz, mono, 64 kbps)
with 120 ms lead-in silence so Android TV / HDMI audio HALs never clip the opening syllable.
"""

from __future__ import annotations

import concurrent.futures
import subprocess
import sys
import tempfile
import urllib.parse
import urllib.request
from pathlib import Path

from build_content import LEXICON, SOCIAL_PHRASES


def synthesize_one(text: str, dest_path: Path) -> tuple[str, int]:
    dest_path.parent.mkdir(parents=True, exist_ok=True)
    if dest_path.exists() and dest_path.stat().st_size > 1000:
        return (dest_path.name, dest_path.stat().st_size)

    query = urllib.parse.urlencode(
        {
            "ie": "UTF-8",
            "client": "tw-ob",
            "tl": "en-US",
            "q": text,
        }
    )
    url = f"https://translate.google.com/translate_tts?{query}"
    req = urllib.request.Request(
        url,
        headers={
            "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
        },
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        raw_mp3 = resp.read()
    if len(raw_mp3) < 500:
        raise RuntimeError(f"TTS returned unexpectedly tiny payload ({len(raw_mp3)} bytes) for '{text}'")

    with tempfile.NamedTemporaryFile(suffix=".mp3", delete=False) as tmp:
        tmp.write(raw_mp3)
        tmp_path = Path(tmp.name)

    try:
        # Convert to universal 44.1 kHz mono MPEG-1 Layer III MP3 + 120ms lead-in silence for TV HDMI wake-up
        subprocess.run(
            [
                "ffmpeg",
                "-y",
                "-v",
                "error",
                "-i",
                str(tmp_path),
                "-af",
                "adelay=120|120,apad=pad_dur=0.12",
                "-ar",
                "44100",
                "-ac",
                "1",
                "-b:a",
                "64k",
                str(dest_path),
            ],
            check=True,
        )
    finally:
        tmp_path.unlink(missing_ok=True)

    return (dest_path.name, dest_path.stat().st_size)


def main() -> None:
    repo_root = Path(__file__).resolve().parent.parent
    assets_root = repo_root / "app" / "src" / "main" / "assets"

    jobs: list[tuple[str, Path]] = []
    for entry in LEXICON:
        word = entry[0]
        jobs.append((word, assets_root / "audio" / "en" / "word" / f"{word}.mp3"))
    for idx, entry in enumerate(SOCIAL_PHRASES):
        phrase = entry[0]
        jobs.append((phrase, assets_root / "audio" / "en" / "phrase" / f"phrase_{idx+1:03d}.mp3"))

    total_bytes = 0
    done = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        futures = {pool.submit(synthesize_one, text, path): (text, path) for text, path in jobs}
        for fut in concurrent.futures.as_completed(futures):
            text, path = futures[fut]
            name, size = fut.result()
            total_bytes += size
            done += 1
            if done % 20 == 0 or done == len(jobs):
                print(f"[{done}/{len(jobs)}] synthesized {name} ({size} bytes)")

    print(f"[PASS] Generated {done} offline MP3 audio files ({total_bytes / 1024:.1f} KB total).")


if __name__ == "__main__":
    main()
