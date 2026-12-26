"""Tests for device_bench.py: python -m unittest tools/test_device_bench.py

The dumps below follow the print statements of AOSP's Android 12 to 16 (see device_bench.py), with
the extras makers add. FakePhone puts them together into a phone that plays, sleeps, loses
processes and starts them again, so whole runs are tested without one.
"""

import contextlib
import io
import json
import os
import re
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import device_bench as db  # noqa: E402

UID = 10234
PID = 20101
UI_PID = 19876

# ---- dumpsys battery -------------------------------------------------------------------------------

BATTERY_PIXEL_16 = """Current Battery Service state:
  AC powered: false
  USB powered: false
  Wireless powered: false
  Dock powered: false
  Max charging current: 0
  Max charging voltage: 0
  Charge counter: 3187000
  status: 3
  health: 2
  present: true
  level: 67
  scale: 100
  voltage: 3987
  temperature: 281
  technology: Li-ion
  Charging state: 0
  Charging policy: 1
"""

BATTERY_ONEUI = """Current Battery Service state:
  AC powered: false
  USB powered: true
  Wireless powered: false
  Dock powered: false
  Max charging current: 500000
  Max charging voltage: 5000000
  Charge counter: 2801250
  status: 2
  health: 2
  present: true
  level: 71
  scale: 100
  voltage: 4102
  temperature: 312
  technology: Li-ion
  batteryMiscEvent: 0
  mSecPlugTypeSummary: 2
  LED Charging: true
  current now: 402
  charge counter: 0
  Adaptive Fast Charging Settings: true
"""

BATTERY_HYPEROS_12 = """Current Battery Service state:
  AC powered: false
  USB powered: false
  Wireless powered: false
  Max charging current: 0
  Max charging voltage: 0
  Charge counter: 0
  status: 3
  health: 2
  present: true
  level: 54
  scale: 100
  voltage: 3
  temperature: 300
  technology: Li-poly
"""


class Battery(unittest.TestCase):
    def test_pixel(self):
        b = db.parse_battery(BATTERY_PIXEL_16)
        self.assertEqual((67, 3987, 3187000, 3, 28.1, False, False),
                         (b["level"], b["voltage_mv"], b["charge_uah"], b["status"], b["temperature_c"], b["powered"], b["faked"]))

    def test_samsung_on_a_cable_with_its_own_lines(self):
        b = db.parse_battery(BATTERY_ONEUI)
        self.assertTrue(b["powered"])
        self.assertEqual(2801250, b["charge_uah"], "Android's own line, not Samsung's further down")

    def test_no_charge_counter(self):
        b = db.parse_battery(BATTERY_HYPEROS_12)
        self.assertIsNone(b["charge_uah"])
        self.assertEqual(3000, b["voltage_mv"])

    def test_frozen_by_dumpsys_battery_unplug(self):
        self.assertTrue(db.parse_battery(BATTERY_PIXEL_16.replace("state:\n", "state:\n  (UPDATES STOPPED -- use 'reset' to restart)\n", 1))["faked"])

    def test_nothing(self):
        self.assertIsNone(db.parse_battery("Can't find service: battery")["level"])


# ---- dumpsys media.audio_flinger ----------------------------------------------------------------------

TRACKS_12 = "Type     Id Active Client Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB  R dB  VS dB   Server FrmCnt  FrmRdy F Underruns  Flushed   Latency\n"
TRACKS_16 = ("Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db  L dB  R dB  VS dB  PortVol dB  PortMuted "
             "  Server FrmCnt  FrmRdy F Underruns  Flushed BitPerfect InternalMute   Latency\n")


def track_12(active, pid):
    return "         41 %7s %6d     497      83 A  0x000 01000000 00000003  44100  3   1  2     0     0     0     0  00A2B400  65536   65536 A         0        0  unavail\n" % (active, pid)


def track_16(active, pid, uid):
    return ("         57 %7s %7d/%7d    1033     141 A  0x000 01000000 00000003  44100  3   1  2     0     0     0     0            0      false 005D1C00 131072  131072 A         0 "
            "       0      false        false  181.33 t\n" % (active, pid, uid))


def thread(name, kind, code, flags, standby, tracks, header=TRACKS_16, fmt="0x1 (AUDIO_FORMAT_PCM_16_BIT)", rate=48000, devices="0x2 (AUDIO_DEVICE_OUT_SPEAKER)", active=None):
    n = tracks.count("\n")
    return """
Output thread 0xb400007c5d2f1a30, name %s, tid 1533, type %d (%s):
  I/O handle: 13
  Standby: %s
  Sample rate: %d Hz
  HAL frame count: 1024
  HAL format: %s
  HAL buffer size: 4096 bytes
  Channel count: 2
  Channel mask: 0x00000003 (front-left, front-right)
  Processing format: %s
  Processing frame size: 4 bytes
  Pending config events: none
  Output devices: %s
  Input device: 0 (AUDIO_DEVICE_NONE)
  Audio source: 0 (AUDIO_SOURCE_DEFAULT)
  Master volume: 1.000000
  Master mute: off
  Total writes: 88121
  Blocked in write: yes
  AudioStreamOut: 0xb400007c8d2a7f50 flags %s
  Frames written: 90235904
  Hal stream dump:
  Normal mixer raw underrun counters: partial=0 empty=0
  %d Tracks%s
""" % (name, code, kind, "yes" if standby else "no", rate, fmt, fmt, devices, flags, n,
       (" of which %d are active\n    " % (active if active is not None else tracks.count(" yes ")) + header + "".join("    " + l + "\n" for l in tracks.splitlines())) if n else "\n")


PRIMARY = "0x2 (AUDIO_OUTPUT_FLAG_PRIMARY)"
DEEP = "0x8 (AUDIO_OUTPUT_FLAG_DEEP_BUFFER)"
OFFLOAD = "0x31 (AUDIO_OUTPUT_FLAG_DIRECT|AUDIO_OUTPUT_FLAG_COMPRESS_OFFLOAD|AUDIO_OUTPUT_FLAG_NON_BLOCKING)"
INPUT = """
Input thread 0xb400007c5d2f9999, name AudioIn_66, tid 9999, type 3 (RECORD):
  I/O handle: 102
  Standby: no
  Sample rate: 48000 Hz
  1 Tracks of which 1 are active
    Active     Id Client(pid/uid) Session Port Id  S  Flags   Format Chn mask  SRate Source   Server FrmCnt FrmRdy Sil   Latency
        yes     12   20101/  10234    1033     141  A  0x000 00000001 0000000C  48000      1 00001000   3840      0   n
"""


def flinger(path, pid=PID, uid=UID):
    """The whole dump with LToTS on [path] ("" for silence)."""
    mine = track_16("yes", pid, uid)
    idle = track_16("no", 1501, 1000)
    text = "Libraries NOT loaded:\nAudioFlinger: ...\n" + thread("AudioOut_D", "MIXER", 0, PRIMARY, path != "mixer_primary", idle + (mine if path == "mixer_primary" else ""))
    text += thread("AudioOut_15", "MIXER", 0, DEEP, path != "mixer", mine if path == "mixer" else "")
    if path == "offload":
        text += thread("AudioOut_2D", "OFFLOAD", 4, OFFLOAD, False, mine, fmt="0x1000000 (AUDIO_FORMAT_MP3)", rate=44100)
    if path == "direct":
        text += thread("AudioOut_35", "DIRECT", 1, "0x1 (AUDIO_OUTPUT_FLAG_DIRECT)", False, mine, fmt="0x6 (AUDIO_FORMAT_PCM_24_BIT_PACKED)", rate=96000)
    return text + INPUT


class AudioFlinger(unittest.TestCase):
    def where(self, text, uid=UID, pids=(PID,)):
        a = db.app_audio(db.parse_audio_flinger(text), uid, set(pids))
        return a and a["path"]

    def test_offload(self):
        a = db.app_audio(db.parse_audio_flinger(flinger("offload")), UID, set())
        self.assertEqual(("offload", "OFFLOAD", "AUDIO_FORMAT_MP3", 44100), (a["path"], a["type"], a["format"], a["sample_rate"]))
        self.assertIn("COMPRESS_OFFLOAD", a["flags"])

    def test_every_path(self):
        for path in ("offload", "mixer", "direct"):
            self.assertEqual(path, self.where(flinger(path)))
        self.assertEqual("mixer", self.where(flinger("mixer_primary")))
        self.assertIsNone(self.where(flinger("")))

    def test_input_threads_dont_count(self):
        self.assertEqual({"AudioOut_D", "AudioOut_15"}, {t["name"] for t in db.parse_audio_flinger(flinger(""))})

    def test_someone_elses_music(self):
        self.assertIsNone(self.where(flinger("offload", pid=555, uid=10999)))
        # The same number as a pid means nothing when the dump says whose it is.
        self.assertIsNone(self.where(flinger("offload", pid=PID, uid=10999)))

    def test_android_12_only_has_the_pid(self):
        text = thread("AudioOut_25", "OFFLOAD", 4, OFFLOAD, False, track_12("yes", PID), header=TRACKS_12, fmt="0x1000000 (AUDIO_FORMAT_MP3)")
        self.assertEqual("offload", self.where(text))
        self.assertIsNone(self.where(text, pids=(1,)))

    def test_standby_or_paused_isnt_playing(self):
        self.assertIsNone(self.where(thread("AudioOut_2D", "OFFLOAD", 4, OFFLOAD, True, track_16("yes", PID, UID))))
        self.assertIsNone(self.where(thread("AudioOut_2D", "OFFLOAD", 4, OFFLOAD, False, track_16("no", PID, UID))))

    def test_a_crossfade_counts_as_the_dearer_one(self):
        both = flinger("offload") + thread("AudioOut_99", "MIXER", 0, DEEP, False, track_16("yes", PID, UID))
        self.assertEqual("mixer", self.where(both))

    def test_other_types(self):
        for kind, flags, path in (("SPATIALIZER", "0x4000 (AUDIO_OUTPUT_FLAG_SPATIALIZER)", "mixer"), ("BIT_PERFECT", "0x20000 (AUDIO_OUTPUT_FLAG_BIT_PERFECT)", "bit_perfect"),
                                  ("MMAP_PLAYBACK", "0x10001 (AUDIO_OUTPUT_FLAG_DIRECT|AUDIO_OUTPUT_FLAG_MMAP_NOIRQ)", "mmap"), ("DUPLICATING", "0 (AUDIO_OUTPUT_FLAG_NONE)", "mixer")):
            self.assertEqual(path, self.where(thread("AudioOut_1", kind, 9, flags, False, track_16("yes", PID, UID))), kind)


# ---- dumpsys power --------------------------------------------------------------------------------------

POWER = """POWER MANAGER (dumpsys power)

Power Manager State:
  mWakefulness=Asleep
  mWakefulnessChanging=false

Wake Locks: size=5
  PARTIAL_WAKE_LOCK                 'ExoPlayer:WakeLockManager' ACQ=-12m4s210ms LONG (uid=10234 pid=20101)
  PARTIAL_WAKE_LOCK                 'AudioMix' ACQ=-12m4s190ms LONG (uid=1041 pid=1502 ws=WorkSource{10234})
  PARTIAL_WAKE_LOCK              'LToTS:room' DISABLED ACQ=-3s (uid=10234 pid=20101)
  PARTIAL_WAKE_LOCK              'LToTS:prerender' ACQ=-3s2ms (uid=10234 pid=20101 ws=WorkSource{10234 com.ltots.app})
  SCREEN_BRIGHT_WAKE_LOCK        'WindowManager/displayId:0' ON_AFTER_RELEASE ACQ=-1s (uid=1000 pid=1700 ws=WorkSource{10234})

Suspend Blockers: size=7
  PowerManagerService.WakeLocks: ref count=1 [LONG: (12-26 14:00:00.000)]
"""


class Power(unittest.TestCase):
    def test_locks(self):
        p = db.parse_power(POWER)
        self.assertEqual("Asleep", p["wakefulness"])
        self.assertEqual(5, len(p["locks"]))
        self.assertEqual(["ExoPlayer:WakeLockManager", "LToTS:prerender"], [l["tag"] for l in db.app_locks(p, UID)],
                         "its own, held now; not Android's on its behalf, not a disabled one")
        self.assertTrue(p["locks"][0]["long"])

    def test_none(self):
        self.assertEqual([], db.parse_power("Wake Locks: size=0\n")["locks"])


# ---- dumpsys batterystats -----------------------------------------------------------------------------------

BATTERYSTATS_16 = """Battery History (2%% used, 98KB used of 4096KB, 63 strings using 7532):
          0 (15) RESET:TIME: 2026-12-26-14-00-00

Statistics since last charge:
  System starts: 0, currently on battery: true
  Estimated battery capacity: 4870 mAh
  Last learned battery capacity: 4712 mAh
  Time on battery: 30m 12s 114ms (99.9%%) realtime, 30m 12s 113ms (100%%) uptime
  Time on battery screen off: 30m 10s 2ms (99.9%%) realtime, 30m 10s 2ms (99.9%%) uptime
  Discharge: 41.0 mAh
  Screen off discharge: 41.0 mAh

  Estimated power use (mAh):
    Capacity: 4870, Computed drain: 38.6, actual drain: 41.0-48.7
    Global
      cpu: 12.1 apps: 11.4
      audio: 9.10 apps: 9.10 duration: 30m 10s 2ms
  UID u0a234: 9.87 fg: 0.0123 bg: 0.0541 fgs: 9.80
      cpu: 0.812 (2m 3s 40ms) audio: 9.06 (30m 9s 11ms) wakelock=0.0021
  UID 1000: 5.22 fgs: 5.22
  UID u0a2345: 1.11

  1000:
    Wake lock *alarm*: 1s 2ms partial (40 times) realtime
    Total cpu time: u=59s 0ms s=1m 0s 0ms
    Apk android:
      Wakeup alarm *walarm*:TIME_TICK: 30 times

  u0a234:
    Wake lock ExoPlayer:WakeLockManager: 4s 120ms partial (31 times) max=901 actual=4200 realtime
    Wake lock LToTS:prerender: 1m 2s 5ms partial (2 times) max=40010, 1s 0ms background partial (1 times) realtime
    Wake lock WindowManager: 2s 0ms draw (1 times) realtime
    TOTAL wake: 1m 6s 125ms partial realtime
    Foreground services: 30m 12s 0ms realtime (1 times)
    Total cpu time: u=1m 31s 330ms s=31s 710ms
    Total cpu time per freq: 1200 400 300
    Proc com.ltots.app:playback:
      CPU: 1m 20s 0ms usr + 30s 0ms krn ; 0ms fg
    Apk com.ltots.app:
      Wakeup alarm *walarm*:com.ltots.app.SLEEP_TIMER: 1 times
      Wakeup alarm *job*/com.ltots.app/androidx.work.impl.background.systemjob.SystemJobService: 2 times
      Service com.ltots.app.playback.PlaybackService:
        Created for: 30m 10s 0ms uptime

  u0a235:
    Total cpu time: u=9h 0m 0s 0ms s=1s 0ms
    Apk other:
      Wakeup alarm *walarm*:other: 99 times
""".replace("%%", "%")

BATTERYSTATS_12 = """Statistics since last charge:
  Estimated battery capacity: 5000 mAh
  Time on battery screen off: 14m 59s 2ms (99.9%) realtime, 14m 59s 2ms (99.9%) uptime
  Estimated power use (mAh):
    Capacity: 5000, Computed drain: 20.4, actual drain: 0-50.0
    Global
      cpu: 12.1 apps: 11.4
    UID u0a234: 7.45 ( cpu=3.40 audio=4.05 )     UID 1000: 5.22 ( cpu=5.22 )

  u0a234:
    Total cpu time: u=1m 1s 0ms s=9s 500ms
"""


class BatteryStats(unittest.TestCase):
    def test_android_16(self):
        s = db.parse_batterystats(BATTERYSTATS_16, UID)
        self.assertEqual((4870.0, 38.6, 41.0, 9.87), (s["capacity_mah"], s["computed_mah"], s["actual_mah"], s["uid_mah"]))
        self.assertEqual(91_330 + 31_710, s["cpu_ms"])
        self.assertEqual({"*walarm*:com.ltots.app.SLEEP_TIMER": 1, "*job*/com.ltots.app/androidx.work.impl.background.systemjob.SystemJobService": 2}, s["wakeup_alarms"])
        self.assertEqual({"ExoPlayer:WakeLockManager": 4_120, "LToTS:prerender": 62_005}, s["partial_wakelocks_ms"])
        self.assertEqual(30 * 60_000 + 10_002, s["screen_off_ms"])

    def test_android_12(self):
        s = db.parse_batterystats(BATTERYSTATS_12, UID)
        self.assertEqual((5000.0, 7.45, 70_500), (s["capacity_mah"], s["uid_mah"], s["cpu_ms"]))

    def test_an_app_that_did_nothing(self):
        s = db.parse_batterystats(BATTERYSTATS_16, 10_777)
        self.assertIsNone(s["uid_mah"])
        self.assertIsNone(s["cpu_ms"])
        self.assertEqual({}, s["wakeup_alarms"])

    def test_uid_names(self):
        self.assertEqual("u0a234", db.uid_name(10_234))
        self.assertEqual("u10a234", db.uid_name(1_010_234))
        self.assertEqual("1000", db.uid_name(1000))

    def test_durations(self):
        self.assertEqual(90_061_001, db.parse_duration_ms("1d 1h 1m 1s 1ms "))
        self.assertEqual(5, db.parse_duration_ms("5ms"))


# ---- ps, media_session, the rest ---------------------------------------------------------------------------

PS = """  PID   UID    RSS NAME
    1     0  11264 init
 1700  1000 482304 system_server
19876 10234 301056 com.ltots.app
20101 10234 121344 com.ltots.app:playback
20333 10234  40000 com.ltots.app:crash
21000 10300 200000 com.ltots.app.debug
"""

SESSIONS_16 = """MEDIA SESSION SERVICE (dumpsys media_session)

3 sessions listeners.
Global priority session is null

User Records:
Record for full_user=0
  Last MediaButtonReceiver: null
  Media button session is com.ltots.app/androidx.media3.session.id. (userId=0)
  Sessions Stack - have 2 sessions:
    androidx.media3.session.id. com.ltots.app/androidx.media3.session.id. (userId=0)
      ownerPid=20101, ownerUid=10234, userId=0
      package=com.ltots.app
      launchIntent=PendingIntent{1: PendingIntentRecord{2 com.ltots.app startActivity}}
      active=true
      flags=7
      controllers: 6
      state=PlaybackState {state=PLAYING(3), position=61234, buffered position=180000, speed=1.0, updated=99887766, actions=7340031, custom actions=[], active item id=0, error=null}
      metadata: size=8, description=Song, Artist, Album
    YouTube Music com.google.android.apps.youtube.music/YouTube Music (userId=0)
      ownerPid=30000, ownerUid=10150, userId=0
      package=com.google.android.apps.youtube.music
      active=true
      state=PlaybackState {state=PAUSED(2), position=5, buffered position=0, speed=0.0, updated=1, actions=1, custom actions=[], active item id=-1, error=null}
"""


class Processes(unittest.TestCase):
    def test_ps(self):
        p = db.app_processes(db.parse_ps(PS), "com.ltots.app")
        self.assertEqual((19876, 301056), (p["ui"]["pid"], p["ui"]["rss_kb"]))
        self.assertEqual((20101, 121344), (p["playback"]["pid"], p["playback"]["rss_kb"]))
        d = db.app_processes(db.parse_ps(PS), "com.ltots.app.debug")
        self.assertEqual(21000, d["ui"]["pid"])
        self.assertIsNone(d["playback"], "the release build's player isn't the debug build's")

    def test_media_session(self):
        self.assertEqual({"state": 3, "position_ms": 61234, "playing": True}, db.parse_media_session(SESSIONS_16, "com.ltots.app"))
        self.assertFalse(db.parse_media_session(SESSIONS_16, db.YTM)["playing"])
        self.assertIsNone(db.parse_media_session(SESSIONS_16, "com.ltots.app.debug"))
        old = SESSIONS_16.replace("PLAYING(3)", "3").replace("PAUSED(2)", "2")
        self.assertTrue(db.parse_media_session(old, "com.ltots.app")["playing"])
        self.assertEqual(0, db.parse_media_session(re.sub(r"state=PlaybackState.*", "state=null", SESSIONS_16), "com.ltots.app")["state"])

    def test_meminfo(self):
        new = "           TOTAL PSS:    84123            TOTAL RSS:   186520       TOTAL SWAP PSS:       45\n"
        self.assertEqual({"pss_kb": 84123, "rss_kb": 186520}, db.parse_meminfo(new))
        self.assertEqual(84123, db.parse_meminfo("        TOTAL    84123    70000     2000\n")["pss_kb"])
        self.assertIsNone(db.parse_meminfo("No process found for: 1")["pss_kb"])

    def test_proc_stat(self):
        self.assertEqual(4321 + 1234, db.parse_proc_stat("20101 (ots.app:play (x)) S 900 900 0 0 -1 1077952832 1 0 0 0 4321 1234 0 0 20 0 51 0 1\n"))
        self.assertIsNone(db.parse_proc_stat(""))

    def test_volume(self):
        self.assertEqual(7, db.parse_volume("[V] will control stream=3 (STREAM_MUSIC)\n[V] volume is 7 in range [0..15]\n"))


# ---- what it adds up to ----------------------------------------------------------------------------------------


def sample(minute, charge=None, level=80, path="offload", locks=(), playback=120_000, ui=None, pid=PID, playing=True, **battery):
    b = dict(level=level, scale=100, voltage_mv=4000, charge_uah=charge, status=3, temperature_c=28.0, powered=False, faked=False)
    b.update(battery)
    return {"t": minute * 60.0, "battery": b, "awake": False, "playing": playing, "locks": [{"tag": t} for t in locks],
            "audio": {"path": path, "format": "AUDIO_FORMAT_MP3", "sample_rate": 44100} if path else None, "media": None,
            "processes": {"ui": ui and {"pid": UI_PID, "rss_kb": ui}, "playback": playback and {"pid": pid, "rss_kb": playback}}}


class Sums(unittest.TestCase):
    def test_drain_from_the_charge_counter(self):
        d = db.battery_drain([sample(m, 4_000_000 - m * 1_000) for m in range(0, 31, 5)], 5000)
        self.assertAlmostEqual(60.0, d["mah_per_h"])
        self.assertAlmostEqual(1.2, d["percent_per_h"])
        self.assertTrue(d["reliable"], d["why"])

    def test_drain_from_the_level(self):
        d = db.battery_drain([sample(0, level=80), sample(60, level=77)], 5000)
        self.assertAlmostEqual(150.0, d["mah_per_h"])
        self.assertEqual("battery level", d["source"])
        self.assertTrue(d["reliable"])
        self.assertFalse(db.battery_drain([sample(0, level=80), sample(15, level=79)], 5000)["reliable"])

    def test_what_makes_it_unreliable(self):
        good = [sample(m, 4_000_000 - m * 1_000) for m in range(6)]
        for change, word in (({"powered": True}, "charger"), ({"faked": True}, "frozen")):
            bad = good[:-1] + [sample(5, 3_995_000, **change)]
            self.assertIn(word, "; ".join(db.battery_drain(bad, 5000)["why"]))
        self.assertIn("moved only", "; ".join(db.battery_drain([sample(0, 4_000_000), sample(5, 3_990_000)], 5000)["why"]))
        self.assertIn("wasn't playing", "; ".join(db.battery_drain(good + [sample(6, 3_994_000, playing=False)], 5000)["why"]))
        self.assertIn("gained", "; ".join(db.battery_drain([sample(m, 4_000_000 + m * 1000) for m in range(6)], 5000)["why"]))

    def test_no_reading_at_all(self):
        self.assertIsNone(db.battery_drain([sample(0), sample(5)], None)["mah_per_h"])
        self.assertIsNone(db.battery_drain([], 5000)["mah_per_h"])

    def test_against_youtube_music(self):
        leg = lambda x, ok=True: {"mah_per_h": x, "reliable": ok, "why": [] if ok else ["the phone was on a charger"]}
        self.assertEqual(db.PASS, db.compare_drain(leg(50), leg(80))["verdict"])
        self.assertEqual(db.PASS, db.compare_drain(leg(83), leg(80))["verdict"], "within the tolerance")
        self.assertEqual(db.FAIL, db.compare_drain(leg(90), leg(80))["verdict"])
        self.assertEqual(db.CHECK, db.compare_drain(leg(50), leg(80, ok=False))["verdict"], "no win on bad numbers")
        self.assertEqual(db.CHECK, db.compare_drain(leg(None), leg(80))["verdict"])

    def test_offload(self):
        o = db.offload_summary([sample(0), sample(1), sample(2), sample(3, path="mixer"), sample(4, path=None)])
        self.assertEqual((75.0, 4, {"offload": 3, "mixer": 1}), (o["offload_percent"], o["playing"], o["paths"]))
        self.assertIsNone(db.offload_summary([sample(0, path=None)])["offload_percent"])

    def test_locks(self):
        k = db.lock_summary([sample(0, locks=["LToTS:prerender"]), sample(1), sample(2, path="mixer", locks=["ExoPlayer:WakeLockManager"])])
        self.assertEqual(1, k["longest_own_run"])
        self.assertEqual({"ExoPlayer:WakeLockManager": 1}, k["while_processed"])
        self.assertEqual(3, db.lock_summary([sample(m, locks=["LToTS:room"]) for m in range(3)])["longest_own_run"])

    def test_processes(self):
        p = db.process_summary([sample(0, ui=300_000), sample(1), sample(2)])
        self.assertEqual((1, 3, [PID]), (p["ui_present"], p["playback_present"], p["playback_pids"]))
        grown = db.process_summary([sample(m, playback=100_000 + m * 10_000) for m in range(9)])
        self.assertGreater(grown["playback_growth_mb"], 50)


# ---- whole runs ----------------------------------------------------------------------------------------------------


class FakePhone(db.Adb):
    """A phone LToTS runs on, as far as adb can see. Its clock only moves when the bench sleeps."""

    def __init__(self, **traits):
        self.serial, self.now = "192.168.1.5:5555", 1000.0
        t = dict(release=False, leaky=False, dies_with_ui=False, never_resumes=False, from_start=False, never_stops=False,
                 powered=False, path="offload", ltots_mah=50.0, ytm_mah=80.0, ytm=True, forgets_queue=False)
        t.update(traits)
        self.t = t
        self.ui, self.player, self.player_dead = UI_PID, PID, False
        self.playing, self.who = False, "ltots"
        self.paused_at, self.position, self.since = None, 30_000, self.now
        self.awake, self.unplugged, self.log = True, False, []
        self.charge, self.charge_t = 4_000_000.0, self.now

    # time
    def sleep(self, s):
        self.now += s

    def clock(self):
        return self.now

    def drain(self):
        rate = (self.t["ytm_mah"] if self.who == "ytm" else self.t["ltots_mah"]) * 1000 / 3600 if self.playing else 1000 / 3600.0
        self.charge += (1 if self.t["powered"] else -1) * rate * (self.now - self.charge_t)
        self.charge_t = self.now

    def pos(self):
        return int(self.position + (self.now - self.since) * 1000) if self.playing else self.position

    @property
    def service(self):
        if self.player is None:
            return False
        return self.playing or self.t["never_stops"] or (self.paused_at is not None and self.now - self.paused_at < 45)

    def play(self):
        if self.playing:
            return
        if self.player is None:
            if self.t["never_resumes"]:
                return
            self.player = 22222
            if self.t["from_start"]:
                self.position = 0
        self.playing, self.since = True, self.now

    def pause(self):
        self.position, self.playing, self.paused_at = self.pos(), False, self.now

    # adb
    def devices(self):
        return [(self.serial, "device")]

    def shell(self, command, timeout=60):
        self.drain()
        self.log.append(command)
        if command == db.SNAPSHOT:
            return "".join("@@%s\n%s" % (n, f()) for n, f in (
                ("battery", self.battery), ("power", self.power), ("media", self.media), ("audio", self.audio), ("ps", self.ps)))
        for pattern, answer in (
            (r"getprop (\S+)", lambda m: {"ro.product.model": "Pixel 10 Pro", "ro.product.manufacturer": "Google", "ro.build.version.sdk": "36", "ro.build.version.release": "16"}.get(m[1], "x") + "\n"),
            (r"pm list packages -U (\S+)", self.package),
            (r"cat /sys/class/power_supply", lambda m: "4870000\n"),
            (r"dumpsys package", lambda m: "    versionName=0.1.77\n"),
            (r"cat /proc/\d+/stat", lambda m: "1 (x) S " + " ".join(["0"] * 10) + " %d 0 0\n" % (self.now * 2)),
            (r"dumpsys meminfo", lambda m: "TOTAL PSS:    84123            TOTAL RSS:   186520\n"),
            (r"dumpsys activity services", lambda m: "  * ServiceRecord{1 u0 com.ltots.app/.playback.PlaybackService}\n" if self.service else "(nothing)\n"),
            (r"dumpsys batterystats$", lambda m: BATTERYSTATS_16),
            (r"dumpsys battery unplug", lambda m: setattr(self, "unplugged", True) or ""),
            (r"dumpsys battery reset", lambda m: setattr(self, "unplugged", False) or ""),
            (r"dumpsys battery$", lambda m: self.battery()),
            (r"dumpsys power", lambda m: self.power()),
            (r"cmd media_session volume", lambda m: "[V] volume is 5 in range [0..15]\n"),
            (r"am kill (\S+)$", lambda m: self.am_kill()),
            (r"run-as \S+ kill -9 (\d+)", lambda m: "" if self.t["release"] else self.sigkill(int(m[1]))),
            (r"input keyevent (\d+)", lambda m: self.keyevent(int(m[1]))),
            (r"", lambda m: ""),
        ):
            m = re.search(pattern, command)
            if m:
                return answer(m)

    def package(self, m):
        known = {"com.ltots.app": UID, db.YTM: 10150 if self.t["ytm"] else None}
        # (pm lists every package whose name contains what's asked for.)
        return "".join("package:%s uid:%d\n" % kv for kv in known.items() if kv[1] and m[1] in kv[0]) + "package:%s.extra uid:1\n" % m[1]

    def keyevent(self, code):
        if code == db.KEY_PLAY:
            self.play()
        elif code == db.KEY_PAUSE and self.playing:
            self.pause()
        elif code in (db.KEY_SLEEP, db.KEY_WAKE):
            self.awake = code == db.KEY_WAKE
        return ""

    def am_kill(self):
        self.ui = None
        if self.t["dies_with_ui"]:
            self.playing, self.player = False, None
        if not self.service:
            self.player = None
        return ""

    def sigkill(self, pid):
        if pid == self.ui:
            self.ui = None
        elif pid == self.player:
            self.position, self.playing, self.player = self.pos(), False, None
        return ""

    def battery(self):
        text = BATTERY_PIXEL_16.replace("3187000", str(int(self.charge)))
        if self.unplugged:
            return text.replace("state:\n", "state:\n  (UPDATES STOPPED -- use 'reset' to restart)\n", 1)
        return text.replace("USB powered: false", "USB powered: true") if self.t["powered"] else text

    def power(self):
        held = (self.playing and self.t["path"] != "offload") or self.t["leaky"]
        return "  mWakefulness=%s\n" % ("Awake" if self.awake else "Asleep") + (
            "  PARTIAL_WAKE_LOCK                 '%s' ACQ=-4s (uid=10234 pid=%s)\n" % ("LToTS:room" if self.t["leaky"] else "ExoPlayer:WakeLockManager", self.player) if held else "")

    def media(self):
        if self.who == "ytm":
            return SESSIONS_16.replace("PLAYING(3)", "PAUSED(2)").replace("state=PAUSED(2), position=5", "state=PLAYING(3), position=5")
        if self.player is None:
            return "Sessions Stack - have 0 sessions:\n"
        return SESSIONS_16.replace("ownerPid=20101", "ownerPid=%d" % self.player).replace("position=61234", "position=%d" % self.pos()).replace(
            "PLAYING(3)", "PLAYING(3)" if self.playing else "PAUSED(2)")

    def audio(self):
        if self.who == "ytm":
            return flinger("mixer", pid=30000, uid=10150)
        return flinger(self.t["path"] if self.playing else "", pid=self.player or 1)

    def ps(self):
        return "  PID   UID    RSS NAME\n 1700  1000 482304 system_server\n30000 10150 200000 %s\n" % db.YTM + (
            "%d 10234 301056 com.ltots.app\n" % self.ui if self.ui else "") + ("%d 10234 121344 com.ltots.app:playback\n" % self.player if self.player else "")


class WholeRuns(unittest.TestCase):
    def run_on(self, phone, *argv):
        def ask(_):
            phone.pause() if phone.playing else None
            phone.drain()
            phone.who, phone.playing = "ytm", True
            return ""
        said = []
        self.bench = db.Bench(phone, db.arguments(list(argv)), sleep=phone.sleep, clock=phone.clock, say=said.append, ask=ask)
        results = self.bench.run()
        self.assertFalse(phone.unplugged, "the phone's battery readings are put back")
        return {r["area"]: r for r in results}

    def verdicts(self, results):
        return {k: v["verdict"] for k, v in results.items()}

    def test_a_healthy_phone(self):
        phone = FakePhone()
        r = self.run_on(phone, "--mode", "all", "--minutes", "15", "--compare-ytm")
        self.assertEqual({
            "Battery, LToTS": db.INFO, "Audio offload": db.PASS, "Wake locks, playing": db.PASS, "Two processes": db.PASS, "Wake-ups and processor": db.INFO,
            "Wake locks, paused": db.PASS, "Screen's process killed": db.PASS, "Letting go after a pause": db.PASS, "Cold start by the play button": db.PASS,
            "Battery, YouTube Music": db.INFO, "Against YouTube Music": db.PASS}, self.verdicts(r), r)
        self.assertEqual(0, db.exit_code(self.bench.results))
        rep = self.bench.report
        self.assertAlmostEqual(50, rep["ltots"]["drain"]["mah_per_h"], delta=1)
        self.assertAlmostEqual(80, rep["youtube_music"]["drain"]["mah_per_h"], delta=1)
        self.assertEqual(31, len(rep["ltots"]["samples"]))
        self.assertAlmostEqual(15, rep["ltots"]["samples"][-1]["minute"], delta=0.1)
        self.assertAlmostEqual(-37.5, rep["comparison"]["difference_percent"], delta=2)
        self.assertEqual(4870, rep["device"]["capacity_mah"])
        # The screen was off while it measured, and the statistics started afresh.
        self.assertLess(phone.log.index("input keyevent %d" % db.KEY_SLEEP), phone.log.index("dumpsys batterystats --reset"))
        with tempfile.TemporaryDirectory() as d:
            j, m = db.write_report(rep, os.path.join(d, "r.json"))
            with open(j, encoding="utf-8") as f:
                self.assertEqual("Pixel 10 Pro", json.load(f)["device"]["model"])
            with open(m, encoding="utf-8") as f:
                text = f.read()
        self.assertIn("| PASS | Audio offload |", text)
        self.assertIn("| YouTube Music | 80 |", text)
        self.assertNotIn(phone.serial, text + json.dumps(rep), "reports get shared")

    def test_worse_than_youtube_music(self):
        r = self.run_on(FakePhone(ltots_mah=120), "--mode", "battery", "--compare-ytm")
        self.assertEqual(db.FAIL, r["Against YouTube Music"]["verdict"])
        self.assertEqual(1, db.exit_code(self.bench.results))

    def test_without_youtube_music(self):
        self.assertEqual(db.CHECK, self.run_on(FakePhone(ytm=False), "--mode", "battery", "--compare-ytm")["Against YouTube Music"]["verdict"])

    def test_on_a_cable(self):
        phone = FakePhone(powered=True)
        r = self.run_on(phone, "--mode", "battery", "--minutes", "5")
        self.assertEqual(db.CHECK, r["Battery, LToTS"]["verdict"])
        self.assertIn("Not reliable", r["Battery, LToTS"]["text"])
        self.assertIn("dumpsys battery unplug", phone.log)
        self.assertEqual(3, db.exit_code(self.bench.results))

    def test_put_back_even_when_it_goes_wrong(self):
        phone = FakePhone(powered=True)
        phone.play = lambda: None
        with self.assertRaises(db.BenchError):
            self.run_on(phone, "--mode", "battery", "--yes")
        self.assertFalse(phone.unplugged)

    def test_a_leaked_lock(self):
        r = self.run_on(FakePhone(leaky=True), "--mode", "wakelocks", "--minutes", "5")
        self.assertEqual(db.FAIL, r["Wake locks, playing"]["verdict"])
        self.assertEqual(db.FAIL, r["Wake locks, paused"]["verdict"])

    def test_the_mixer_isnt_a_leak(self):
        phone = FakePhone(path="mixer")
        r = self.run_on(phone, "--mode", "wakelocks", "--minutes", "5")
        self.assertEqual({db.PASS}, {r["Wake locks, playing"]["verdict"], r["Wake locks, paused"]["verdict"]})
        self.assertEqual(db.CHECK, self.run_on(FakePhone(path="mixer"), "--mode", "offload", "--minutes", "5")["Audio offload"]["verdict"])

    def test_the_music_dies_with_the_screen(self):
        r = self.run_on(FakePhone(dies_with_ui=True), "--mode", "kill")
        self.assertEqual(db.FAIL, r["Screen's process killed"]["verdict"])

    def test_no_music_after_the_play_button(self):
        self.assertEqual(db.FAIL, self.run_on(FakePhone(never_resumes=True), "--mode", "kill")["Cold start by the play button"]["verdict"])

    def test_from_the_beginning_isnt_resuming(self):
        self.assertEqual(db.FAIL, self.run_on(FakePhone(from_start=True), "--mode", "kill")["Cold start by the play button"]["verdict"])

    def test_a_service_that_stays(self):
        self.assertEqual(db.FAIL, self.run_on(FakePhone(never_stops=True, release=True), "--mode", "kill")["Letting go after a pause"]["verdict"])

    def test_killing_the_player_itself(self):
        r = self.run_on(FakePhone(), "--mode", "kill", "--force-kill-playback")
        self.assertEqual(db.PASS, r["Cold start by the play button"]["verdict"])
        r = self.run_on(FakePhone(release=True), "--mode", "kill", "--force-kill-playback")
        self.assertEqual(db.CHECK, r["Player's process killed"]["verdict"], "said, not passed over")


class CommandLine(unittest.TestCase):
    def test_arguments(self):
        a = db.arguments([])
        self.assertEqual(("all", 15, False), (a.mode, a.minutes, a.compare_ytm))
        with contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit):
            db.arguments(["--minutes", "0"])

    def test_choosing_a_phone(self):
        def adb(found, serial=None):
            a = db.Adb.__new__(db.Adb)
            a.serial, a.devices = serial, lambda: found
            return a
        self.assertEqual("A", adb([("A", "device"), ("B", "offline")]).choose())
        self.assertEqual("B", adb([("A", "device"), ("B", "device")], "B").choose())
        for found, serial, word in (([], None, "no phone"), ([("A", "unauthorized")], None, "Allow"), ([("A", "device"), ("B", "device")], None, "--serial"), ([("A", "device")], "C", "isn't connected")):
            with self.assertRaisesRegex(db.BenchError, word):
                adb(found, serial).choose()

    def test_exit_code(self):
        self.assertEqual(3, db.exit_code([]))
        self.assertEqual(1, db.exit_code([{"verdict": db.CHECK}, {"verdict": db.FAIL}]))


if __name__ == "__main__":
    unittest.main()
