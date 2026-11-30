#!/usr/bin/env python3
"""
Joins the short English caption pieces of each education video into whole
sentences, keeping the start time of the first piece and the end time of the
last. Translating and speaking whole sentences reads much better than
translating half-sentence pieces one by one.

Writes tools/caption_sentences.json:
    { "<resource>": [ {"start": ms, "end": ms, "en": "..."}, ... ], ... }
"""
import json
import os
import re

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
EDUCATION = os.path.join(ROOT, "app", "src", "main", "assets", "education")
OUT = os.path.join(ROOT, "tools", "caption_sentences.json")

MAX_SENTENCE_MS = 12000   # never show one caption longer than this
MAX_GAP_MS = 1500         # a pause this long also ends a sentence


def clean(text):
    text = re.sub(r"\s+", " ", text.replace("\n", " ")).strip()
    text = re.sub(r"^\[[^\]]*\]\s*", "", text)  # [Music], [Applause]
    return text


def merge(pieces):
    sentences, current = [], None
    for piece in pieces:
        text = clean(piece["text"])
        if not text:
            continue
        if current and (piece["start"] - current["end"] > MAX_GAP_MS or piece["end"] - current["start"] > MAX_SENTENCE_MS):
            sentences.append(current)
            current = None
        if current is None:
            current = {"start": piece["start"], "end": piece["end"], "en": text}
        else:
            current["end"] = piece["end"]
            current["en"] += " " + text
        if re.search(r"[.?!…]['\"’”)]?$", text):
            sentences.append(current)
            current = None
    if current:
        sentences.append(current)
    return sentences


def main():
    catalog = json.load(open(os.path.join(EDUCATION, "catalog.json"), encoding="utf-8"))
    result = {}
    for video in catalog:
        resource = video["resource"]
        pieces = json.load(open(os.path.join(EDUCATION, f"{resource}_en.json"), encoding="utf-8"))
        result[resource] = merge(pieces)
    with open(OUT, "w", encoding="utf-8") as out:
        json.dump(result, out, ensure_ascii=False, indent=1)
    total = sum(len(v) for v in result.values())
    print(f"{len(result)} videos, {total} sentences, {sum(len(s['en']) for v in result.values() for s in v)} characters")


if __name__ == "__main__":
    main()
