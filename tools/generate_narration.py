#!/usr/bin/env python3
"""
Makes the translated voice track (narration) for education videos with
Microsoft Azure AI Speech (official text-to-speech API).

For each video and language it reads the timed captions in
app/src/main/assets/education/<resource>_<lang>.json, speaks every caption
with an Azure neural voice, places each sentence at its caption time, and
saves one MP3 the same length as the video:
    app/src/main/res/raw/<resource>_<lang>.mp3
The app plays this MP3 with the video muted (see OfflineEducation.kt).

Setup (once):
    python3 -m venv ~/ttsenv && ~/ttsenv/bin/pip install lameenc
Set your own Azure Speech key in your terminal; never commit it:
    export AZURE_SPEECH_KEY="...your key..."
    export AZURE_SPEECH_REGION="eastasia"     # the region of your Speech resource
Run:
    ~/ttsenv/bin/python tools/generate_narration.py
        makes every track that was not yet made with Azure Speech.
        Safe to stop and run again: finished tracks are skipped.
    ~/ttsenv/bin/python tools/generate_narration.py --force lesson_xxx
        remakes the tracks of one video (e.g. after fixing its captions).

The free F0 tier allows 20 requests a minute (about 3-4 hours for all
41 videos). With a paid S0 resource you can go faster:
    export AZURE_SPEECH_PER_MINUTE=300

Only public education text is sent; never send patient data.
"""
import argparse
import http.client
import io
import json
import math
import os
import sys
import threading
import time
import urllib.error
import urllib.request
import wave
from concurrent.futures import ThreadPoolExecutor
from xml.sax.saxutils import escape

import lameenc

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main")
EDUCATION = os.path.join(ROOT, "assets", "education")
RAW = os.path.join(ROOT, "res", "raw")
CATALOG = os.path.join(EDUCATION, "catalog.json")

ENGINE = "azure-speech"
VOICES = {
    "ms": ("ms-MY", "ms-MY-YasminNeural"),
    "zh": ("zh-CN", "zh-CN-XiaoxiaoNeural"),
    "ta": ("ta-IN", "ta-IN-PallaviNeural"),
}
SAMPLE_RATE = 24000
OUTPUT_FORMAT = "riff-24khz-16bit-mono-pcm"
MAX_SPEED_UP = 60  # percent; sentences longer than their caption slot are spoken faster, up to this


class RateLimiter:
    """Keeps requests under the resource's per-minute limit, across threads."""

    def __init__(self, per_minute):
        self.per_minute = per_minute
        self.sent = []
        self.lock = threading.Lock()

    def wait(self):
        while True:
            with self.lock:
                now = time.time()
                self.sent = [t for t in self.sent if now - t < 60]
                if len(self.sent) < self.per_minute:
                    self.sent.append(now)
                    return
                pause = 60 - (now - self.sent[0]) + 0.2
            time.sleep(max(0.2, pause))


class Speech:
    def __init__(self, key, region, per_minute):
        self.url = f"https://{region}.tts.speech.microsoft.com/cognitiveservices/v1"
        self.key = key
        self.limit = RateLimiter(per_minute)
        self.characters = 0
        self.lock = threading.Lock()

    def speak(self, text, language, rate_percent):
        """Returns 16-bit mono PCM samples (bytes) at SAMPLE_RATE."""
        locale, voice = VOICES[language]
        rate = f"+{rate_percent}%" if rate_percent >= 0 else f"{rate_percent}%"
        ssml = (
            f'<speak version="1.0" xml:lang="{locale}">'
            f'<voice name="{voice}"><prosody rate="{rate}">{escape(text)}</prosody></voice></speak>'
        )
        headers = {
            "Ocp-Apim-Subscription-Key": self.key,
            "Content-Type": "application/ssml+xml",
            "X-Microsoft-OutputFormat": OUTPUT_FORMAT,
            "User-Agent": "education-narration",
        }
        for attempt in range(6):
            self.limit.wait()
            try:
                request = urllib.request.Request(self.url, data=ssml.encode("utf-8"), headers=headers)
                with urllib.request.urlopen(request, timeout=60) as response:
                    data = response.read()
                with self.lock:
                    self.characters += len(text)
                with wave.open(io.BytesIO(data), "rb") as audio:
                    return audio.readframes(audio.getnframes())
            except urllib.error.HTTPError as error:
                if error.code in (401, 403):
                    raise SystemExit(f"Azure Speech refused the key ({error.code}). Check AZURE_SPEECH_KEY and AZURE_SPEECH_REGION.")
                if error.code in (429, 500, 502, 503) and attempt < 5:
                    pause = int(error.headers.get("Retry-After") or 0) or 20 * (attempt + 1)
                    print(f"    busy ({error.code}), waiting {pause}s ...", flush=True)
                    time.sleep(pause)
                    continue
                raise RuntimeError(f"Azure Speech error {error.code}: {error.read().decode('utf-8', 'ignore')[:200]}")
            except (OSError, http.client.HTTPException) as error:  # network drop, reset or timeout: retry
                if attempt < 5:
                    time.sleep(10 * (attempt + 1))
                    continue
                raise RuntimeError(f"network error: {error}")


def trim_silence(pcm, threshold=300):
    """Cuts quiet padding at both ends so sentences fit their slot better."""
    samples = memoryview(pcm).cast("h")
    start, end = 0, len(samples)
    while start < end and abs(samples[start]) < threshold:
        start += 1
    while end > start and abs(samples[end - 1]) < threshold:
        end -= 1
    pad = int(SAMPLE_RATE * 0.04)
    return bytes(pcm[max(0, start - pad) * 2:min(len(samples), end + pad) * 2])


def build_track(speech, resource, language, duration_seconds):
    captions = json.load(open(os.path.join(EDUCATION, f"{resource}_{language}.json"), encoding="utf-8"))
    captions = [c for c in captions if c.get("text", "").strip()]
    if not captions:
        raise RuntimeError("no captions")
    last_end = max(c["end"] for c in captions) / 1000
    total_seconds = max(duration_seconds or 0, last_end + 1)
    timeline = bytearray(int(total_seconds * SAMPLE_RATE) * 2)
    cursor = 0  # sample index where the previous sentence finished

    for index, caption in enumerate(captions):
        start = int(caption["start"] / 1000 * SAMPLE_RATE)
        next_start = captions[index + 1]["start"] if index + 1 < len(captions) else int(total_seconds * 1000)
        slot = max(0.3, (next_start - caption["start"]) / 1000)

        pcm = trim_silence(speech.speak(caption["text"], language, 0))
        seconds = len(pcm) / 2 / SAMPLE_RATE
        if seconds > slot * 1.05:
            speed_up = min(MAX_SPEED_UP, math.ceil((seconds / slot - 1) * 100) + 5)
            pcm = trim_silence(speech.speak(caption["text"], language, speed_up))

        position = max(start, cursor)
        needed = (position * 2) + len(pcm)
        if needed > len(timeline):
            timeline.extend(bytearray(needed - len(timeline)))
        timeline[position * 2:position * 2 + len(pcm)] = pcm
        cursor = position + len(pcm) // 2

    encoder = lameenc.Encoder()
    encoder.set_bit_rate(64)
    encoder.set_in_sample_rate(SAMPLE_RATE)
    encoder.set_channels(1)
    encoder.set_quality(2)
    data = encoder.encode(bytes(timeline)) + encoder.flush()
    out_path = os.path.join(RAW, f"{resource}_{language}.mp3")
    with open(out_path, "wb") as out:
        out.write(data)
    return out_path, len(timeline) / 2 / SAMPLE_RATE


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--force", nargs="+", default=[], metavar="RESOURCE",
                        help="remake the tracks of these videos even if they were already made with Azure Speech")
    parser.add_argument("--parallel", type=int, default=3, help="how many tracks to make at the same time")
    args = parser.parse_args()

    key = os.environ.get("AZURE_SPEECH_KEY", "").strip()
    region = os.environ.get("AZURE_SPEECH_REGION", "").strip()
    if not key or not region:
        print("Set AZURE_SPEECH_KEY and AZURE_SPEECH_REGION first (see the top of this file).")
        return 1
    per_minute = int(os.environ.get("AZURE_SPEECH_PER_MINUTE", "18"))
    speech = Speech(key, region, per_minute)

    catalog = json.load(open(CATALOG, encoding="utf-8"))
    jobs = []
    for video in catalog:
        engines = video.get("narrationEngine") or {}
        for language in VOICES:
            done = engines.get(language) == ENGINE and os.path.exists(os.path.join(RAW, f"{video['resource']}_{language}.mp3"))
            if not done or video["resource"] in args.force:
                jobs.append((video, language))
    print(f"{len(jobs)} track(s) to make, {per_minute} requests a minute.", flush=True)

    save_lock = threading.Lock()
    failed = []

    def save_catalog():
        with open(CATALOG, "w", encoding="utf-8") as out:
            json.dump(catalog, out, ensure_ascii=False, indent=2)
            out.write("\n")

    def run(job):
        video, language = job
        resource = video["resource"]
        try:
            path, seconds = build_track(speech, resource, language, video.get("duration"))
        except Exception as error:
            failed.append(f"{resource} [{language}]: {error}")
            print(f"FAILED {resource} [{language}]: {error}", flush=True)
            return
        with save_lock:  # record each finished track at once, so a stopped run can continue
            narration = set(video.get("narration") or []) | {language}
            video["narration"] = [l for l in VOICES if l in narration]
            video["narrationVoices"] = {l: VOICES[l][1] for l in video["narration"]}
            video["narrationEngine"] = {**(video.get("narrationEngine") or {}), language: ENGINE}
            save_catalog()
        print(f"saved {os.path.basename(path)} ({seconds:.0f}s, {os.path.getsize(path) // 1024} KB)", flush=True)

    with ThreadPoolExecutor(max_workers=max(1, args.parallel)) as pool:
        list(pool.map(run, jobs))

    print(f"Done. {len(jobs) - len(failed)} track(s) made, {len(failed)} failed, "
          f"{speech.characters:,} characters sent.")
    if failed:
        print("Run the same command again to retry the failed tracks.")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
