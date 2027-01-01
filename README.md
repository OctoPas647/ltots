# LToTS

A music player for Android built around sound quality and control: a fully parametric EQ with a
live spectrum, per-song settings, independent pitch & speed, and a liquid-glass interface you can
restyle completely.

Built for a Xiaomi 17 Ultra with Sony WF-1000XM6 earbuds and Sennheiser HD 599 headphones.

## Install

Download **LToTS.apk** from the [latest release](https://github.com/OctoPas647/ltots/releases/latest)
on your phone and open it. Every push to `main` builds a new release automatically; installing a
newer APK updates the app and keeps your settings.

## What's in phase 1

- **Rooms** (Settings > Sound > Rooms, or Sound from the output chip) – your phones playing as one, over
  the Wi-Fi. One phone is the **main**: it plays the queue with your EQ, pitch and speed, and its
  finished sound goes to the room instead of its own speaker; every phone (the main too) plays it
  against one shared clock. Phones find each other by themselves; the first time two meet, both
  show the same 4-digit code to confirm. **Make this main** on any phone moves the queue, position
  and the songs' EQ across at an agreed moment, so the music doesn't stop (the songs stay on the
  old main and are read over the Wi-Fi as they play).
  - **Earbuds** – keep the WF-1000XM6 connected to two phones (multipoint). The phone playing to
    them watches its link: the signal strength over Bluetooth LE where the phone allows it, its
    Bluetooth stream stalling, the earbuds dropping. When it clearly weakens for more than a
    moment, the other phone takes over at the same point in the song (and keeps them for at least
    8 s, so walking past a doorway doesn't flip them back and forth). **Play to earbuds from here**
    switches by hand.
  - **Speakers** – every phone plays to its own speaker (the S24 Ultra can feed two with Dual
    Audio). Each phone reads from its AudioTrack's timestamps when its sound actually comes out
    (Bluetooth delay included) and stays on the timeline: big errors are skipped or held at once,
    small ones and the slow drift between phones' clocks are steered out by playing a few ppm
    faster or slower through Android's own resampler (no clicks). **Calibrate with this phone's
    mic** plays a short whistle through each speaker in turn, finds each one in the recording to a
    fraction of a millisecond and lines them up where you stand — that's what cancels the
    difference between an older and a newer JBL. A delay slider per phone fine-tunes by ear.
  - **Any outputs a phone has** (Speakers mode, under each phone: *Plays to*) – *Automatic* (the
    phone's usual output) or any mix of its speaker, wired / USB headphones, HDMI and each
    connected Bluetooth device. Each chosen output gets its own player, kept in sync on its own,
    with its own delay slider and its own whistle in the calibration. Several at once work as far
    as the phone allows (speaker + Bluetooth and USB + Bluetooth usually do; two Bluetooth
    devices only on phones like Samsung's with Dual Audio); when Android sends an output
    somewhere else, the room says so under it.
  - **The delay looks after itself** – the music is sent ahead by enough for the slowest phone's
    network plus its output (Bluetooth earbuds take about a third of a second). Every phone reports
    how early the music reaches it before it has to be written; when that gets tight the room sends
    further ahead at once, and creeps back down when there's plenty to spare. What it learns is
    kept per mode. The main also tops the stream up every ~0.1 s, so the lead never sags: that was
    behind the music cutting in and out on the WF-1000XM6.
  - **Speakers line up by themselves** (Speakers mode, on by default, Rooms › Sync) – a speaker
    that joins and was never lined up gets the whistle calibration by itself after a few seconds.
    After that, every 90 s a phone whose mic can record (LToTS open, or the room started from the
    screen with the mic allowed) listens to 2.5 s of the music itself — no whistle — and compares
    it with what was sent (GCC-PHAT: each speaker shows up as one sharp peak at its delay). When
    the speakers have drifted apart (a Bluetooth speaker reconnected with a different delay), the
    whistle runs again at the start of the next song. Room echoes are told apart from drift by
    comparing with the first check after each calibration, and a change must show twice in a row.
  - **Smoother earbud handoff** – the phone taking over starts sending to the earbuds while the
    old one still plays, and the old one stops only once the new stream runs (it used to be both
    at once, which left a gap while Bluetooth started up). Phones that aren't the main tell the
    earbuds "playing" / "paused" (a media session), which multipoint earbuds use to pick a phone,
    and earbud taps work the room from any phone. If the music stalls on the new phone because
    the earbuds stayed with the old one, the room goes back to it (and leaves them there for a
    minute) instead of playing to nobody. Signal strengths are smoothed (~2 s) before deciding,
    so the switch can come a little sooner without flipping on one bad reading; going straight
    back to the phone just left needs a clearer lead.
  - **Make this main without a gap** – the new main loads the queue first and only then says when
    it starts; the old one plays until that moment. When loading takes longer than planned (songs
    read over the Wi-Fi or Tailscale), the start moves later and the position moves on by as
    much, so the song continues exactly where it was. If the new main can't get ready, the old
    one simply stays the main.
  - **Tailscale** – phones on Tailscale (or any network where they can't find each other by
    themselves) connect by address: Rooms > *Connect by address*, type the other phone's
    100.x.y.z or MagicDNS name once (port 47430). Phones remember where they reached each other
    and reconnect by themselves, over Wi-Fi or Tailscale. The room's screen shows which phones
    are on Tailscale; the clock sync and the delay adjust to its longer round trips.
  - The clock: each phone pings the main over UDP; only the fastest round trips are trusted and a
    line fitted through them gives offset and drift (well under a millisecond on home Wi-Fi). The
    music goes over TCP as 24-bit PCM.
  - Steadier with Bluetooth: an output's timing readings go through a median (Bluetooth reports
    in jumps), only an error over 25 ms lasting more than half a second makes it skip or hold,
    and the stall check that hands the earbuds over looks at 2 s windows after the stream has
    settled, so it no longer flips between phones on a hiccup.
- **Rolls** (top of Home) – mixes dealt fresh from the songs on your phone: *A bit of everything*,
  two-genre clashes (*Rock × Jazz*), *Never played*, *Favourites remixed* (yours, cut with genres
  your favourites don't cover), a decade roll and *One song each*. Every roll is dealt one genre
  at a time, round and round, so it never sits in one style, no artist appears more than twice,
  and across a deal every genre in your library gets its turn. They stay the same until you tap
  the **dice**, which deals a new set.
- **No duplicate downloads** – before downloading, the whole library is checked, not only what
  LToTS downloaded itself: a song whose recording is already on the phone (same title, main
  artist, version and length, wherever the file came from) isn't fetched again. A single song
  skipped that way shows in Recents as "Already in your library" with **Get anyway**.
- **Duplicates** (Library > Duplicates) – every recording that's on the phone more than once. The
  best copy of each (lossless before lossy, then the finer and bigger file) is marked Keep and
  the others are ticked; tap a copy to change that, the play button to hear it first, then
  **Delete N copies** (Android asks once). A remix, a live take, a sped-up or slowed edit, an
  acoustic, instrumental or remastered version is a different recording and never counts.
- **Deleted** (bottom of Get > Recents) – songs LToTS downloaded that you've since deleted are
  remembered (up to 500): the arrow downloads one again, **Get all back** all of them, the cross
  forgets one for good. Syncing a playlist doesn't bring back songs you deleted.
- **Songs play whole, without saving them** – a tap on a song on Home or in a search plays all of it,
  and the ones after it follow. What's heard is kept in a 500 MB cache; the arrow (or Save in the mini
  player) puts it in the library. yt-dlp stays running for a minute between songs, so the next one
  starts sooner.
- **Not on YouTube Music? From elsewhere** – a song YouTube Music doesn't have, or won't give, is looked
  for among other uploads on YouTube and on SoundCloud (and free lossless on the Internet Archive). Only the
  same recording counts: title, artist and length have to fit.
- **Playing page styles** (Settings > Look > Playing page) – Classic, Bold (a tall bar with the times in
  it), Wave (the song's waveform is the bar) and Immersive (the cover from edge to edge).
- **Settings** – a short menu: Look, Sound, Battery, Library & accounts, Reports. Reports stay in LToTS and
  are exported as one zip.
- **Gradient flow** stays fixed on the screen while the page scrolls, and at its furthest it reaches the
  bottom of it.
- **Rest** (Settings > Battery) – untouched for 10 s, everything that moves stops until a touch ("Slow down
  only" is the other choice).
- **Recents, edge to edge** (Get tab) – the list has no box around it: it runs to both sides of
  the screen and on under the bars at the bottom, and fades in under the search box.
- **Wrapped with an opinion** – besides the classic slides, stat screens in the spirit of
  Stick Fight's end-of-match stats: **The opportunity cost** (your top song's hours as a share
  of learning Spanish, German or Russian, by the US Foreign Service Institute's class-hour
  estimates: 750, 900 and 1,100 hours), **The sleep track** (what mostly played while you were
  asleep), **The runner-up** (how few more plays your #2 needed), **The skip victim** (the song
  you keep skipping in its first seconds), **The graveyard** (songs on the phone never played)
  and **The broken record** (the most times one song played back to back, and the day). Each
  only shows when there's enough to say. Home > All stats > **Wrapped style** sets the tone
  (Mild / Snarky / Brutal), what counts as asleep (late and untouched for 20 minutes, the sleep
  timer, or either) and which slides show (Both / New stats / Classic). Skips, late-night plays
  and back-to-back runs are counted from now on; the plays already in the history are worked in
  once, roughly.
- **Firmer, catchable motion** (Settings > Battery > motion: Relaxed / Firm / Snappy) – every
  page, bar and button moves on a spring with no fixed length, so it can be caught or turned
  round mid-way and carries on from the speed your finger had. Buttons, pills and tabs give the
  moment they're touched. Swiping a page away is judged by where the swipe is *going* (a short
  quick flick closes it; a slow drag has to pass half-way), and a third of the way is enough to
  change tab.
- **Screen-on battery** (Settings > Battery > screen on) – most of the screen-on drain was
  the moving glass being redrawn up to 120 times a second with nobody touching the phone. Now:
  after **10 s** untouched (Never / 5 / 10 / 30 / 60 s) the app *rests* — the drifting
  background stands still (so the glass isn't redrawn at all) and the visualizer runs at 15 fps
  at most (Same / 60 / 45 / 30 / 15); any touch wakes it at once. The background's own motion is
  capped at **30 fps** (Every frame / 60 / 30), and at the usual speed it moves 15 times a second: it
  drifts slowly, so it looks the same. Glass that's scrolled off the screen isn't drawn, and of a long
  panel only the part that's on it. The Playing tab no longer rebuilds itself for the seek bar (it's
  redrawn when it has moved a pixel, not with every frame), nothing on screen follows the app's state while it can't be seen,
  the playing song's waveform stops being worked out the moment the screen goes dark, Home's listening
  numbers are worked out once per change instead of three times on the screen's thread, and the
  history is read in the background at start-up.
- **Sturdier** – an error in background work (saving settings with the storage full, indexing,
  lyrics, downloads) used to close the whole app, music included; now only that job stops and
  the error is kept for the next crash report.
- **Crash reports, everywhere** (Settings > Reports) – every way LToTS can end is recorded,
  not only a crash while it's open: a crash on any thread (a notification when it happens in the
  background, since Android won't let a hidden app open a screen); a **native crash** (EQ,
  pitch/speed, download engine), a **freeze** Android closed and Android **stopping LToTS while it
  played** (low memory, battery manager, task killer) — read from Android's own exit records the
  next time LToTS starts, with the native backtrace or the frozen thread's stack; and **freezes
  that recover**, caught by a watch on the main thread. Each report says what was playing, screen
  on/off, the room and the last 30 steps. They're listed in Profile (tap to read, copy, share,
  delete) and saved as text files in **Download/LToTS/Crash reports**. If the phone itself stopped
  LToTS mid-song, Profile suggests the battery settings that prevent it on that make of phone
  (always under **Background playback reliability** there, too). None of this wakes the phone
  with the screen off.
- **Crash fixes** – the history and play statistics are no longer updated on the main thread
  (with a big imported history that froze Home on opening, and the player while songs changed);
  Home's "most played" shelves are worked out in the background; the icon colour no longer
  switches while music plays (switching launcher entries makes some phones, HyperOS included,
  end the app — the music stopped and LToTS vanished); Rooms start off the main thread and their
  service is never stopped before it's in the foreground (that crashed the app); downloads stop
  cleanly when Android refuses or times out their service; the native DSP checks every handle
  and array size.
- **Home** (first tab, where the app opens) – recommendations, a mix of YouTube Music's and
  Spotify's home screens: a greeting and a grid of things to jump back into (from your phone, they
  play at once), YouTube Music's mood chips (Energize, Relax, Workout…) and **Quick picks** (pages
  of four songs side by side), then shelves — **Because you listened to …**, **AI picks** for the
  vibe of what you've been playing, your own **YouTube Music** shelves when signed in, **Your
  mixes** and **Listen again**. Tap any new song to **hear 30 seconds of it** (the hook, from the
  free iTunes preview or streamed from YouTube Music) before downloading it; the preview bar has a
  Download button. Long-press for Not interested / Fewer songs by this artist.
  Songs from your phone start at once and carry on with the songs on the phone **most like them**
  (how they sound to the on-device music model, then genre and artist). Further shelves as on
  YouTube Music: **Supermix, Discover mix, New release mix, Replay mix**, **Similar to / More from**
  the artists you play, **Forgotten favourites**, **From your library**, **Recently added**, themes
  for the genres you play at this time of day, **Long listening**, **Covers & remixes** and **Live
  performances**.
  How the picks are made: the in-app listening history (finished songs count more than skipped
  ones, recent plays more than old ones), play counts, downloads and — signed in — your YouTube
  Music history choose a few seed songs (at most two per artist); YouTube Music's own radio for
  each seed gives candidates; a song several seeds point to, or by an artist you love, ranks
  higher; songs you already have, hidden artists and turned-down songs are left out; and no
  artist may crowd the top. The **AI** part: the on-device music model that finds moods has heard
  your songs, and what you've been playing lately is matched to its descriptions ("Night drive",
  "Lo-fi corner"…) to find new songs with that sound.
- **History** – every song played, grouped Today / Yesterday / This week…, like YouTube Music.
  The Playing tab shows it whenever nothing is playing; the history button at the top right of
  the Library (next to Shuffle) and on the Playing tab opens it any time. Tap a song to play it
  (followed by what you played before it), long-press to remove it; Clear empties it.
- **Songs / All** (top of the Library) – **Songs** shows only music; **All** shows every audio
  file on the phone, each labelled (voice recording, call recording, voice note, ringtone, short
  sound…). Files are sorted by where they live (Recordings, WhatsApp Voice Notes, Ringtones…),
  their name and tags; anything still unclear (a stray "audio.mp3" in Downloads) is listened to
  by the on-device AI (CLAP: music vs. talking vs. noise), or by a simpler sound check until that
  model is downloaded.
- **Sign-ins** (Settings > Library & accounts) – a full-screen sign-in page (no more pop-up hidden behind
  the status bar and keyboard) that closes by itself once you're signed in, and only counts a
  real sign-in (a visit alone used to count). **YouTube Music**: signing in makes Home learn from
  your YouTube Music history and show your own shelves; search and downloads stay signed out.

- **Easy-first EQ** – 33 presets in four groups (Basics, Genres, Voice & places, Precise) with a
  one-line description of each, the active preset highlighted, **Quick tone** sliders (Bass / Mids /
  Treble) that work on top of any shape, Undo and Flatten; save your own presets ("Mine").
  Top right: **EQ profiles** (up to 10, named; save, load, rename, delete), **Undo** (the last change) and **Reset** (every gain back
  to 0 dB). **Reset to 10 bands** in Fine-tune brings back the standard 31 Hz–16 kHz layout,
  keeping your curve's shape; the **Preamp** has its own reset button (back to 0 dB, one undo step).
  Everything below stays one tap away under **Fine-tune**.
- **Parametric EQ** – any number of bands (1–64); every band has an exact frequency, gain, width (Q)
  and type (peak, low/high shelf, low/high cut). Drag the dots on the curve or type exact values.
- **Smooth curve** – knobs whose bells overlap (the 10 graphic bands, or any knobs close together)
  blend into one smooth line that goes exactly through every knob and glides to the next: no dip
  between two raised knobs, no peak above them. The sound follows that line too (the filters are
  fitted to it, within a few tenths of a dB), and the graph, headroom and Battery EQ use the same
  filters, so what you see is what you hear. A narrow knob (high Q) or one far from the others
  keeps its own bell.
- **Visualizer around the cover** – on the Playing tab the live spectrum rings a slightly smaller
  cover, in the Bars, Curve or Mirror style: **One loop** (bass at the top, once round clockwise to
  the treble), **Mirrored** (both sides alike, bass at the bottom) or **Mirrored, flipped** (bass at
  the top). Or behind the full-size cover: **From below** (the original), **From above** (hanging
  down), **From above, flipped** (bass on the right), or both at once: **Top & bottom, mirrored**
  (the top is a mirror image of the bottom) or **Top & bottom, not mirrored** (the top is the bottom
  turned round, bass on the right); both top & bottom layouts span the whole width of the screen.
  Look > Visualizer > "On the Playing tab".
- **Freeze when music stops** (Look > Visualizer) – when a song is paused or ends, the visualizer
  stays exactly as it was instead of falling away, also after switching tabs; nothing runs while
  it's frozen.
- **Move with the beat** (Look > Visualizer) – the cover pumps on the hits, hardest on drops and
  big moments, like remix videos; steady sound leaves it still. **Move with** picks what it
  follows: the whole **Song** (default: whichever hits hardest, leaning on the lows), or only the
  **Lows** (kicks, 808s), **Mids** (snares, vocals) or **Highs** (hi-hats, cymbals). It moves in
  step with the visualizer: a pulse starts in the frame the bars jump and falls as fast as they
  do. **Beat strength** goes up to +30 % size (+15 % by default). It listens through the
  visualizer, so it rests while the audio chip plays the song by itself (Power-saving playback).
- **Home-screen icon colour** (Settings > Look, at its end) – the launcher icon takes the app's colour
  (from the song's cover) in 20 shades; it changes after you leave LToTS. Grey covers keep the original
  icon; turning the setting off brings it back.
- **Cover opacity with bars** (Look > Glass) – with the visualizer behind the cover, only the parts
  of the cover in front of the bars (or the curve's line and its fading fill) take this opacity,
  as strongly as the visualizer is drawn there; between the bars and everywhere else the cover
  stays exactly at Cover opacity (e.g. a solid cover the bars show through). Its reset makes it
  follow Cover opacity again.
- **The Library's buttons** – Songs, Albums, Artists and Mixes float by themselves on the two sides of the
  camera; the logo, search and shuffle float below and stay there as you scroll. The lists end right above
  the player, with nothing empty in between. Look > Glass > **Glass Library buttons** (on by default): of glass, or plain.
- **Letters beside the Library** – the slider of Songs, Albums and Artists is an index: A–Z, `#` for numbers,
  `&` for names that start with a symbol, then А–Я. Touch or drag anywhere on it to go to a letter; everything
  that starts with it lights up.
- **Gradient flow** (Look > Visualizer) – like a TV's backlight: the screen round the cover glows in
  the colours of the cover's edges (each spot along an edge takes the average of the cover's
  outermost 10 pixels there). On AMOLED it melts into your own colour further out; on the other
  themes it fades into the background.
- **Icon mode** – pick a black-and-white picture (PNG works best; JPG and others too) and it takes
  the cover's place. The picture itself is never drawn: the live spectrum grows out of the outline
  of its dark parts, so the shape shows only through the bars. It follows every visualizer setting
  (style, layout along the outline, strength, "before EQ" outline, frame rate, detail, Battery
  Saver, Smoothness, accent colour). Bars go **outward** over the background, **inward** into the
  dark parts, or **both ways**; they stop short where the white space narrows (gaps between coils,
  curls) so they never meet or cover a dark part, and keep a safe margin from the screen's edge.
  The dark parts can be left **Dark** (empty), **Glass** (the app's glass in the play button's
  colour, following Blur / Frost / Rim light) or **Accent** (solid, like the play button). The
  **song's cover** can be **Off**, **Inside the icon** (in its dark parts) or **Full size**: the
  whole cover, as big as the normal one, stays behind the visualizer with adjustable **Cover
  dimming**. While nothing plays: **Show nothing**, **Keep the icon** or **Show the cover**. A **Black / white threshold** (with Undo and Reset), **Invert**
  and **Minimum hole size** (tiny enclosed white spots such as an eye's highlight are ignored)
  shape how the picture is traced, with a live preview. Saved in each Look profile.
  Look > Visualizer > "On the Playing tab" > Icon.
- **Live view** – the spectrum after the EQ, a faint outline of the sound before it, and a scrolling
  waveform. The waveform is **pre-made for every song** (decoded once, like an index: one point per
  10 ms) and drawn from the player's position, so it's exactly in sync and costs nothing to show —
  it even keeps moving in power-saving playback.
- **Lyrics** – found automatically for every song on the phone (LRCLIB, a free database of
  time-synced lyrics; matched by title, artist and length, with "Artist - Title" file names and
  "(Official Video)"-style clutter handled) and shown under the player like Spotify: the sung line
  is highlighted and followed, tap any line to jump there. When a song only has plain (untimed) lyrics anywhere, the
  lines get estimated times from the song's length (longer lines longer, a pause at each verse
  break), so they still follow along and can be tapped; the card says the timing is estimated.
  **Lyrics AI** (Settings > Library & accounts > lyrics AI): an on-device speech recognizer (Vosk, fully
  offline; English model, 40 MB, downloaded once) listens to such a song, told to expect only the
  words of its lyrics, and the words it hears are lined up with the lyrics in order (misheard,
  missed and extra words allowed), so every line gets its real time. Lines it couldn't hear are
  placed between their neighbours; if too little matched (another language, no vocals) the
  estimate stays. Runs for the playing song and, while charging, for the whole library; the result
  is saved like synced lyrics ("timed by on-device AI"). "Time with AI" on the lyrics card runs it
  by hand. Saved once, then they work offline.
  **✦ AI lyrics** (recognise the song from its sound): when the file is the whole song, the
  lyrics keep their own timeline (stretched to the file) instead of following Shazam's copy of
  the record, which can start a little earlier or later — that's what made AI lyrics run slightly
  late. With the speech model there, the AI also listens for the words and moves all lines by how
  much they're consistently off. Pressed ✦ AI by mistake? **↺ Revert** brings back the lyrics found
  the normal way (only shown when there were some).
- **Matching lyrics carefully** – a database entry only counts when the title is the same song
  (not a longer title, a remix or a live version), the artist matches, the length is within 3
  seconds, and the words make sense (no garbled text, no lyrics that outlast the song). When no
  database has it, the AI recognises the playing song from its sound (Shazam on six moments of the
  file, then the words Whisper hears) and finds its lyrics; those are marked as maybe not fully
  accurate. Lyrics saved by older versions are checked again the next time the song plays; an
  imported .lrc is never touched. The highlighted line follows the player's own clock, and with
  the speech model installed the AI checks each song once for late, early or drifting lines.
- **Library preparation** – waveforms for the whole library are made while the phone charges,
  lyrics are fetched whenever you're online; the playing song is always done on the spot. Status
  and "Prepare now" on the Sound page.
- **Per-song EQ** – give any song its own EQ; it loads automatically whenever that song plays.
- **Pitch & speed** – independent (or linked "tape" mode), remembered per song, powered by the
  Rubber Band R3 engine (studio-grade). Pitch changes are heard live while dragging; speed is
  applied on release. At original pitch and speed the engine is bypassed bit-exactly. Optional
  battery-saving engine (Rubber Band R2) in Settings > Battery.
- **Clean signal path** – 64-bit EQ processing, automatic headroom so boosts never clip, a soft
  limiter just below 0 dBFS, 32-bit float output.
- **Output awareness** – shows where audio is going, warns when earbuds fall back to LE Audio (LC3)
  instead of LDAC, and offers **bit-perfect USB output** (Android 14+) for USB DACs. Tap the output
  chip at the top of the Playing tab for the **Sound** page (output device and signal path).
- **Liquid glass UI** – real refraction and blur; the bars at the bottom bend and blur the page as
  it scrolls under them (every theme, AMOLED included). Accent, background glow, blur, refraction,
  tint, rim light, corner roundness, background motion, album-art glow and the visualizer are all
  adjustable, and every change shows at once. Colours are set with independent Hue, Saturation
  and Brightness strips: each one changes only itself, at any brightness.
- **Smooth** – runs at the screen's highest refresh rate (120 Hz; "Highest refresh rate" in Profile,
  the way Metrolist does it), nothing caps the frame rate, the moving background animates every
  frame, and release builds are optimised with R8 (Compose needs it to run smoothly).
- **Smoothness** (Settings > Battery) – the same glass costs some phones far more than others. On
  **Automatic** the app watches how long its frames take; if it keeps stuttering it steps down by
  itself and remembers that for the phone:
  - **Full** – real blur everywhere, the bars at the bottom bend the page scrolling under them;
  - **Balanced** – the bars bend the background instead of the page, panels bend without blur,
    animations and visualizer at up to 60 fps;
  - **Light** – plain frosted panels (no blur or bending), animations and visualizer at up to
    30 fps.
  You can also pick a level yourself, or "Measure again from Full".
- **Look profiles** – up to 10, named, in the top right of the Look tab (rename, delete, and a "+"
  until there are 10), each keeping every Look setting (visualizer refresh rate and icon mode
  included) and showing which theme it uses; the one in use saves each change. The visualizer's
  **Detail** and the screen settings are the same in every profile, so switching never changes
  them. A new profile starts as a copy of the one in use. Picking a theme changes only its colours, glass and background —
  your visualizer, corners, refresh rate, bar settings and Album art glow stay (the glow is off
  until you turn it on) — and your own AMOLED colour comes back when you return to AMOLED or
  AMOLED Cover from another theme. **Reset** (top right, or at the bottom of the page) puts
  everything on the Look tab back to the default, for the profile in use or all of them.
- **Back** – Android's back leaves sub-pages, then goes to Home; on Home, back twice closes the app.
  Sub-pages also follow your finger when you swipe in from the left edge, like on iOS.
- **Shuffle** – starts at the song playing, and Previous retraces exactly what was played.
- **Fade into the next song** (Settings > Sound, 1–12 s) – the two songs overlap. Power-saving
  playback pauses while it's on; with Bit-perfect USB songs don't fade.
- **Outlines on sliders** (Look > Colours) – on, every slider has an outline and Brightness can go to
  black; off, Brightness stops at 50 %.
- **Profile tab** – the last tab:
  - **Users** – up to 3 people on one phone, each with their own looks, EQs, settings and every
    song's own EQ, pitch and speed. Tap someone to switch; add, rename, delete, export and import.
  - **Look profiles** and **EQ profiles** – every profile with what it holds (theme, colours, glass,
    visualizer…; the EQ's curve, bands and level), to use, rename, export, delete, add or import.
  - **App settings** – the screen (highest refresh rate, Smoothness, hiding the system bars) and
    quality & battery (power-saving playback, Battery EQ, bit-perfect USB, pitch options).
  - **Export / import** – a look profile, an EQ profile or a whole user is a small file to keep,
    send or import on another phone (a look with an icon picture carries the picture). Any Import
    button takes any of them.
- **AMOLED themes** – **AMOLED** (default on new installs): pure black with a cyan accent (hue 180°);
  **AMOLED Cover**: the same pure black, with buttons, sliders and everything you can touch coloured
  from the current song's cover.
- **Full screen** – the navigation bar is hidden inside the app (swipe up from the bottom edge to
  bring it back); the status bar can be hidden too. The status bar is transparent: pages scroll on underneath it
  instead of stopping at a black band.
- **Dynamic colours** – the accent and background glow follow the average colour of the
  current song's cover, switching with the song (switch in Look).
- **Downloads ("Get" tab)** – search YouTube Music or paste/share a link to a song, album,
  playlist or artist:
  - YouTube's best audio (Opus) kept exactly as sent — no re-encoding;
  - official album metadata (title, artists, album, album artist, track number, year) and the
    full-size cover embedded in every file;
  - music videos swapped for the official audio release when one exists;
  - up to 10 downloads at once (Settings > Library & accounts); paste links one after the other, the
    box empties at once, and several links pasted together each count; video links wait in line;
  - queue with several downloads at once, background downloading with a notification,
    retry/cancel, history, and playlists you can keep in sync;
  - files saved to `Music/LToTS/Artist/Album/`, visible to any app;
  - **quick to start**: the stream information, the album / year / cover lookup and the check
    for a free lossless copy run at the same time (the lossless check gets 3 seconds at most),
    the next songs in the queue get their stream information read while the current ones
    download, and yt-dlp keeps a cache of YouTube's player code and solved signatures (it used to
    work them out again for every song);
  - built on yt-dlp (bundled, updatable in-app with "Update engine"); "Test engine" checks the
    whole download engine on the phone, and tapping a failed download shows (and copies) exactly
    what went wrong.
- **Song finder ("Get" tab)** – Shazam for TikToks and Shorts. Paste a video link from any
  platform (TikTok, YouTube Shorts, YouTube, Instagram, Facebook, …) into the same search/paste
  box you use for YouTube Music links, or share the video to LToTS, pick a saved video
  (**From a video**), or tap **Listen** to use the microphone. YouTube Music links still download
  or open as before. LToTS then:
  - reads the video's own music tag (TikTok's music label) when it has a real song;
  - with the **music separator** AI (UVR MDX-Net, 67 MB, on the phone), pulls the song out from
    talking, voice-overs and noise;
  - fingerprints the best moments — of the clip and of the separated music — and matches them
    with Shazam (only the fingerprint is sent, never the audio);
  - if nothing matches, tries again at the speeds TikTok edits use (sped up / slowed, 0.73–1.47×);
  - if the separator ran and still nothing matched, everything again on the **raw sound**, without
    the AI (it can take out the very part the fingerprint needs);
  - **melody matching** for songs played on an instrument (piano / guitar covers, someone playing
    the tune) or hummed — which sound nothing like the record: the clip's tune (pitch, ten times a
    second; with an instrument playing the tune, the separator's part that holds it) is compared,
    in every key and a little faster or slower, with the tunes of this week's most played songs
    (Apple's free charts, worldwide and in your country, heard once a week on Wi-Fi from their free
    previews), the songs on your phone (heard while charging) and the songs the video's caption
    names. Only a tune that clearly stands out from the rest counts;
  - if that fails too, the **lyrics listener** AI (Whisper small, 190 MB, on the phone) writes
    down the sung words and searches YouTube Music by lyrics;
  - finds every candidate on YouTube Music and shows the **best matches, most likely first**,
    with how sure it is and why — the version the video plays (e.g. sped up) and the original
    right after it. Tap a match for **Download**, **Download & play**, **Preview**, **Open album**
    or **Artist**.
  The two AI models are downloaded once from the Get tab ("Song finder AI"). Shazam's service is
  unofficial here and may change; the music tag and the lyrics listener still work without it.
- Local library with songs, albums, artists and search.
- **Mixes** (Library > Mixes) – playlists the app builds by itself from the songs on the phone:
  - **Games & soundtracks** – every song from one game, film or series together, also across
    several albums ("Halo 3 (Original Soundtrack) Vol. 1" and "Halo 3 OST, Disc 2") and single
    songs like "Snake Eater (From \"Metal Gear Solid 3\")"; a song counts when its genre (Soundtrack,
    Video Game…), album (OST, Soundtrack…) or title says so; in album and track order;
  - **Through the years** – the 80s, the 90s, the 2000s… from each song's release year;
  - **Genres** – one per genre family (Rock, Hip-hop, R&B & soul…), or per genre when it fits none.
  A mix needs at least 3 songs; open one to play it. They follow the search box.
- **Song order** (Settings > Library & accounts) – **A–Z**, **Genre** (songs of one genre play
  one after the other, related genres side by side: metal next to rock, soul next to R&B; old
  numbered ID3 genres are read too; songs without a genre tag last), **Colour** (by the main colour
  of each cover, round the rainbow from red to pink, then black, grey and white; each cover is
  looked at once and remembered) or **Random**. Playing a song from the list plays the rest in that
  order. Above the songs, the **Colour** and **Genre** buttons sort by that just for now: it stays
  until the app restarts (or the lit button is tapped again) and never changes the setting, nor
  does changing the setting undo it.
- **Battery-friendly**
  - **Power-saving playback** (on by default, in Settings > Battery): when the EQ is off or flat and pitch and
    speed are original, the phone's audio chip decodes and plays the file by itself (audio
    offload) and the main processor sleeps between big chunks of audio. Changing the EQ or pitch
    switches back to LToTS' own sound path instantly. It shows whether it's active (the chip
    has to support the file's format). Each song is decided on its own: one that plays as recorded
    stays on the chip to its last note even when the next one needs LToTS's EQ, and the change
    falls exactly between them. *Fade into the next song* needs LToTS for both songs, so with the
    screen off power-saving comes first and songs don't fade.
  - **Battery EQ** (experimental, in Settings > Battery): the EQ is played by the phone's own built-in EQ,
    fitted to its few fixed bands, so on phones whose EQ can run on the audio chip the chip keeps
    playing by itself even with an EQ on. The EQ tab draws the simplified curve dashed; the switch says
    live whether it's working on your phone.
  - **Screen off** (Settings > Battery > screen off): what the EQ does with the screen off —
    *Same*, *5-band* (the phone's own EQ plays a fitted version so the chip plays by itself; the
    default) or *Off* — and pitch & speed — *Same*, *Lighter* (the R2 engine; the default) or *Off*.
    The switch happens between songs (or at once while paused), never mid-song, and opening LToTS
    brings full quality straight back.
  - **Pre-render** (on by default): with the screen off, the next song that still needs LToTS's
    processing is worked out ahead — its exact EQ and pitch, the same engine as live — in a few
    seconds, into a 256 kb/s Opus or 320 kb/s AAC file (whichever the phone's audio chip takes), and
    the chip plays that by itself. Up to 300 MB of cache; any EQ or pitch edit puts songs back on
    their own files. Songs with a changed speed stay live. At 15% battery or less (not charging)
    nothing new is rendered: with *Same* the song then plays with the phone's 5-band EQ and the
    lighter pitch engine instead, for as long as the screen is off.
  - **Native DSP** (cpp/ltots/ltots_dsp_core.cpp): the EQ's filter cascade (left and right together
    in one NEON register), the live spectrum's FFT, the double-precision FFT used by the song
    finder, beats and moods, and a windowed-sinc resampler all run as native code instead of
    Kotlin. Rubber Band is built with -ffast-math so its loops vectorise.
  - **Tape mode** (pitch moves with speed) is plain resampling now, not a pitch shifter: about
    10× less work and a truer tape sound. **Lightest speed engine** (switch, and a screen-off
    option): speed changes at original pitch with Media3's Sonic instead of Rubber Band.
  - **Speed on the audio chip**: on phones whose chip changes speed itself
    (offloadVariableRateSupported), a speed change at original pitch keeps the chip playing by
    itself; pre-rendered songs then only bake in the pitch.
  - **5-band + bass boost**: the 5-band mode also uses the phone's bass boost for the deepest bass
    when it clearly brings the curve closer; if it turns out to stop the chip playing by itself,
    it's left out from then on.
  - pre-render works whenever LToTS isn't on screen (screen off or another app), and the audio
    buffer is 8 s then (0.5 s while LToTS is open), so the processor (when it has to work) wakes
    about 16× less often; beats for Move with the beat are only worked out while
    that's on and the screen is on; the home-screen icon colour waits for the screen;
  - **Screen-off power governor** (automatic, straight from the screen-off broadcast): the native
    processors switch to 8× bigger blocks (Rubber Band, the tape resampler); the live spectrum and
    beat analysis are suspended inside the native code itself (no FFT runs for them, a half-done
    beat map is dropped rather than saved, and beats keep going while charging for library prep);
    and the audio thread moves to the phone's efficiency cores (at least two; plus Android 15's
    power-efficiency hint, with the work's real duration reported about twice a second and no
    session at all while paused or while the chip plays), as do pre-render, indexing and the
    statistics for good. Should those cores be too slow for a song (the output runs dry twice), it
    gets all of them back until the next one. The only wake lock is ExoPlayer's own, which is
    let go when paused and while the chip plays by itself, and a stream stuck buffering for a
    minute with the screen off stops holding the phone awake;
  - **Sleep timer**: the moon on the Playing tab, or in the notification / lock screen (starts the
    usual length, tap again to stop). Fade-out, finish the song, and the lengths are in Profile.
    One alarm and nothing ticking; "Precise timing" lets it stop on the dot while the processor
    sleeps;
  - **Battery card** (Profile, switchable): how the last listening session played — the share played
    by the chip by itself, pre-rendered or processed, time with the screen off, and the phone's
    mAh per hour of listening;
  - the player only wakes when the audio output actually needs more sound, instead of every
    10 ms;
  - **The music plays in a small process of its own** (`:playback`): the player, its EQ and pitch,
    Rooms, the sleep timer and the notification, with nothing of the screen in it. Close LToTS or
    lock the phone and Android can end the big part (the screen, the download engine, the AI
    models) to get its memory back while the music goes on; opening LToTS connects to it again. If
    that was ended too, the last queue is there, paused at the same place. With no screen open the
    two don't exchange anything;
  - **LToTS only asks to be kept alive while music plays**: 45 seconds after a pause (or at once
    when it's swiped away while paused) the decoder, audio output and wake lock are released, the
    service stops, and Android may end LToTS whenever it likes. The queue, song, position, shuffle
    and repeat are on disk, so play on the headphones carries on exactly where it stopped, even
    after Android ended LToTS. The sleep timer survives that too;
  - in Rooms, the processor and Wi-Fi are only held awake while music goes through the phone, not
    while it waits for a room; waiting with the screen off, it looks for one every 5 s (every second
    for the first two minutes);
  - the live spectrum's audio copy is only made while a spectrum is on screen;
  - the live spectrum and wave run at 30 fps by default (30/45/60/120/off in Look); everything to
    do with them is shut down completely when the screen turns off or the app goes to the
    background, or the page is scrolled past them, and sleeps while nothing plays or while the audio
    chip plays directly;
  - they only analyse what's drawn (no wave on Now Playing, no separate "before EQ" analysis
    while the EQ is flat), measure only new audio for the wave each frame, and sit above the
    glass rather than inside it, so the glass isn't re-rendered for every frame;
  - the moving background only animates while the app is on screen (and not with Battery
    Saver); "Animations" off stops it. On the AMOLED themes it's grayed out (nothing moves on
    pure black), and the switch says when Battery Saver is pausing it.

- **Continue YouTube songs in LToTS** (Settings › Library & accounts) – with notification access, LToTS
  sees when the YouTube app (or YouTube Music) has played a song for a few seconds and offers
  *Download & switch*: it finds the same recording on YouTube Music (the very video when its title
  and length match, else the song with the same length), downloads it — or uses the copy already
  in your library — pauses YouTube and carries on in LToTS from the same moment, so it can follow
  you between phones and play in your room. Shorts and clips under a minute are left alone.

## Roadmap

- **Phase 2** – YouTube Music streaming (play without downloading) and syncing your own library.
- **Phase 3** – Search by lyrics: the saved lyrics plus an on-device AI model for half-remembered
  lines (runs only while searching).

## Getting the best sound

- **WF-1000XM6 (Bluetooth):** in Developer options set the Bluetooth codec to **LDAC** and the LDAC
  playback quality to **Best quality (990 kbps)**. If LToTS shows **LC3**, the earbuds are using LE
  Audio — turn LE Audio off for them to get LDAC.
- **HD 599 (wired):** plug in through a USB-C DAC/dongle and turn on **Bit-perfect USB output** in
  Profile > App settings.

## Build setup (for the GitHub Actions release)

Releases are signed with a private key stored as repository secrets
(*Settings → Secrets and variables → Actions → New repository secret*):

| Secret | Value |
| --- | --- |
| `LTOTS_KEYSTORE_BASE64` | the keystore file, base64-encoded |
| `LTOTS_KEYSTORE_PASSWORD` | keystore password |
| `LTOTS_KEY_ALIAS` | `ltots` |
| `LTOTS_KEY_PASSWORD` | key password |

Without them the workflow still builds and tests the app but doesn't publish a release.

## Licence note

LToTS includes the [Rubber Band Library](https://breakfastquay.com/rubberband/) (GPL v2 or later)
in `app/src/main/cpp/rubberband`. Anyone distributing the app therefore has to do so under
GPL-compatible terms.

The song finder uses [whisper.cpp](https://github.com/ggml-org/whisper.cpp) (MIT, fetched at
build time), [ONNX Runtime](https://onnxruntime.ai) (MIT), a port of the Shazam signature code
from [shazamio-core](https://github.com/shazamio/shazamio-core) (MIT), and downloads the UVR
MDX-Net "Inst HQ 3" and Whisper models on first use. Matching uses Shazam's unofficial endpoint.

## Tests

`./gradlew :shared:jvmTest` runs the shared code's tests (EQ maths, the saved queue and sound
settings, the Rooms protocol, clock, sync and handoff); on a Mac `:shared:iosSimulatorArm64Test`
runs the same ones as iOS code.

`./gradlew :app:testDebugUnitTest` runs, on the desktop JVM:
- the real audio chain driven like Media3's audio output (pitch accuracy, live pitch dragging,
  speed changes, per-song switching at song boundaries, EQ crossfades, limiter, bit-perfect);
- the real ExoPlayer + Media3 audio output + Rubber Band playing through a real-time output,
  while speed and pitch change (position must keep moving at the right rate, no gaps);
- the YouTube Music parser against captured real responses;
- the app's screens under Robolectric, with screenshots saved to `app/build/ui-shots/` (including
  icon mode, `22_icon_*`);
- icon mode's tracing: threshold and invert, transparency, speck removal, minimum hole size,
  outlines and normals, bar reach in narrow gaps and curls, and the spectrum's order along the
  outline — on drawn fixtures and on a reference snake picture that lives only in the tests
  (`app/src/test/resources/icons/`), not in the app;
- the Smoothness stutter detector (when it steps down, and when it must not);
- look and EQ profiles (names, 10 at most, rename/delete, older saves) and users (each with their
  own everything, switching, deleting, export and import);
- the song finder: the Shazam fingerprint against a reference made by shazamio-core, the FFT and
  resampler, ranking (clues adding up, sped-up edits, other versions, artist spellings), picking
  the moments to listen to, link detection and TikTok's music tag;
- starting, playing, letting go and resuming, the sleep timer, exit records and the screen on
  Android 12, 13, 14, 15 and 16 (`MultiApiCompatibilityTest`);
- what phones do to a music player (`StabilityStressTest`): foreground services refused, Android
  15's time limits, each maker's battery manager, an hour with the screen off (no wake lock, no
  thread that ticks), and bursts of edits, pauses, seeks and screen switches.

With `-Dltots.live=true -Dltots.models=<dir> -Dltots.clips=<dir>` the song finder runs for real:
the separation model (checked against the Python reference), Shazam, and the whole pipeline on a
sped-up clip and on a clip with someone talking over the music.

With `-Dltots.live=true` two extra tests talk to the real YouTube Music / YouTube (search and the
complete download pipeline with the bundled yt-dlp).

**On an emulator or phone:** `./gradlew :app:connectedDebugAndroidTest` plays through both processes
and the real audio output: commands and state across them, the saved queue in a new `:playback`, the
screen coming and going. On a computer's (x86-64) emulator add `-Pltots.allAbis=true`: LToTS is
otherwise built for ARM only. `emulator-matrix.yml` runs this on Android 12, 14 and 16.

**On your phone, for battery and stability:** `python tools/device_bench.py` measures battery use
(next to YouTube Music if you like), audio offload, wake locks and memory, and kills LToTS's
processes to see the music survive. How: [tools/README.md](tools/README.md).

## Shared with iOS

There's no iOS app yet; this is what one starts from. The Android app runs on the same code.

- **`shared/`** (Kotlin Multiplatform, `commonMain` is plain Kotlin): the EQ's maths, smoothing and
  Battery EQ fit; the saved queue, an EQ and a song's sound, and how they're written down; the Rooms
  wire format, clock, speaker sync, handoff rules and calibration whistle. Android uses its JVM
  build. The iOS code compiles on any computer
  (`./gradlew :shared:compileKotlinIosArm64 :shared:compileKotlinIosSimulatorArm64`); the framework
  Xcode uses, `LToTSShared.xcframework`, needs a Mac with Xcode:
  `./gradlew :shared:assembleLToTSSharedReleaseXCFramework`.
- **`app/src/main/cpp/ltots/ltots_dsp_core.{h,cpp}`**: the EQ's filter cascade, the tape resampler
  and the FFTs as a C library, with no JNI, Android or Linux in it. `CMakeLists.txt` next to it
  builds it and Rubber Band as static libraries by itself, for iOS on a Mac:

  ```
  cmake -S app/src/main/cpp/ltots -B build/ios -G Xcode \
        -DCMAKE_SYSTEM_NAME=iOS -DCMAKE_OSX_ARCHITECTURES=arm64 -DCMAKE_OSX_DEPLOYMENT_TARGET=16.0
  cmake --build build/ios --config Release -- -sdk iphoneos
  ```

  The app then links both, the Accelerate framework and libc++ (or an XCFramework made of them with
  `xcodebuild -create-xcframework`), and includes `ltots_dsp_core.h` in its bridging header.

## Code map

```
shared/src/commonMain/kotlin/com/ltots/app/  the parts that aren't Android's own (see above)
app/src/main/java/com/ltots/app/
  audio/     the real-time EQ processor, analyzer/FFT, output & bit-perfect handling
  data/      local library, per-song profiles, presets, theme & settings storage (per user), users,
             EQ profiles, picked icons; PlayLog (what `:playback` heard, on its way to the history)
  profiles/  switching user, exporting and importing looks, EQs and users
  ytm/       YouTube Music client: search, albums, playlists, artists, song details, links;
             YtmAccount (signed-in home & history for recommendations)
  recs/      Home tab: Recommender (taste, seeds, radios, AI vibes, shelves), SongPreview
  download/  yt-dlp engine, download queue, tagging/cover, background service
  identify/  song finder: clip audio (link/file/mic), music separator (ONNX), Shazam signature +
             client, Whisper lyrics listener (JNI), ranking, the finder's state, AI model downloads
  AppProcess.kt  which process this is: the screen's, `:playback` (owns the player), `:crash`
  playback/  background playback service + connection; PlaybackBridge (commands and state between
             the two processes), SpectrumStream (the visualizer's frames, only while one is open)
  ui/        glass system, Smoothness (frame-time watcher), screens (Home, Library, Playing/History,
             EQ, Get, Look, Profile, Sound), components
  ui/components/
    LiveVisual.kt       the analyzer loop (frame rate, Battery Saver, Smoothness, screen-off)
    SpectrumOutline.kt  points + outward normals + reach that a spectrum grows from (shared)
    CoverSpectrum.kt    CoverRing: the spectrum round the cover
    IconMask.kt         icon mode: picture → black/white mask → smooth outlines → distance fields
    IconRing.kt         icon mode: the outlines placed on screen, bar reach/width, band order
    IconSpectrum.kt     icon mode: loading/caching, drawing, fills, idle states
  ui/screens/LookIconSettings.kt  the icon controls in Look
app/src/main/cpp/  LToTS's own DSP (ltots/), Rubber Band (pitch/speed engine), whisper.cpp JNI bridge +
                   CMake build
app/src/test/  audio-chain tests, YouTube Music parser tests, colour tests, icon-mode tests, UI tests
```
