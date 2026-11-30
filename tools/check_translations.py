#!/usr/bin/env python3
"""
Finds app text that is not translated into all four languages
(English, Malay, Chinese, Tamil).

Run from the project folder:
    python3 tools/check_translations.py

It reports:
  1. AppLanguage.text(...) calls that only give English + Malay (or + Chinese),
     where the English text is also missing from TranslationCatalog.kt.
     These show English on the Chinese / Tamil screens.
  2. English sentences assigned straight to error / message fields without
     AppLanguage.text(...). These show English in every language.
     Add the comment "// i18n: <where it is translated>" to a line that is
     translated somewhere else, so the check skips it.

Exit code is 1 when anything is found, so it can be used before a build.
"""
import os
import re
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "java", "com", "vitalink", "app")
CATALOG = os.path.join(ROOT, "util", "TranslationCatalog.kt")

LITERAL = r'"((?:[^"\\]|\\.)*)"'
TWO_OR_THREE = re.compile(
    r'AppLanguage\.text\(\s*' + LITERAL + r'\s*,\s*' + LITERAL + r'(?:\s*,\s*' + LITERAL + r')?\s*\)'
)
# English sentence written straight into a user-facing field.
RAW_MESSAGE = re.compile(
    r'\b(error|message|syncMessage|okMessage|_msg\.value|onFailure)\s*[=(]\s*"([A-Z][a-z]+ [^"]{8,})"'
)


def catalog_keys():
    text = open(CATALOG, encoding="utf-8").read()
    zh_block = text[text.find("private val ZH"):text.find("private val TA")]
    ta_block = text[text.find("private val TA"):text.find("fun translate")]
    pair = re.compile(r'^\s*' + LITERAL + r'\s+to\s+', re.M)
    return set(pair.findall(zh_block)), set(pair.findall(ta_block))


def main():
    zh_keys, ta_keys = catalog_keys()
    problems = []
    for folder, _, files in os.walk(ROOT):
        for name in sorted(files):
            if not name.endswith(".kt") or name == "TranslationCatalog.kt":
                continue
            path = os.path.join(folder, name)
            text = open(path, encoding="utf-8").read()
            short = os.path.relpath(path, ROOT)
            for match in TWO_OR_THREE.finditer(text):
                english = match.group(1)
                has_zh = match.group(3) is not None or english in zh_keys
                if not has_zh or english not in ta_keys:
                    line = text.count("\n", 0, match.start()) + 1
                    problems.append(f"{short}:{line}: missing Chinese/Tamil: {english[:80]}")
            for match in RAW_MESSAGE.finditer(text):
                line_start = text.rfind("\n", 0, match.start()) + 1
                line_text = text[line_start:text.find("\n", match.start())]
                if "AppLanguage" in line_text or "LocalizedNotificationText" in line_text or "i18n:" in line_text:
                    continue
                line = text.count("\n", 0, match.start()) + 1
                problems.append(f"{short}:{line}: English only: {match.group(2)[:80]}")

    if problems:
        print("\n".join(problems))
        print(f"\n{len(problems)} text(s) need translation.")
        return 1
    print("All checked app text has English, Malay, Chinese and Tamil.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
