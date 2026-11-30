#!/usr/bin/env python3
"""
Translates the English caption sentences of every education video into
Malay, Chinese and Tamil with Microsoft Azure AI Translator (official API).

Input:  tools/caption_sentences.json   (made by merge_caption_sentences.py)
Output: tools/caption_translations/<resource>.json  (read by apply_caption_translations.py)

You need your own Azure Translator key (the free F0 tier gives 2 million
characters a month; all 41 videos need about 0.3 million).
Set the key in your own terminal; never commit it:
    export AZURE_TRANSLATOR_KEY="...your key..."
    export AZURE_TRANSLATOR_REGION="southeastasia"   # the region of your Translator resource
Then:
    python3 tools/translate_captions_azure.py

Only public education text is sent; never send patient data.
Videos already translated are skipped, so it is safe to run again.
"""
import json
import os
import sys
import time
import urllib.error
import urllib.request

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
SENTENCES = os.path.join(ROOT, "tools", "caption_sentences.json")
OUT_DIR = os.path.join(ROOT, "tools", "caption_translations")
ENDPOINT = "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&from=en&to=ms&to=zh-Hans&to=ta"
CODES = {"ms": "ms", "zh-Hans": "zh", "ta": "ta"}
BATCH = 50  # sentences per request (the API allows up to 1000 items / 50,000 characters)
# The free F0 tier allows about 33,000 characters a minute, and every target
# language counts, so one English character costs 3. Stay under the limit.
CHARS_PER_MINUTE = 24000
_sent = []  # (time, billed characters) of recent requests


def wait_for_quota(billed):
    while True:
        now = time.time()
        _sent[:] = [(t, n) for t, n in _sent if now - t < 60]
        if sum(n for _, n in _sent) + billed <= CHARS_PER_MINUTE or not _sent:
            _sent.append((now, billed))
            return
        time.sleep(max(1, 60 - (now - _sent[0][0]) + 1))


def translate(texts, key, region):
    body = json.dumps([{"Text": text} for text in texts]).encode("utf-8")
    headers = {
        "Ocp-Apim-Subscription-Key": key,
        "Ocp-Apim-Subscription-Region": region,
        "Content-Type": "application/json; charset=UTF-8",
    }
    wait_for_quota(sum(len(text) for text in texts) * len(CODES))
    for attempt in range(6):
        try:
            request = urllib.request.Request(ENDPOINT, data=body, headers=headers)
            with urllib.request.urlopen(request, timeout=60) as response:
                return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            if error.code in (429, 500, 503) and attempt < 5:
                pause = int(error.headers.get("Retry-After") or 0) or 30 * (attempt + 1)
                print(f"  busy ({error.code}), waiting {pause}s ...", flush=True)
                time.sleep(pause)
                continue
            raise SystemExit(f"Azure Translator error {error.code}: {error.read().decode('utf-8', 'ignore')[:300]}")


def main():
    key = os.environ.get("AZURE_TRANSLATOR_KEY", "").strip()
    region = os.environ.get("AZURE_TRANSLATOR_REGION", "").strip()
    if not key or not region:
        print("Set AZURE_TRANSLATOR_KEY and AZURE_TRANSLATOR_REGION first (see the top of this file).")
        return 1
    os.makedirs(OUT_DIR, exist_ok=True)
    sentences = json.load(open(SENTENCES, encoding="utf-8"))
    for resource, rows in sentences.items():
        out_path = os.path.join(OUT_DIR, f"{resource}.json")
        if os.path.exists(out_path):
            continue
        result = [dict(row) for row in rows]
        for start in range(0, len(rows), BATCH):
            chunk = rows[start:start + BATCH]  # about 4,000 characters
            answer = translate([row["en"] for row in chunk], key, region)
            for row, item in zip(result[start:start + BATCH], answer):
                for translation in item["translations"]:
                    row[CODES[translation["to"]]] = translation["text"]
        with open(out_path, "w", encoding="utf-8") as out:
            json.dump(result, out, ensure_ascii=False, indent=1)
        print(f"translated {resource} ({len(rows)} sentences)")
    print("Done. Next: python3 tools/apply_caption_translations.py")
    return 0


if __name__ == "__main__":
    sys.exit(main())
