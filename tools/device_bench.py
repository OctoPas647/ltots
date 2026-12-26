#!/usr/bin/env python3
"""LToTS on a real phone: battery, audio offload, wake locks and memory, and surviving a kill.

    python tools/device_bench.py --mode all --minutes 15
    python tools/device_bench.py --mode battery --minutes 30 --compare-ytm --out report.json

Needs only Python 3.8+ and adb. See tools/README.md for how to get numbers worth trusting (above
all: adb over Wi-Fi, since a phone on a USB cable is charging).

Everything Android prints is read by the parse_* functions, which take text and nothing else;
test_device_bench.py checks them against dumps in the format of Android 12 to 16. The formats are
those of AOSP: AudioFlinger's Threads.cpp / Tracks.cpp, PowerManagerService, BatteryStats and
BatteryUsageStats, MediaSessionRecord.
"""

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import time
from datetime import datetime

LTOTS = ("com.ltots.app", "com.ltots.app.debug")
YTM = "com.google.android.apps.youtube.music"
ACTIVITY = "com.ltots.app.MainActivity"  # The same class in the debug build.
SERVICE = "com.ltots.app.playback.PlaybackService"
GRACE_S = 45  # PlaybackService.PAUSE_GRACE_MS

KEY_HOME, KEY_PLAY, KEY_PAUSE, KEY_SLEEP, KEY_WAKE = 3, 126, 127, 223, 224

PASS, FAIL, CHECK, INFO = "PASS", "FAIL", "CHECK", "INFO"


class BenchError(Exception):
    """Something a person has to put right first (no phone, no music...)."""


# ==================================================================================================
# Reading what Android prints


def _num(text):
    try:
        return float(text.replace(",", ""))
    except (AttributeError, ValueError):
        return None


def parse_battery(text):
    """`dumpsys battery`. Phones leave out what they don't know; those are None."""
    out = {"level": None, "scale": 100, "voltage_mv": None, "charge_uah": None, "status": None,
           "temperature_c": None, "powered": False, "faked": "UPDATES STOPPED" in text}
    keys = {"level": "level", "scale": "scale", "voltage": "voltage_mv", "charge counter": "charge_uah",
            "status": "status", "temperature": "temperature_c"}
    seen = set()
    for line in text.splitlines():
        key, sep, value = line.strip().partition(":")
        key, value = key.strip().lower(), value.strip()
        if not sep:
            continue
        if key.endswith("powered") and value == "true":
            out["powered"] = True
        # Makers add their own sections below Android's, some with the same names: the first counts.
        elif key in keys and keys[key] not in seen and re.fullmatch(r"-?\d+", value):
            seen.add(keys[key])
            out[keys[key]] = int(value)
    if out["temperature_c"] is not None:
        out["temperature_c"] /= 10.0
    if not out["charge_uah"] or out["charge_uah"] < 0:  # 0 and -1: "not supported".
        out["charge_uah"] = None
    if out["voltage_mv"] and out["voltage_mv"] < 100:  # Some report whole volts.
        out["voltage_mv"] *= 1000
    return out


_THREAD = re.compile(r"^(Output|Input) thread \S+, name ([^,]*), tid -?\d+, type \d+ \((\w+)\):", re.M)
# Active  Client(pid/uid)  Session  Port  State  0xFlags. Android 12 prints the pid alone.
_TRACK = re.compile(r"^.*?\byes +(\d+)(?:/ *(\d+))? +\d+ +\d+ +\S+ +0x[0-9A-Fa-f]+ ", re.M)


def parse_audio_flinger(text):
    """The output threads of `dumpsys media.audio_flinger`, each with its active tracks."""
    heads = list(_THREAD.finditer(text))
    out = []
    for i, h in enumerate(heads):
        if h.group(1) != "Output":
            continue
        body = text[h.end():heads[i + 1].start() if i + 1 < len(heads) else len(text)]

        def field(pattern):
            m = re.search(pattern, body, re.M)
            return m.group(1) if m else None

        flags = field(r"^\s*AudioStreamOut: .*?flags 0x[0-9a-fA-F]+ \(([^)]*)\)") or ""
        rate = field(r"^\s*Sample rate: (\d+)")
        thread = {
            "name": h.group(2), "type": h.group(3), "standby": field(r"^\s*Standby: (\w+)") == "yes",
            "sample_rate": int(rate) if rate else None,
            "format": field(r"^\s*HAL format: 0x[0-9a-fA-F]+ \(([^)]*)\)"),
            "devices": field(r"^\s*Output devices?: (.*)$"), "flags": flags,
            "active": [{"pid": int(m.group(1)), "uid": int(m.group(2)) if m.group(2) else None} for m in _TRACK.finditer(body)],
        }
        thread["path"] = _path_of(thread["type"], flags)
        out.append(thread)
    return out


def _path_of(kind, flags):
    """How a thread's sound gets out: only "offload" is decoded by the audio chip by itself."""
    if kind == "OFFLOAD" or "COMPRESS_OFFLOAD" in flags:
        return "offload"
    if kind == "BIT_PERFECT" or "BIT_PERFECT" in flags:
        return "bit_perfect"
    if kind.startswith("MMAP"):
        return "mmap"
    if kind == "DIRECT" or re.search(r"\bAUDIO_OUTPUT_FLAG_DIRECT\b", flags):
        return "direct"
    return "mixer"


def app_audio(threads, uid, pids):
    """The output thread an app is playing through now, or None. [pids]: its processes."""
    playing = [t for t in threads if not t["standby"]
               and any(a["uid"] == uid if a["uid"] is not None else a["pid"] in pids for a in t["active"])]
    # During a crossfade or a switch there can be two: the one that costs more tells.
    order = ["mixer", "mmap", "direct", "bit_perfect", "offload"]
    return min(playing, key=lambda t: order.index(t["path"])) if playing else None


_WAKE = re.compile(r"^\s*(\w+_WAKE_LOCK|\?\?\?)\s+'(.*?)'(.*?)\(uid=(\d+)(?: pid=(\d+))?(?: ws=(.*))?\)\s*$", re.M)


def parse_power(text):
    """Wakefulness and the wake locks held now, from `dumpsys power`."""
    wakeful = re.search(r"^\s*mWakefulness=(\w+)", text, re.M)
    return {
        "wakefulness": wakeful.group(1) if wakeful else None,
        "locks": [{"level": m.group(1), "tag": m.group(2), "disabled": "DISABLED" in m.group(3), "long": " LONG" in m.group(3),
                   "uid": int(m.group(4)), "pid": int(m.group(5)) if m.group(5) else None} for m in _WAKE.finditer(text)],
    }


def app_locks(power, uid):
    """What an app itself keeps the phone awake with. (Disabled: Android ignores it for now.)"""
    return [l for l in power["locks"] if l["uid"] == uid and l["level"] == "PARTIAL_WAKE_LOCK" and not l["disabled"]]


def parse_duration_ms(text):
    """"1h 2m 3s 456ms" as Android writes it."""
    units = {"d": 86_400_000, "h": 3_600_000, "m": 60_000, "s": 1_000, "ms": 1}
    return sum(int(n) * units[u] for n, u in re.findall(r"(\d+)(ms|d|h|m|s)\b", text))


def uid_name(uid):
    """10234 is "u0a234" in batterystats."""
    user, app = divmod(uid, 100_000)
    return "u%da%d" % (user, app - 10_000) if app >= 10_000 else str(uid)


def parse_batterystats(text, uid):
    """The capacity and one app's share of `dumpsys batterystats` (since its last reset)."""
    name = uid_name(uid)
    out = {"capacity_mah": None, "computed_mah": None, "actual_mah": None, "uid_mah": None, "cpu_ms": None,
           "wakeup_alarms": {}, "partial_wakelocks_ms": {}, "screen_off_ms": None}
    m = re.search(r"^\s*Capacity: ([\d.,]+?), Computed drain: ([\d.,]+?), actual drain: ([\d.]+)", text, re.M)
    if m:
        out["capacity_mah"], out["computed_mah"], out["actual_mah"] = (_num(g) for g in m.groups())
    m = re.search(r"Estimated battery capacity: ([\d.]+)", text)
    if m and not out["capacity_mah"]:
        out["capacity_mah"] = _num(m.group(1))
    # "Uid u0a234: 12.3 ( cpu=..." until Android 11, "UID u0a234: 12.3 fg: ..." since.
    m = re.search(r"^\s*UID %s: ([\d.]+)" % name, text, re.M | re.I)
    if m:
        out["uid_mah"] = _num(m.group(1))
    m = re.search(r"^\s*Time on battery screen off: (.*?)\(", text, re.M)
    if m:
        out["screen_off_ms"] = parse_duration_ms(m.group(1))
    # The app's own block: from "  u0a234:" to the next line that isn't deeper in.
    m = re.search(r"^( *)%s:[ \t]*\r?\n((?:\1 +\S.*\r?\n?|[ \t]*\r?\n)*)" % name, text, re.M)
    block = m.group(2) if m else ""
    m = re.search(r"Total cpu time: u=(.*?)s=(.*)$", block, re.M)
    if m:
        out["cpu_ms"] = parse_duration_ms(m.group(1)) + parse_duration_ms(m.group(2))
    for m in re.finditer(r"^\s*Wakeup alarm (.*): (\d+) times\s*$", block, re.M):
        out["wakeup_alarms"][m.group(1)] = out["wakeup_alarms"].get(m.group(1), 0) + int(m.group(2))
    for m in re.finditer(r"^\s*Wake lock (.*?): .*?((?:\d+(?:ms|[dhms]) )+)partial\b", block, re.M):
        out["partial_wakelocks_ms"][m.group(1)] = parse_duration_ms(m.group(2))
    return out


def parse_ps(text):
    """`ps -A -o PID,UID,RSS,NAME`: name to pid, uid and memory (KB)."""
    out = {}
    for line in text.splitlines():
        p = line.split(None, 3)
        if len(p) == 4 and p[0].isdigit() and p[1].isdigit() and p[2].isdigit():
            out[p[3].strip()] = {"pid": int(p[0]), "uid": int(p[1]), "rss_kb": int(p[2])}
    return out


def app_processes(ps, package):
    """The two processes that matter: LToTS's screen and its player (either may be gone)."""
    return {"ui": ps.get(package), "playback": ps.get(package + ":playback")}


def parse_media_session(text, package):
    """An app's media session: {"playing", "state", "position_ms"}, or None without one."""
    best = None
    for block in re.split(r"(?m)^(?=\s*ownerPid=)", text)[1:]:
        if not re.search(r"^\s*package=%s\s*$" % re.escape(package), block, re.M):
            continue
        m = re.search(r"state=PlaybackState \{state=(?:[A-Z_]+\()?(\d+)\)?, position=(-?\d+)", block)
        found = {"state": int(m.group(1)) if m else 0, "position_ms": int(m.group(2)) if m else None}
        found["playing"] = found["state"] == 3
        if best is None or found["playing"]:
            best = found
    return best


def parse_meminfo(text):
    """TOTAL PSS / RSS in KB, from `dumpsys meminfo <pid>`."""
    pss = re.search(r"TOTAL PSS:\s+([\d,]+)", text) or re.search(r"^\s*TOTAL\s+([\d,]+)", text, re.M)
    rss = re.search(r"TOTAL RSS:\s+([\d,]+)", text)
    return {"pss_kb": int(_num(pss.group(1))) if pss else None, "rss_kb": int(_num(rss.group(1))) if rss else None}


def parse_proc_stat(text):
    """Processor time used so far, in ticks (100 a second), from /proc/<pid>/stat."""
    # The name is in brackets and may hold anything, brackets included.
    rest = text.rpartition(")")[2].split()
    return int(rest[11]) + int(rest[12]) if len(rest) > 12 and rest[11].isdigit() and rest[12].isdigit() else None


def parse_volume(text):
    m = re.search(r"volume is (\d+) in range \[(\d+)\.\.(\d+)\]", text)
    return int(m.group(1)) if m else None


# ==================================================================================================
# What it adds up to


def battery_drain(samples, capacity_mah):
    """mAh/h and %/h between the first and last sample ([{"t": seconds, "battery": ...}])."""
    out = {"hours": 0.0, "mah": None, "mah_per_h": None, "percent_per_h": None, "source": None, "reliable": False, "why": []}
    if len(samples) < 2:
        out["why"].append("fewer than two samples")
        return out
    first, last = samples[0], samples[-1]
    hours = out["hours"] = (last["t"] - first["t"]) / 3600.0
    if hours <= 0:
        out["why"].append("no time passed")
        return out
    charges = [s["battery"]["charge_uah"] for s in samples if s["battery"]["charge_uah"] is not None]
    levels = [s["battery"]["level"] for s in samples if s["battery"]["level"] is not None]
    a, b = first["battery"], last["battery"]
    if a["charge_uah"] is not None and b["charge_uah"] is not None and len(set(charges)) > 1:
        out["mah"] = (a["charge_uah"] - b["charge_uah"]) / 1000.0
        out["source"] = "charge counter"
        # A counter that has moved a few steps only says as much as one step is wide.
        if len(set(charges)) < 4:
            out["why"].append("the phone's charge counter moved only %d times: run it longer" % (len(set(charges)) - 1))
    elif a["level"] is not None and b["level"] is not None and capacity_mah:
        out["mah"] = (a["level"] - b["level"]) * capacity_mah / float(a["scale"] or 100)
        out["source"] = "battery level"
        if a["level"] - b["level"] < 3:
            out["why"].append("the battery level moved by less than 3%: run it longer")
    else:
        out["why"].append("the phone reports neither a charge counter nor its capacity")
        return out
    out["mah_per_h"] = out["mah"] / hours
    if capacity_mah:
        out["percent_per_h"] = 100.0 * out["mah_per_h"] / capacity_mah
    elif len(levels) > 1:
        out["percent_per_h"] = (levels[0] - levels[-1]) / hours
    if any(s["battery"]["powered"] for s in samples):
        out["why"].append("the phone was on a charger")
    if any(s["battery"]["faked"] for s in samples):
        out["why"].append("the battery readings were frozen (dumpsys battery unplug)")
    if out["mah"] < 0:
        out["why"].append("the battery gained charge")
    if any(s.get("awake") for s in samples):
        out["why"].append("the screen was on for part of it")
    if any(s.get("playing") is False for s in samples):
        out["why"].append("the music wasn't playing all the time")
    out["reliable"] = not out["why"]
    return out


def compare_drain(ltots, other, tolerance=0.05):
    """LToTS against another player: it has to use no more (within [tolerance])."""
    a, b = ltots.get("mah_per_h"), other.get("mah_per_h")
    if a is None or b is None or b <= 0:
        return {"verdict": CHECK, "difference_percent": None, "text": "no comparison: one of the two has no reading"}
    diff = 100.0 * (a - b) / b
    text = "LToTS %.0f mAh/h, YouTube Music %.0f mAh/h (%+.0f%%)" % (a, b, diff)
    if not (ltots["reliable"] and other["reliable"]):
        return {"verdict": CHECK, "difference_percent": diff, "text": text + ", but not a fair test: " + "; ".join(sorted(set(ltots["why"] + other["why"])))}
    return {"verdict": PASS if a <= b * (1 + tolerance) else FAIL, "difference_percent": diff, "text": text}


def offload_summary(samples):
    """How much of the playing time each path had."""
    paths = [s["audio"]["path"] for s in samples if s.get("audio")]
    counts = {p: paths.count(p) for p in sorted(set(paths))}
    formats = sorted({"%s %s Hz" % ((s["audio"]["format"] or "?").replace("AUDIO_FORMAT_", ""), s["audio"]["sample_rate"]) for s in samples if s.get("audio")})
    return {"samples": len(samples), "playing": len(paths), "paths": counts, "formats": formats,
            "offload_percent": 100.0 * counts.get("offload", 0) / len(paths) if paths else None}


def lock_summary(samples):
    """LToTS's wake locks, by what the phone was doing at the time."""
    out = {"offloaded_samples": 0, "processed_samples": 0, "while_offloaded": {}, "while_processed": {}, "longest_own_run": 0}
    run = 0
    for s in samples:
        audio = s.get("audio")
        if not audio:
            run = 0
            continue
        offloaded = audio["path"] == "offload"
        out["offloaded_samples" if offloaded else "processed_samples"] += 1
        where = out["while_offloaded" if offloaded else "while_processed"]
        tags = {l["tag"] for l in s["locks"]}
        for t in tags:
            where[t] = where.get(t, 0) + 1
        # Pre-rendering the next song may hold one for a moment; one that stays is a leak.
        run = run + 1 if offloaded and any(t.startswith("LToTS:") for t in tags) else 0
        out["longest_own_run"] = max(out["longest_own_run"], run)
    return out


def process_summary(samples):
    """Memory of both processes, and whether the player's stayed the same one."""
    play = [s["processes"]["playback"] for s in samples]
    ui = [s["processes"]["ui"] for s in samples]
    rss = [p["rss_kb"] for p in play if p]
    out = {"samples": len(samples), "playback_present": len(rss), "playback_pids": sorted({p["pid"] for p in play if p}),
           "playback_rss_mb": None, "playback_growth_mb": None, "ui_present": sum(1 for p in ui if p),
           "ui_rss_mb": round(max((p["rss_kb"] for p in ui if p), default=0) / 1024.0, 1)}
    if rss:
        out["playback_rss_mb"] = round(sorted(rss)[len(rss) // 2] / 1024.0, 1)
        third = max(1, len(rss) // 3)
        mid = lambda x: sorted(x)[len(x) // 2]
        out["playback_growth_mb"] = round((mid(rss[-third:]) - mid(rss[:third])) / 1024.0, 1)
    ticks = [(s["t"], s["cpu_ticks"], s["processes"]["playback"]["pid"]) for s in samples if s.get("cpu_ticks") is not None and s["processes"]["playback"]]
    out["cpu_percent"] = None
    if len(ticks) > 1 and ticks[0][2] == ticks[-1][2] and ticks[-1][0] > ticks[0][0]:
        out["cpu_percent"] = round((ticks[-1][1] - ticks[0][1]) / (ticks[-1][0] - ticks[0][0]), 2)  # 100 ticks/s: percent of one core
    return out


# ==================================================================================================
# The phone


class Adb:
    """One phone. Everything goes through here, so the tests can stand in for it."""

    def __init__(self, serial=None, exe=None):
        self.exe = exe or shutil.which("adb")
        if not self.exe:
            home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
            for name in ("adb.exe", "adb"):
                f = os.path.join(home, "platform-tools", name)
                if home and os.path.isfile(f):
                    self.exe = f
        if not self.exe:
            raise BenchError("adb wasn't found: install Android's platform-tools and put them on the PATH")
        self.serial = serial

    def _run(self, args, timeout):
        try:
            p = subprocess.run([self.exe] + args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
        except subprocess.TimeoutExpired:
            raise BenchError("adb didn't answer within %d s (%s)" % (timeout, " ".join(args[-2:])[:80]))
        return p.returncode, p.stdout.decode("utf-8", "replace").replace("\r\n", "\n"), p.stderr.decode("utf-8", "replace")

    def devices(self):
        _, out, _ = self._run(["devices"], 30)
        return [tuple(l.split("\t")[:2]) for l in out.splitlines()[1:] if "\t" in l]

    def choose(self):
        found = self.devices()
        ready = [s for s, state in found if state == "device"]
        if self.serial:
            if self.serial not in ready:
                raise BenchError("%s isn't connected (or not authorised). Connected: %s" % (self.serial, ", ".join(ready) or "none"))
        elif len(ready) == 1:
            self.serial = ready[0]
        elif ready:
            raise BenchError("several phones are connected, choose one with --serial: " + ", ".join(ready))
        elif any(state == "unauthorized" for _, state in found):
            raise BenchError("the phone hasn't allowed this computer yet: unlock it and accept \"Allow USB debugging\"")
        else:
            raise BenchError("no phone is connected: turn on USB or wireless debugging")
        return self.serial

    def shell(self, command, timeout=60):
        """The command's output. A phone that has gone is an error; a command that fails is not."""
        code, out, err = self._run(["-s", self.serial, "shell", command], timeout)
        if code != 0 and re.search(r"device .*(not found|offline|unauthorized)|no devices", err):
            raise BenchError("lost the phone: " + err.strip())
        return out

    @property
    def wireless(self):
        return ":" in (self.serial or "") or "_adb-tls-connect" in (self.serial or "")


# Several dumps in one go: each call to the phone wakes it.
SNAPSHOT = "; ".join([
    "echo @@battery", "dumpsys battery",
    "echo @@power", "dumpsys power | grep -E '_WAKE_LOCK|mWakefulness='",
    "echo @@media", "dumpsys media_session",
    "echo @@audio", "dumpsys media.audio_flinger",
    "echo @@ps", "ps -A -o PID,UID,RSS,NAME",
])


def split_sections(text):
    parts = re.split(r"(?m)^@@(\w+)[ \t]*\n", text)
    return dict(zip(parts[1::2], parts[2::2]))


class Bench:
    def __init__(self, adb, args, sleep=time.sleep, clock=time.monotonic, say=print, ask=input):
        self.adb, self.args, self.sleep, self.clock, self.say, self._ask = adb, args, sleep, clock, say, ask
        self.package, self.uid = None, None
        self.capacity_mah = None
        self.results = []
        self.report = {"tool": "tools/device_bench.py", "started": datetime.now().astimezone().isoformat(timespec="seconds"),
                       "mode": args.mode, "minutes": args.minutes, "device": {}, "checks": self.results}
        self._unplugged = False

    # ---- helpers ---------------------------------------------------------------------------------

    def check(self, area, verdict, text):
        self.results.append({"area": area, "verdict": verdict, "text": text})
        self.say("  [%-5s] %s: %s" % (verdict, area, text))

    def ask(self, text):
        """Has the person do something. Nobody there: go on, what follows is checked anyway."""
        self.say("\n>> " + text)
        if self.args.yes:
            return
        try:
            self._ask("   Press Enter when that's done... ")
        except EOFError:
            self.say("   (nobody to ask: going on)")

    def key(self, code):
        self.adb.shell("input keyevent %d" % code)

    def snapshot(self, package=None, uid=None, cpu=False):
        package, uid = package or self.package, uid or self.uid
        parts = split_sections(self.adb.shell(SNAPSHOT, timeout=90))
        ps = parse_ps(parts.get("ps", ""))
        pids = {p["pid"] for p in ps.values() if p["uid"] == uid}
        power = parse_power(parts.get("power", ""))
        media = parse_media_session(parts.get("media", ""), package)
        s = {"t": self.clock(), "battery": parse_battery(parts.get("battery", "")), "awake": power["wakefulness"] == "Awake",
             "locks": app_locks(power, uid), "audio": app_audio(parse_audio_flinger(parts.get("audio", "")), uid, pids),
             "media": media, "playing": bool(media and media["playing"]), "processes": app_processes(ps, package)}
        if cpu and s["processes"]["playback"]:
            s["cpu_ticks"] = parse_proc_stat(self.adb.shell("cat /proc/%d/stat 2>/dev/null" % s["processes"]["playback"]["pid"]))
        return s

    def until(self, seconds, ok, every=1.0):
        """Asks again and again until [ok] or the time is up; returns the last answer and how long it took."""
        start = self.clock()
        while True:
            r = ok()
            took = self.clock() - start
            if r or took >= seconds:
                return r, took
            self.sleep(every)

    # ---- the phone ---------------------------------------------------------------------------------

    def installed_uid(self, package):
        m = re.search(r"^package:%s uid:(\d+)" % re.escape(package), self.adb.shell("pm list packages -U %s" % package), re.M)
        return int(m.group(1)) if m else None

    def identify(self):
        self.adb.choose()
        prop = lambda p: self.adb.shell("getprop " + p).strip()
        wanted = (self.args.package,) if self.args.package else LTOTS
        for p in wanted:
            uid = self.installed_uid(p)
            if uid:
                self.package, self.uid = p, uid
                break
        if not self.uid:
            raise BenchError("LToTS isn't installed on this phone (looked for %s)" % ", ".join(wanted))
        version = re.search(r"versionName=(\S+)", self.adb.shell("dumpsys package %s | grep versionName" % self.package))
        self.capacity_mah = self.args.capacity or self.read_capacity()
        d = self.report["device"] = {
            "manufacturer": prop("ro.product.manufacturer"), "model": prop("ro.product.model"),
            "android": prop("ro.build.version.release"), "sdk": prop("ro.build.version.sdk"), "build": prop("ro.build.version.incremental"),
            "abi": prop("ro.product.cpu.abi"), "capacity_mah": self.capacity_mah, "package": self.package,
            "version": version.group(1) if version else None, "adb": "wireless" if self.adb.wireless else "cable",
        }
        # (Not the serial number: reports get shared.)
        self.say("%(manufacturer)s %(model)s, Android %(android)s (SDK %(sdk)s), %(package)s %(version)s, adb over %(adb)s" % d)
        self.say("Battery capacity: %s" % ("%.0f mAh" % self.capacity_mah if self.capacity_mah else "unknown (give it with --capacity)"))

    def read_capacity(self):
        """What the phone can really hold now, if it says; else what batterystats or its power profile assume."""
        m = re.match(r"\s*(\d{6,8})\s*$", self.adb.shell("cat /sys/class/power_supply/battery/charge_full 2>/dev/null"))
        if m:
            return int(m.group(1)) / 1000.0
        mah = parse_batterystats(self.adb.shell("dumpsys batterystats | grep -E 'Capacity:|battery capacity:'"), 10_000)["capacity_mah"]
        if mah:
            return mah
        m = re.search(r"battery\.capacity\D+([\d.]+)", self.adb.shell("dumpsys batterystats --power-profile 2>/dev/null"))
        return _num(m.group(1)) if m else None

    def start_music(self):
        """LToTS plays, or an error that says what to do."""
        if self.snapshot()["playing"]:
            return
        self.say("Starting LToTS and its last queue...")
        self.key(KEY_WAKE)
        self.adb.shell("am start -n %s/%s" % (self.package, ACTIVITY))
        self.sleep(4)
        self.key(KEY_PLAY)
        ok, _ = self.until(10, lambda: self.snapshot()["playing"], every=2)
        if not ok:
            self.ask("Unlock the phone, open LToTS and start a long playlist of songs stored on the phone.")
            ok, _ = self.until(20, lambda: self.snapshot()["playing"], every=2)
        if not ok:
            raise BenchError("LToTS isn't playing: start a playlist in it and run this again")

    def screen_off(self):
        self.key(KEY_SLEEP)
        ok, _ = self.until(10, lambda: parse_power(self.adb.shell("dumpsys power | grep mWakefulness="))["wakefulness"] != "Awake")
        if not ok:
            self.say("  (the screen is still on: turn it off with the power button)")

    def prepare_battery(self):
        """On a cable the phone charges: its battery can't be measured. Says so, and goes on with the rest."""
        b = parse_battery(self.adb.shell("dumpsys battery"))
        if b["powered"]:
            self.say("\n!! The phone is on a charger, so its battery drain can't be measured. For real numbers use adb\n"
                     "   over Wi-Fi with the cable out (tools/README.md). Carrying on with everything else.")
            # Batterystats and the phone's power saving only work "on battery"; undone at the end.
            self.adb.shell("dumpsys battery unplug")
            self._unplugged = True

    def restore(self):
        if self._unplugged:
            self._unplugged = False
            self.adb.shell("dumpsys battery reset")

    # ---- 1-3: a while with the screen off -------------------------------------------------------------

    def soak(self, package, uid, label):
        """Plays with the screen off for the time asked for, looking in now and then."""
        minutes, every = self.args.minutes, self.args.interval
        volume = parse_volume(self.adb.shell("cmd media_session volume --stream 3 --get"))
        self.screen_off()
        self.sleep(self.args.settle)
        # (Batterystats only: Android's battery page starts afresh, nothing else is lost.)
        self.adb.shell("dumpsys batterystats --reset")
        self.say("%s: %g minutes with the screen off, a look every %g s. Leave the phone alone." % (label, minutes, every))
        start = self.clock()
        samples = [self.snapshot(package, uid, cpu=True)]
        while self.clock() - start < minutes * 60 - 0.5:
            self.sleep(max(0.0, min(every - (self.clock() - samples[-1]["t"]), minutes * 60 - (self.clock() - start))))
            samples.append(self.snapshot(package, uid, cpu=True))
            s = samples[-1]
            self.say("  %5.1f min  battery %s%%  %s  %s" % (
                (s["t"] - start) / 60.0, s["battery"]["level"],
                ("%.1f mAh" % (s["battery"]["charge_uah"] / 1000.0)) if s["battery"]["charge_uah"] else "",
                s["audio"]["path"] if s["audio"] else ("playing, no output seen" if s["playing"] else "not playing")))
        stats = parse_batterystats(self.adb.shell("dumpsys batterystats", timeout=120), uid)
        return {"label": label, "package": package, "volume": volume, "samples": samples, "stats": stats,
                "drain": battery_drain(samples, self.capacity_mah or stats["capacity_mah"])}

    def judge_battery(self, leg):
        d, st = leg["drain"], leg["stats"]
        if d["mah_per_h"] is None:
            text = "no reading"
        else:
            text = "%.0f mAh/h" % d["mah_per_h"] + (", %.1f%%/h" % d["percent_per_h"] if d["percent_per_h"] is not None else "") + " (%s)" % d["source"]
        if st["uid_mah"] is not None and d["hours"]:
            text += "; Android puts %.1f mAh/h of it on %s itself" % (st["uid_mah"] / d["hours"], leg["label"])
        if d["why"]:
            text += ". Not reliable: " + "; ".join(d["why"])
        self.check("Battery, " + leg["label"], INFO if d["reliable"] else CHECK, text)

    def judge_offload(self, leg):
        o = self.report["offload"] = offload_summary(leg["samples"])
        if o["offload_percent"] is None:
            self.check("Audio offload", CHECK, "no sample caught LToTS playing")
            return
        others = ", ".join("%s %d" % kv for kv in o["paths"].items())
        text = "%.0f%% of %d samples on the audio chip (%s; %s)" % (o["offload_percent"], o["playing"], others, ", ".join(o["formats"]))
        if o["offload_percent"] >= self.args.min_offload:
            self.check("Audio offload", PASS, text)
        else:
            self.check("Audio offload", CHECK, text + ". Expected with an EQ, pitch, speed or a crossfade on, a format the chip can't decode, "
                                                       "or Bluetooth; otherwise look at Profile > Battery")

    def judge_locks(self, leg):
        k = self.report["wakelocks"] = lock_summary(leg["samples"])
        text = "while offloaded %s, while LToTS works on the sound %s" % (k["while_offloaded"] or "none", k["while_processed"] or "none")
        if k["longest_own_run"] >= 2:
            self.check("Wake locks, playing", FAIL, "one of LToTS's own stays although the audio chip plays by itself: " + text)
        elif not (k["offloaded_samples"] or k["processed_samples"]):
            self.check("Wake locks, playing", CHECK, "no sample caught LToTS playing")
        else:
            self.check("Wake locks, playing", PASS, text)

        p = self.report["processes"] = process_summary(leg["samples"])
        play = p["playback_pids"]
        text = ":playback %s MB (%+.1f MB over the run), %s%% of a core; the screen's process there in %d of %d samples%s" % (
            p["playback_rss_mb"], p["playback_growth_mb"] or 0, p["cpu_percent"], p["ui_present"], p["samples"],
            ", up to %s MB" % p["ui_rss_mb"] if p["ui_present"] else " (Android has taken it back)")
        if play:
            m = self.report["processes"]["meminfo"] = parse_meminfo(self.adb.shell("dumpsys meminfo %d" % play[-1]))
            if m["pss_kb"]:
                text += "; PSS %.0f MB" % (m["pss_kb"] / 1024.0)
        if p["playback_present"] < p["samples"] or len(play) != 1:
            self.check("Two processes", FAIL, "the player's process didn't last the run: pids %s. " % play + text)
        elif p["playback_growth_mb"] > 20 and p["playback_growth_mb"] > 0.25 * p["playback_rss_mb"]:
            self.check("Two processes", CHECK, "the player's memory keeps growing: " + text)
        else:
            self.check("Two processes", PASS, text)

        st = leg["stats"]
        hours = leg["drain"]["hours"] or 1
        alarms = sum(st["wakeup_alarms"].values())
        self.check("Wake-ups and processor", INFO, "%d alarms woke the phone %s; processor %s" % (
            alarms, st["wakeup_alarms"] or "", "%.1f min/h" % (st["cpu_ms"] / 60000.0 / hours) if st["cpu_ms"] is not None else "not reported"))

    def judge_paused(self):
        """Paused: every lock goes at once, the service after its grace."""
        self.key(KEY_PAUSE)
        left, _ = self.until(8, lambda: not self.snapshot()["locks"])
        locks = [l["tag"] for l in self.snapshot()["locks"]]
        self.check("Wake locks, paused", PASS if left else FAIL, "none" if left else "still held after a pause: %s" % locks)

    # ---- 4: killed --------------------------------------------------------------------------------------

    def service_runs(self):
        return "ServiceRecord{" in self.adb.shell("dumpsys activity services %s/%s" % (self.package, SERVICE))

    def kill_hard(self, pid):
        """SIGKILL, for which the app has to be debuggable or the phone rooted."""
        self.adb.shell("run-as %s kill -9 %d 2>/dev/null || su -c 'kill -9 %d' 2>/dev/null" % (self.package, pid, pid))

    def survival(self):
        out = self.report["kill"] = {}
        self.start_music()
        # Off the screen, so Android (and `am kill`) may take the screen's process.
        self.key(KEY_HOME)
        self.sleep(5)
        before = self.snapshot()
        player, ui = before["processes"]["playback"], before["processes"]["ui"]
        if not player:
            self.check("Screen's process killed", FAIL, "the music doesn't play in a process of its own")
            return
        if ui:
            self.adb.shell("am kill %s" % self.package)
            self.sleep(2)
            now = self.snapshot()["processes"]["ui"]
            if now and now["pid"] == ui["pid"]:
                self.kill_hard(ui["pid"])
                self.sleep(2)
                now = self.snapshot()["processes"]["ui"]
            killed = not now or now["pid"] != ui["pid"]
        else:
            killed = True  # Android already had.
        self.sleep(5)
        after = self.snapshot()
        same = bool(after["processes"]["playback"]) and after["processes"]["playback"]["pid"] == player["pid"]
        sounding = after["playing"] and after["audio"] is not None
        out["ui"] = {"killed": killed, "already_gone": not ui, "playback_survived": same, "still_sounding": sounding}
        if not same or not sounding:
            self.check("Screen's process killed", FAIL, "the music %s" % ("went silent" if same else "went with it"))
        elif not killed:
            self.check("Screen's process killed", CHECK, "Android wouldn't end it (a release build on a phone without root): nothing learned")
        else:
            self.check("Screen's process killed", PASS, "%s; :playback (pid %d) plays on" % ("ended" if ui else "Android had ended it already", player["pid"]))

        if self.args.force_kill_playback:
            self.kill_hard(player["pid"])
            self.sleep(2)
            gone = self.snapshot()["processes"]["playback"]
            if gone and gone["pid"] == player["pid"]:
                self.check("Player's process killed", CHECK, "not possible on this phone: needs the debug build or root")
                return
            position = None
        else:
            self.key(KEY_PAUSE)
            self.sleep(2)
            media = self.snapshot()["media"]
            position = media["position_ms"] if media else None
            self.say("  Paused. Waiting for the %d s grace to pass..." % GRACE_S)
            self.sleep(GRACE_S - 10)
            early = self.service_runs()
            stopped, _ = self.until(30, lambda: not self.service_runs(), every=2)
            out["grace"] = {"kept_during_grace": early, "service_stopped": stopped}
            self.check("Letting go after a pause", PASS if stopped else FAIL,
                       "the service %s" % ("stopped after its grace" if stopped else "still runs %d s after the pause" % (GRACE_S + 20)))
            # Without a service it's only a process Android keeps for later: this takes it, as Android would.
            self.adb.shell("am kill %s" % self.package)
            self.sleep(2)
            left = self.snapshot()["processes"]["playback"]
            if left and left["pid"] == player["pid"]:
                self.kill_hard(player["pid"])
                self.sleep(2)
                left = self.snapshot()["processes"]["playback"]
            if left and left["pid"] == player["pid"]:
                self.check("Cold start by the play button", CHECK if not stopped else FAIL, "Android won't end :playback although nothing plays")
                return

        # Play, as headphones send it.
        def back():
            s = self.snapshot()
            return s if s["playing"] and s["audio"] and s["processes"]["playback"] and s["processes"]["playback"]["pid"] != player["pid"] else None
        self.key(KEY_PLAY)
        s, took = self.until(20, back)
        out["resume"] = {"resumed": bool(s), "seconds": round(took, 1), "paused_at_ms": position, "position_ms": s["media"]["position_ms"] if s else None}
        if not s:
            self.check("Cold start by the play button", FAIL, "no music %d s after pressing play" % took)
        elif position is not None and s["media"]["position_ms"] is not None and s["media"]["position_ms"] < position - 1_000:
            self.check("Cold start by the play button", FAIL, "it plays, but from %.1f s instead of %.1f s" % (s["media"]["position_ms"] / 1000.0, position / 1000.0))
        else:
            self.check("Cold start by the play button", PASS, "a new :playback carries on within %.0f s%s" % (
                took, "" if position is None else ", from where it was (%.1f s)" % (position / 1000.0)))

    # ---- everything ----------------------------------------------------------------------------------------

    def run(self):
        mode = self.args.mode
        self.identify()
        try:
            if mode in ("all", "battery", "offload", "wakelocks"):
                self.prepare_battery()
                self.start_music()
                leg = self.soak(self.package, self.uid, "LToTS")
                self.report["ltots"] = plain_leg(leg)
                self.say("")
                if mode in ("all", "battery"):
                    self.judge_battery(leg)
                if mode in ("all", "offload"):
                    self.judge_offload(leg)
                if mode in ("all", "wakelocks"):
                    self.judge_locks(leg)
                    self.judge_paused()
            if mode in ("all", "kill"):
                self.say("")
                self.survival()
            # Last: from then on the play button is YouTube Music's.
            if self.args.compare_ytm and mode in ("all", "battery"):
                self.versus_ytm(leg)
        finally:
            self.restore()
        return self.results

    def versus_ytm(self, leg):
        uid = self.installed_uid(YTM)
        if not uid:
            self.check("Against YouTube Music", CHECK, "YouTube Music isn't installed")
            return
        self.key(KEY_PAUSE)
        self.key(KEY_WAKE)
        self.ask("Now the same with YouTube Music: open it and play the same songs, downloaded there too, at the same volume.")
        ok, _ = self.until(20, lambda: self.snapshot(YTM, uid)["playing"], every=2)
        if not ok:
            self.check("Against YouTube Music", CHECK, "it isn't playing")
            return
        other = self.soak(YTM, uid, "YouTube Music")
        self.report["youtube_music"] = plain_leg(other)
        self.say("")
        self.judge_battery(other)
        c = compare_drain(leg["drain"], other["drain"], self.args.tolerance / 100.0)
        if leg["volume"] != other["volume"]:
            c.update(verdict=CHECK, text=c["text"] + ", but the volume differed (%s and %s)" % (leg["volume"], other["volume"]))
        self.report["comparison"] = c
        self.check("Against YouTube Music", c["verdict"], c["text"])


def plain_leg(leg):
    """A run without what only the analysis needs."""
    out = {k: leg[k] for k in ("label", "package", "volume", "stats", "drain")}
    t0 = leg["samples"][0]["t"]
    out["samples"] = [{
        "minute": round((s["t"] - t0) / 60.0, 2), "level": s["battery"]["level"], "charge_uah": s["battery"]["charge_uah"],
        "voltage_mv": s["battery"]["voltage_mv"], "temperature_c": s["battery"]["temperature_c"], "playing": s["playing"],
        "path": s["audio"]["path"] if s["audio"] else None, "locks": [l["tag"] for l in s["locks"]],
        "playback_rss_kb": (s["processes"]["playback"] or {}).get("rss_kb"), "ui_rss_kb": (s["processes"]["ui"] or {}).get("rss_kb"),
    } for s in leg["samples"]]
    return out


def markdown(report):
    d = report["device"]
    cell = lambda x: str(x).replace("|", "\\|")
    lines = ["# LToTS on %s %s" % (d.get("manufacturer"), d.get("model")), "",
             "Android %s (SDK %s), %s %s, %s, mode `%s`, %g minutes" % (
                 d.get("android"), d.get("sdk"), d.get("package"), d.get("version"), report["started"], report["mode"], report["minutes"]), "",
             "| | Check | Result |", "| --- | --- | --- |"]
    lines += ["| %s | %s | %s |" % (c["verdict"], cell(c["area"]), cell(c["text"])) for c in report["checks"]]
    legs = [report[k] for k in ("ltots", "youtube_music") if k in report]
    if legs:
        shown = lambda x, f: f % x if x is not None else "?"
        lines += ["", "## Battery", "", "| | mAh/h | %/h | Read from | Reliable | Android's estimate for the app |", "| --- | --- | --- | --- | --- | --- |"]
        for l in legs:
            dr = l["drain"]
            own = l["stats"]["uid_mah"]
            lines.append("| %s | %s | %s | %s | %s | %s |" % (
                l["label"], shown(dr["mah_per_h"], "%.0f"), shown(dr["percent_per_h"], "%.1f"), dr["source"] or "?", "yes" if dr["reliable"] else "no",
                shown(own / dr["hours"] if own is not None and dr["hours"] else None, "%.1f mAh/h")))
    return "\n".join(lines) + "\n"


def write_report(report, out):
    base = out[:-5] if out.lower().endswith(".json") else out
    with open(base + ".json", "w", encoding="utf-8") as f:
        json.dump(report, f, indent=2, ensure_ascii=False)
    with open(base + ".md", "w", encoding="utf-8") as f:
        f.write(markdown(report))
    return base + ".json", base + ".md"


def arguments(argv=None):
    p = argparse.ArgumentParser(description="Measures LToTS on a real phone over adb. Exit code: 0 all fine, 1 something failed, "
                                            "2 couldn't run, 3 nothing failed but something needs a look.")
    p.add_argument("--mode", choices=("all", "battery", "offload", "wakelocks", "kill"), default="all")
    p.add_argument("--minutes", type=float, default=15, help="how long to play with the screen off (default 15; 30+ for battery)")
    p.add_argument("--interval", type=float, default=30, help="seconds between looks; each one wakes the phone (default 30)")
    p.add_argument("--settle", type=float, default=20, help="seconds between the screen going off and the first look (default 20)")
    p.add_argument("--compare-ytm", action="store_true", help="then the same with YouTube Music, side by side")
    p.add_argument("--tolerance", type=float, default=5, help="percent LToTS may use more than YouTube Music (default 5)")
    p.add_argument("--min-offload", type=float, default=80, help="percent of samples on the audio chip that count as fine (default 80)")
    p.add_argument("--force-kill-playback", action="store_true", help="kill the player while it plays instead of after a pause (debug build or root)")
    p.add_argument("--serial", help="which phone, if several are connected (adb devices)")
    p.add_argument("--package", help="LToTS's package (found by itself; the release build first)")
    p.add_argument("--capacity", type=float, help="battery capacity in mAh, if the phone doesn't say")
    p.add_argument("--yes", action="store_true", help="never wait for Enter")
    p.add_argument("--out", help="report file (default: ltots-bench-<date>.json, and .md next to it)")
    a = p.parse_args(argv)
    if a.minutes <= 0 or a.interval <= 0 or a.settle < 0:
        p.error("--minutes and --interval have to be more than 0")
    return a


def exit_code(results):
    verdicts = {r["verdict"] for r in results}
    return 1 if FAIL in verdicts else 3 if CHECK in verdicts or not results else 0


def main(argv=None):
    args = arguments(argv)
    for stream in (sys.stdout, sys.stderr):
        if hasattr(stream, "reconfigure"):
            stream.reconfigure(errors="replace")  # A Windows console may not know every letter.
    bench, stopped = None, None
    try:
        bench = Bench(Adb(args.serial), args)
        bench.run()
    except BenchError as e:
        stopped = str(e)
    except KeyboardInterrupt:
        stopped = "stopped by hand"
    if stopped:
        print("\n" + stopped, file=sys.stderr)
    if bench and (bench.results or bench.report.get("ltots")):
        if stopped:
            bench.report["stopped"] = stopped
        files = write_report(bench.report, args.out or datetime.now().strftime("ltots-bench-%Y%m%d-%H%M.json"))
        print("\n" + "\n".join("  [%-5s] %s" % (r["verdict"], r["area"]) for r in bench.results))
        print("\nReport: %s and %s" % files)
    return 2 if stopped else exit_code(bench.results)


if __name__ == "__main__":
    sys.exit(main())
