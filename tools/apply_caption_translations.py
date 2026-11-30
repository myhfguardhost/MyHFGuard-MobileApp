#!/usr/bin/env python3
"""
Writes the Malay, Chinese and Tamil caption files for every education video
from one translation file, so all videos are translated the same way.

Input:  tools/caption_translations/<resource>.json
        [ {"start": ms, "end": ms, "en": "...", "ms": "...", "zh": "...", "ta": "..."}, ... ]
        (made from tools/caption_sentences.json, one entry per English sentence)
Output: app/src/main/assets/education/<resource>_<lang>.json for ms, zh, ta
        and catalog.json updated to record the same source for every video.

English caption files and the videos are not changed.
"""
import json
import os
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
EDUCATION = os.path.join(ROOT, "app", "src", "main", "assets", "education")
TRANSLATIONS = os.path.join(ROOT, "tools", "caption_translations")
LANGUAGES = ("ms", "zh", "ta")
SOURCE = "translated-from-English-sentences"


def main():
    catalog_path = os.path.join(EDUCATION, "catalog.json")
    catalog = json.load(open(catalog_path, encoding="utf-8"))
    sentences = json.load(open(os.path.join(ROOT, "tools", "caption_sentences.json"), encoding="utf-8"))
    problems = []
    for video in catalog:
        resource = video["resource"]
        path = os.path.join(TRANSLATIONS, f"{resource}.json")
        if not os.path.exists(path):
            problems.append(f"{resource}: no translation file")
            continue
        rows = json.load(open(path, encoding="utf-8"))
        expected = sentences[resource]
        if [(r["start"], r["end"]) for r in rows] != [(s["start"], s["end"]) for s in expected]:
            problems.append(f"{resource}: sentence times do not match caption_sentences.json")
            continue
        missing = [(i, l) for i, r in enumerate(rows) for l in LANGUAGES if not str(r.get(l, "")).strip()]
        if missing:
            problems.append(f"{resource}: {len(missing)} empty translations, first {missing[0]}")
            continue
        for language in LANGUAGES:
            captions = [{"start": r["start"], "end": r["end"], "text": r[language].strip()} for r in rows]
            with open(os.path.join(EDUCATION, f"{resource}_{language}.json"), "w", encoding="utf-8") as out:
                json.dump(captions, out, ensure_ascii=False)
        video["captions"] = ["en", "ms", "zh", "ta"]
        video["captionSources"] = {language: SOURCE for language in LANGUAGES}
        video.pop("captionErrors", None)

    if problems:
        print("\n".join(problems))
        print("Nothing written to catalog.json. Fix the problems above and run again.")
        return 1
    with open(catalog_path, "w", encoding="utf-8") as out:
        json.dump(catalog, out, ensure_ascii=False, indent=2)
        out.write("\n")
    print(f"Wrote Malay, Chinese and Tamil captions for {len(catalog)} videos.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
