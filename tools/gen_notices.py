#!/usr/bin/env python3
"""Writes app/src/main/assets/notices.txt, the licence texts the app's notices page shows offline.

Format: an entry starts with `§ key<TAB>title<TAB>licence`, its body
follows; `§= id` stands for a shared text (entries `§ #id`, deduplicated). Reads only this machine:
  - Rust crates linked into libfoxy.so: `cargo metadata` of core (foxy-ffi's dependency tree) and each crate's
    licence files in the cargo registry,
  - Go modules linked into libfoxyengines.so: `go version -m` on the built library, licence files in GOMODCACHE,
  - Android libraries: the release runtime classpath from Gradle and the licences in their POMs,
  - bundled assets: fonts (OFL), flag-icons (MIT), the globe's OpenStreetMap data (ODbL).
Run after a debug build: python -I tools/gen_notices.py (FOXY_CORE: the core checkout, default ../core)
"""
import json, os, re, subprocess, sys
from pathlib import Path

ANDROID = Path(__file__).resolve().parent.parent
CORE = Path(os.environ.get("FOXY_CORE", ANDROID.parent / "core")).resolve()
OUT = ANDROID / "app/src/main/assets/notices.txt"
HOME = Path.home()
CARGO = Path(os.environ.get("CARGO_HOME", HOME / ".cargo"))
GOMOD = Path(os.environ.get("GOMODCACHE", HOME / "go/pkg/mod"))
GRADLE = Path(os.environ.get("GRADLE_USER_HOME", HOME / ".gradle")) / "caches/modules-2/files-2.1"
LIC = re.compile(r"^(licen[cs]e|copying|copyright|notice|unlicense|ofl)", re.I)
texts: dict[str, str] = {}
out: list[str] = []


def ref(text: str) -> str:
    text = "\n".join(l.rstrip() for l in text.replace("\r\n", "\n").strip("\n").split("\n"))
    if any(l.startswith("§") for l in text.split("\n")):
        sys.exit("a licence line starts with §")
    return texts.setdefault(text, str(len(texts)))


def files(d: Path) -> list[Path]:
    return sorted(p for p in d.iterdir() if p.is_file() and LIC.match(p.name)) if d.is_dir() else []


def entry(key: str, title: str, lic: str, paths: list[Path], note: str = ""):
    out.append(f"§ {key}\t{title}\t{lic}")
    if note:
        out.append(note)
    for p in paths:
        out.append(f"§- {p.name}")
        out.append(f"§= {ref(p.read_text(encoding='utf-8', errors='replace'))}")
    if not paths and not note:
        sys.exit(f"no licence text for {key}")
    out.append("")


entry("foxy", "Foxy", "GPL-3.0", [], "Copyright © FoxyNet contributors. Foxy is free software: you can redistribute it and/or\n"
      "modify it under the terms of the GNU General Public License, version 3.\nSource: https://github.com/foxynetapp")

# Rust: the crates foxy-ffi links (normal dependencies, Android target)
meta = json.loads(subprocess.check_output(["cargo", "metadata", "--format-version", "1", "--filter-platform", "aarch64-linux-android"], cwd=CORE))
pk = {p["id"]: p for p in meta["packages"]}
nodes = {n["id"]: n for n in meta["resolve"]["nodes"]}
root = next(p["id"] for p in meta["packages"] if p["name"] == "foxy-ffi")
seen, todo = set(), [root]
while todo:
    i = todo.pop()
    if i in seen:
        continue
    seen.add(i)
    todo += [d["pkg"] for d in nodes[i]["deps"] if any(k["kind"] is None for k in d["dep_kinds"])]
for i in sorted(seen, key=lambda i: pk[i]["name"]):
    p = pk[i]
    if p["source"] is None:  # Foxy's own crates
        continue
    d = Path(p["manifest_path"]).parent
    entry(f"crate:{p['name']}", f"{p['name']} {p['version']}", p.get("license") or "see text", files(d), "" if files(d) else f"Licence: {p.get('license')}")

# Go: the modules inside the built engine library
so = next(ANDROID.glob("app/build/go/jniLibs/arm64-v8a/libfoxyengines.so"))
env = dict(os.environ, GOTOOLCHAIN="go1.26.0")
for line in subprocess.check_output(["go", "version", "-m", str(so)], env=env, text=True).splitlines():
    f = line.split()
    if len(f) >= 3 and f[0] in ("dep", "=>"):
        path, ver = f[1], f[2]
        esc = re.sub(r"[A-Z]", lambda m: "!" + m.group(0).lower(), path)
        d = GOMOD / f"{esc}@{ver}"
        fs = files(d) or files(d.parent)
        entry(f"go:{path}", f"{path} {ver}", "see text", fs, "" if fs else "Licence text not found in the module cache.")

# Android libraries: POM licences (Apache-2.0 for AndroidX, Kotlin, ZXing, Haze; JNA dual Apache-2.0/LGPL)
gradlew = str(ANDROID / ("gradlew.bat" if os.name == "nt" else "gradlew"))
deps = subprocess.check_output([gradlew, "-q", ":app:dependencies", "--configuration", "releaseRuntimeClasspath"], cwd=ANDROID, text=True)
arts = sorted({m.group(1) for m in re.finditer(r"--- ([\w.\-]+:[\w.\-]+):(?:[\w.\-]+ -> )?([\w.\-]+)", deps)})
names = []
for a in arts:
    g, n = a.split(":")
    poms = list((GRADLE / g / n).glob("*/*/*.pom"))
    lic = "Apache-2.0"
    if poms:
        t = poms[0].read_text(encoding="utf-8", errors="replace")
        m = re.search(r"<license>\s*<name>([^<]+)</name>", t)
        lic = m.group(1).strip() if m else lic
    names.append(f"{a} ({lic})")
entry("android", "Android libraries", "Apache-2.0 and others", [], "Linked into the app (licence per library, from its Maven POM):\n" + "\n".join(names) +
      "\nJNA is used under its Apache-2.0 option. The Apache License 2.0 text: https://www.apache.org/licenses/LICENSE-2.0")

# IKEv2 / L2TP: strongSwan and the OpenSSL from its vcpkg install (engines/ike/build.sh)
SWAN = ANDROID / "engines/ike/src"
if not (SWAN / "COPYING").is_file():
    sys.exit("engines/ike/src is missing: run engines/ike/build.sh first")
entry("strongswan", "strongSwan 6.1.0 (libstrongswan, libcharon, libipsec)", "GPL-2.0-or-later", [SWAN / "COPYING", SWAN / "LICENSE"],
      "IKEv2 and L2TP/IPsec. Used under GPLv3 as part of Foxy; Foxy's glue is in engines/ike/jni/foxy.")
entry("ike-openssl", "openssl", "Apache-2.0", [ANDROID / "engines/ike/vcpkg_arm64-v8a/arm64-android/share/openssl/copyright"])

entry("fonts", "Geist, Geist Mono, Vazirmatn", "OFL-1.1", [ANDROID / "third_party/fonts/Geist-OFL.txt", ANDROID / "third_party/fonts/Vazirmatn-OFL.txt"])
entry("flags", "flag-icons 7.6.0", "MIT", [ANDROID / "third_party/flag-icons/LICENSE"])
entry("geo", "Default geo files (geoip.dat, geosite.dat)", "GPL-3.0, CC-BY-SA-4.0, MIT", [], 'GeoIP and GeoSite data from XTLS/Xray-rules-dat (GPL-3.0), as shipped with Xray-core v26.11.9, bundled as\nassets/geo. GeoIP is based on IPinfo Lite (https://ipinfo.io/lite), CC BY-SA 4.0. GeoSite is based on\nv2fly/domain-list-community (MIT).')
entry("osm", "Country borders on the globe", "ODbL-1.0", [], "Map data © OpenStreetMap contributors, available under the Open Database Licence\n"
      "(https://opendatacommons.org/licenses/odbl/), via the country-boundaries crate.")

for text, i in texts.items():
    out.append(f"§ #{i}")
    out.append(text)
    out.append("")
OUT.parent.mkdir(parents=True, exist_ok=True)
OUT.write_text("\n".join(out), encoding="utf-8", newline="\n")
print(f"{OUT}: {len(out)} lines, {len(texts)} texts")
