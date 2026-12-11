#!/usr/bin/env python3
"""Generates res/values*/strings.xml and LabelMap.kt from tools/strings/*.py.

values/      = English (source language)
values-de/ … = German, Mandarin, Hindi, Spanish, French, Arabic, Bengali,
               Portuguese, Russian, Urdu – all complete.
The app name is not part of these files: each edition sets it in app/build.gradle.kts.
Checks: every key used in the Kotlin sources exists, every language has every key,
placeholders match the English source, no unknown keys.
"""
import os, re, sys, importlib.util

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app/src/main/res")
SRC = os.path.join(ROOT, "app/src/main/java")
LANGS = [("en", "values"), ("de", "values-de"), ("zh", "values-zh-rCN"), ("hi", "values-hi"), ("es", "values-es"), ("fr", "values-fr"),
         ("ar", "values-ar"), ("bn", "values-bn"), ("pt", "values-pt"), ("ru", "values-ru"), ("ur", "values-ur")]

def load(code):
    spec = importlib.util.spec_from_file_location(code, os.path.join(ROOT, "tools/strings", code + ".py"))
    m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m); return m.S

PH = re.compile(r"%(\d+)\$[sd]")

def esc(s):
    has_args = bool(PH.search(s))
    if not has_args: s = s.replace("%%", "%")
    s = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    s = s.replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"').replace("\n", "\\n")
    if s.startswith("@") or s.startswith("?"): s = "\\" + s
    return s, (not has_args and "%" in s)

def used_keys():
    keys = set()
    pats = [r'Msg\("([a-z][a-z0-9_]+)"', r'\b(?:kv|km)\("([a-z][a-z0-9_]+)"', r'R\.string\.([a-z][a-z0-9_]+)', r'\bt\("([a-z][a-z0-9_]+)"',
            r'"((?:dst|ns|exif|l|v|g|m|s|lvl|col|sheet|suffix|report|ui)_[a-z0-9_]+)"']
    for root, _, files in os.walk(SRC):
        for f in files:
            if f.endswith(".kt") and f != "LabelMap.kt":
                s = open(os.path.join(root, f), encoding="utf-8").read()
                for p in pats:
                    keys.update(m.group(1) for m in re.finditer(p, s))
    keys.update("s_" + x for x in ["summary", "info", "general", "filesystem", "xmp", "c2pa", "signatures", "images", "problems"])
    keys.update("lvl_" + x for x in ["info", "ok", "warn", "error", "muted", "highlight"])
    keys.update("v_docmdp_%d" % i for i in (1, 2, 3))
    keys.discard("app_name")  # set per edition in app/build.gradle.kts
    return {k for k in keys if not k.endswith("_")}

def main():
    en = load("en"); de = load("de")
    errors = []
    used = used_keys()
    for code, d in (("en", en), ("de", de)):
        missing = sorted(used - set(d))
        if missing: errors.append(f"{code}: fehlende Schlüssel {missing}")
    total = {}
    for code, folder in LANGS:
        d = en if code == "en" else de if code == "de" else load(code)
        total[code] = len(d)
        if code != "en":
            missing = sorted(set(en) - set(d))
            if missing: errors.append(f"{code}: {len(missing)} Übersetzungen fehlen, z. B. {missing[:5]}")
        for k, v in d.items():
            if k not in en: errors.append(f"{code}: unbekannter Schlüssel {k}")
            elif sorted(set(PH.findall(v))) != sorted(set(PH.findall(en[k]))): errors.append(f"{code}: Platzhalter {k}: {v!r} vs {en[k]!r}")
        os.makedirs(os.path.join(RES, folder), exist_ok=True)
        out = ['<?xml version="1.0" encoding="utf-8"?>', '<!-- generiert von tools/gen_strings.py – nicht von Hand bearbeiten -->',
               '<resources xmlns:tools="http://schemas.android.com/tools"' + (' tools:ignore="MissingTranslation"' if code == "en" else '') + '>']
        for k in sorted(d):
            v, nofmt = esc(d[k])
            out.append(f'    <string name="{k}"' + (' formatted="false"' if nofmt else '') + f'>{v}</string>')
        out.append("</resources>\n")
        open(os.path.join(RES, folder, "strings.xml"), "w", encoding="utf-8").write("\n".join(out))
    # LabelMap
    lm = ["package app.pdfinspector.app", "", "import app.pdfinspector.R", "",
          "/** Generiert von tools/gen_strings.py: Schlüssel → String-Ressource. */", "object LabelMap {",
          "    val ids: Map<String, Int> by lazy {", f"        HashMap<String, Int>({len(en) * 2}).apply {{"]
    for k in sorted(en):
        lm.append(f'            put("{k}", R.string.{k})')
    lm += ["        }", "    }", "}", ""]
    open(os.path.join(SRC, "app/pdfinspector/app/LabelMap.kt"), "w", encoding="utf-8").write("\n".join(lm))
    print("Schlüssel im Code:", len(used), "· Einträge je Sprache:", total)
    if errors:
        print("\n".join(errors)); sys.exit(1)
    print("OK")

if __name__ == "__main__":
    main()
