#!/usr/bin/env python3
"""
Makes the captions and translated voice for the client's education videos
(app/src/main/res/raw/edu_en_NN.mp4 and edu_ms_NN.mp4) with Microsoft Azure.

Three steps, run in this order (each one skips files it already made):
  1. transcribe  Azure AI Speech (fast transcription) turns the narration into timed captions:
                 English video -> assets/education/edu_NN_en.json
                 Malay video   -> assets/education/edu_NN_ms.json
  2. translate   Azure AI Translator turns the English captions into Chinese and Tamil,
                 keeping the English timing:
                 -> assets/education/edu_NN_zh.json and edu_NN_ta.json
  3. narrate     Azure AI Speech reads the Chinese and Tamil captions aloud at their caption times:
                 -> res/raw/edu_NN_zh.mp3 and edu_NN_ta.mp3
                 (uses build_track from generate_narration.py)
The app shows the captions under the video and, for Chinese and Tamil, can play the
translated voice with the English video muted (see OfflineEducation.kt).

Setup (once; ffmpeg is also needed: brew install ffmpeg):
    python3 -m venv ~/ttsenv && ~/ttsenv/bin/pip install lameenc
Set your own Azure keys in your terminal; never commit them:
    export AZURE_SPEECH_KEY="...your Speech key..."
    export AZURE_SPEECH_REGION="eastasia"            # region of your Speech resource
    # Fast transcription (step 1) only works in some regions, e.g. southeastasia (not eastasia).
    # If your Speech resource is in another region, make a second Speech resource in Southeast Asia
    # and give step 1 its own key (steps 3 keeps using AZURE_SPEECH_KEY):
    export AZURE_TRANSCRIBE_KEY="...Speech key of the Southeast Asia resource..."
    export AZURE_TRANSCRIBE_REGION="southeastasia"
    export AZURE_TRANSLATOR_KEY="...your Translator key..."
    export AZURE_TRANSLATOR_REGION="southeastasia"   # region of your Translator resource
Run (from the project folder):
    ~/ttsenv/bin/python tools/make_video_captions_azure.py            # all three steps
    ~/ttsenv/bin/python tools/make_video_captions_azure.py transcribe # one step only
    ~/ttsenv/bin/python tools/make_video_captions_azure.py narrate --force 03
        remakes the files of video 03 in that step (e.g. after fixing its captions by hand).

Only the public education videos and their text are sent to Azure; never send patient data.
"""
import argparse
import http.client
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from generate_narration import Speech, build_track  # noqa: E402

ROOT = os.path.join(HERE, "..", "app", "src", "main")
EDUCATION = os.path.join(ROOT, "assets", "education")
RAW = os.path.join(ROOT, "res", "raw")
LOCALES = {"en": "en-US", "ms": "ms-MY"}
TRANSLATE_TO = {"zh": "zh-Hans", "ta": "ta"}
NARRATE = ["zh", "ta"]
FFMPEG = next((p for p in ["/opt/homebrew/bin/ffmpeg", "/usr/local/bin/ffmpeg", "ffmpeg"] if p == "ffmpeg" or os.path.exists(p)))
FFPROBE = FFMPEG.replace("ffmpeg", "ffprobe")


def video_numbers():
    numbers = sorted(n[len("edu_en_"):-4] for n in os.listdir(RAW) if re.fullmatch(r"edu_en_\d+\.mp4", n))
    if not numbers:
        raise SystemExit(f"No edu_en_NN.mp4 videos found in {RAW}")
    return numbers


def caption_path(number, language):
    return os.path.join(EDUCATION, f"edu_{number}_{language}.json")


def save_captions(path, captions):
    os.makedirs(EDUCATION, exist_ok=True)
    with open(path, "w", encoding="utf-8") as out:
        json.dump(captions, out, ensure_ascii=False)


def need(env):
    value = os.environ.get(env, "").strip()
    if not value:
        raise SystemExit(f"Set {env} first (see the top of this file).")
    return value


def call(request, what):
    for attempt in range(6):
        try:
            with urllib.request.urlopen(request, timeout=300) as response:
                return json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as error:
            body = error.read().decode("utf-8", "ignore")[:300]
            if "not supported in this region" in body:
                raise SystemExit(f"{what}: this region does not support it. Make a Speech resource in "
                                 "Southeast Asia and set AZURE_TRANSCRIBE_KEY and AZURE_TRANSCRIBE_REGION=southeastasia "
                                 "(see the top of this file).")
            if error.code in (401, 403):
                raise SystemExit(f"Azure refused the key for {what} ({error.code}). Check the key and region. {body}")
            if error.code in (429, 500, 502, 503) and attempt < 5:
                pause = int(error.headers.get("Retry-After") or 0) or 20 * (attempt + 1)
                print(f"    busy ({error.code}), waiting {pause}s ...", flush=True)
                time.sleep(pause)
                continue
            raise RuntimeError(f"{what} error {error.code}: {body}")
        except (OSError, http.client.HTTPException) as error:  # network drop, reset or timeout: retry
            if attempt < 5:
                time.sleep(10 * (attempt + 1))
                continue
            raise RuntimeError(f"{what} network error: {error}")


# ---------- 1. transcribe ----------

def split_phrase(start, end, text):
    """Splits a long recognised phrase into caption-sized sentences, sharing its time by length."""
    parts = [p.strip() for p in re.split(r"(?<=[.!?。！？])\s+", text) if p.strip()]
    pieces = []
    for part in parts:
        while len(part) > 110 and ", " in part[40:]:  # very long sentence: cut at a comma
            cut = part.index(", ", 40) + 1
            pieces.append(part[:cut].strip())
            part = part[cut:].strip()
        pieces.append(part)
    total = sum(len(p) for p in pieces) or 1
    captions, cursor = [], start
    for piece in pieces:
        length = round((end - start) * len(piece) / total)
        captions.append({"start": cursor, "end": cursor + length, "text": piece})
        cursor += length
    if captions:
        captions[-1]["end"] = end
    return captions


# Malay recognition often capitalises ordinary words mid-sentence ("Dan", "Yang", "IA", "ITU", "PIL").
# These are lowered unless they start a sentence; names and medical abbreviations (ECG, MRI) are kept.
MALAY_LOWER = {w.lower() for w in """Dan Yang Hari IA ITU PIL APA MI Cara Dada Tanya Sup Cuba SOS AIS Kering Pam
    Betis Rebus Salah Gigi Siri Kari Pandan Kira Demi ISI Loya Ini Untuk Atau Anda Kami Kita Di Ke Dari Juga""".split()}


def tidy_malay(text):
    words = text.split(" ")
    for i in range(1, len(words)):
        core = re.sub(r"\W", "", words[i])
        if core.lower() in MALAY_LOWER and not words[i - 1].endswith((".", "?", "!")):
            words[i] = words[i].replace(core, core.lower())
    return " ".join(words)


def transcribe(audio_path, locale, key, region):
    url = f"https://{region}.api.cognitive.microsoft.com/speechtotext/transcriptions:transcribe?api-version=2024-11-15"
    boundary = uuid.uuid4().hex
    definition = json.dumps({"locales": [locale], "profanityFilterMode": "None"})
    with open(audio_path, "rb") as audio:
        data = audio.read()
    body = (
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"definition\"\r\n"
        f"Content-Type: application/json\r\n\r\n{definition}\r\n"
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"audio.wav\"\r\n"
        f"Content-Type: audio/wav\r\n\r\n"
    ).encode("utf-8") + data + f"\r\n--{boundary}--\r\n".encode("utf-8")
    request = urllib.request.Request(url, data=body, headers={
        "Ocp-Apim-Subscription-Key": key,
        "Content-Type": f"multipart/form-data; boundary={boundary}",
        "User-Agent": "education-captions",
    })
    result = call(request, "Azure Speech transcription")
    captions = []
    for phrase in result.get("phrases", []):
        start = int(phrase["offsetMilliseconds"])
        end = start + int(phrase["durationMilliseconds"])
        captions.extend(split_phrase(start, end, phrase.get("text", "").strip()))
    return captions


def step_transcribe(numbers, force):
    if os.environ.get("AZURE_TRANSCRIBE_KEY", "").strip():
        key, region = need("AZURE_TRANSCRIBE_KEY"), need("AZURE_TRANSCRIBE_REGION")
    else:
        key, region = need("AZURE_SPEECH_KEY"), need("AZURE_SPEECH_REGION")
    for number in numbers:
        for language, locale in LOCALES.items():
            out = caption_path(number, language)
            if os.path.exists(out) and number not in force:
                continue
            video = os.path.join(RAW, f"edu_{language}_{number}.mp4")
            with tempfile.TemporaryDirectory() as tmp:
                wav = os.path.join(tmp, "audio.wav")
                subprocess.run([FFMPEG, "-v", "error", "-y", "-i", video, "-vn", "-ac", "1", "-ar", "16000", wav], check=True)
                captions = transcribe(wav, locale, key, region)
            if language == "ms":
                captions = [{**c, "text": tidy_malay(c["text"])} for c in captions]
            save_captions(out, captions)
            print(f"saved {os.path.basename(out)} ({len(captions)} captions)", flush=True)


# ---------- 2. translate ----------

def translate(texts, key, region):
    url = "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&from=en" + \
          "".join(f"&to={code}" for code in TRANSLATE_TO.values())
    results = {language: [] for language in TRANSLATE_TO}
    for i in range(0, len(texts), 50):
        batch = texts[i:i + 50]
        request = urllib.request.Request(url, data=json.dumps([{"Text": t} for t in batch]).encode("utf-8"), headers={
            "Ocp-Apim-Subscription-Key": key,
            "Ocp-Apim-Subscription-Region": region,
            "Content-Type": "application/json",
            "User-Agent": "education-captions",
        })
        for item in call(request, "Azure Translator"):
            by_code = {t["to"]: t["text"] for t in item["translations"]}
            for language, code in TRANSLATE_TO.items():
                results[language].append(by_code[code])
    return results


def step_translate(numbers, force):
    key, region = need("AZURE_TRANSLATOR_KEY"), need("AZURE_TRANSLATOR_REGION")
    for number in numbers:
        todo = [l for l in TRANSLATE_TO if not os.path.exists(caption_path(number, l)) or number in force]
        if not todo:
            continue
        source = caption_path(number, "en")
        if not os.path.exists(source):
            print(f"skip {number}: run transcribe first", flush=True)
            continue
        english = json.load(open(source, encoding="utf-8"))
        translated = translate([c["text"] for c in english], key, region)
        for language in todo:
            captions = [{**c, "text": text} for c, text in zip(english, translated[language])]
            save_captions(caption_path(number, language), captions)
            print(f"saved {os.path.basename(caption_path(number, language))}", flush=True)


# ---------- 3. narrate ----------

def duration_seconds(video):
    out = subprocess.run([FFPROBE, "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", video],
                         check=True, capture_output=True, text=True).stdout.strip()
    return float(out)


def step_narrate(numbers, force, only=None):
    speech = Speech(need("AZURE_SPEECH_KEY"), need("AZURE_SPEECH_REGION"),
                    int(os.environ.get("AZURE_SPEECH_PER_MINUTE", "18")))
    for number in numbers:
        duration = duration_seconds(os.path.join(RAW, f"edu_en_{number}.mp4"))
        for language in (only or NARRATE):
            out = os.path.join(RAW, f"edu_{number}_{language}.mp3")
            if os.path.exists(out) and number not in force:
                continue
            if not os.path.exists(caption_path(number, language)):
                print(f"skip {number} [{language}]: run translate first", flush=True)
                continue
            path, seconds = build_track(speech, f"edu_{number}", language, duration)
            print(f"saved {os.path.basename(path)} ({seconds:.0f}s, {os.path.getsize(path) // 1024} KB)", flush=True)
    print(f"{speech.characters:,} characters sent to Azure Speech.")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("step", nargs="?", default="all", choices=["all", "transcribe", "translate", "narrate"])
    parser.add_argument("--force", nargs="+", default=[], metavar="NN", help="remake these video numbers, e.g. 03 11")
    parser.add_argument("--only", nargs="+", choices=NARRATE, help="narrate: only these voice languages, e.g. --only zh")
    args = parser.parse_args()
    numbers = video_numbers()
    force = {n.zfill(2) for n in args.force}
    if args.step in ("all", "transcribe"):
        step_transcribe(numbers, force)
    if args.step in ("all", "translate"):
        step_translate(numbers, force)
    if args.step in ("all", "narrate"):
        step_narrate(numbers, force, args.only)
    print("Done.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
