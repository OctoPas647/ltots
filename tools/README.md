# Tools

- **`device_bench.py`** measures LToTS on a real phone: battery, audio offload, wake locks and
  memory, and whether the music survives Android ending its processes. Below.
- **`clap/`** makes the text side of the AI moods (its own README).

## Measuring on a phone

Python 3.8 or newer and `adb`; nothing to install. On Windows, macOS or Linux:

```
python tools/device_bench.py                                   # everything, 15 minutes
python tools/device_bench.py --mode battery --minutes 60 --compare-ytm --out report.json
python tools/device_bench.py --mode kill                       # about 2 minutes
```

Before you start:

1. **Connect over Wi-Fi, with the cable out.** A phone on a USB cable is charging, so its battery
   can't be measured (the tool notices and says so; everything else still works). Android 11+:
   Developer options › Wireless debugging › *Pair device with pairing code*, then
   `adb pair <address>` and `adb connect <address>`.
2. In LToTS, start a **long playlist of songs stored on the phone** (at least as long as the test).
   For offload, one the audio chip can play by itself: MP3 or AAC, no EQ, normal pitch and speed.
3. Same volume, brightness and network for whatever you compare. Then leave the phone alone.

| `--mode` | What it does | Fails when |
| --- | --- | --- |
| `battery` | Screen off, music on: mAh and % per hour from the phone's charge counter, plus Android's own estimate for LToTS alone. With `--compare-ytm` it then asks you to start the same music in YouTube Music and measures that too | LToTS uses over 5% more than YouTube Music (`--tolerance`) |
| `offload` | How much of the time the phone's audio chip decoded the music by itself, from `dumpsys media.audio_flinger` | never; under 80% (`--min-offload`) it asks you to check |
| `wakelocks` | LToTS's wake locks, alarms and processor time, the memory of both processes, and that a pause lets everything go | one of its own locks (`LToTS:…`) stays while the chip plays, any lock is left after a pause, or `:playback` was replaced |
| `kill` | Ends the screen's process while the music plays; pauses and waits out the 45 s grace; ends `:playback`; presses play | the music stops with the screen's process, the service stays after the grace, or play doesn't carry on from the same place |
| `all` | All of it, with one listening session for the first three | |

`--force-kill-playback` ends `:playback` in the middle of a song instead of after a pause (needs the
debug build or root). `--help` lists the rest.

Each line says `PASS`, `FAIL`, `INFO` (a number, nothing to judge) or `CHECK` (it couldn't tell, and
why). The exit code is 0, or 1 when something failed, 2 when it couldn't run, 3 when only checks
are left. The report is written as JSON and as Markdown, without the phone's serial number.

**How far to trust the battery numbers.** Every look at the phone wakes it and costs a little (the
same for both players); `--interval 60` or more disturbs it less. Many phones only count charge in
steps of several mAh, so give it 30 to 60 minutes: a run whose counter hardly moved is marked, and
never counted as a win over YouTube Music.

**What it changes on the phone.** It resets Android's battery statistics (the battery page starts
again from now), presses the power, home, play and pause keys, and ends LToTS's own processes. On
a cable it tells Android to act as if unplugged for the length of the test, and undoes that at the
end, also after Ctrl+C. If the connection drops in between, run `adb shell dumpsys battery reset`.

Its own tests need no phone: `python -m unittest tools/test_device_bench.py`.
