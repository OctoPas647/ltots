package com.ltots.app.playback

import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import com.ltots.app.AppProcess
import com.ltots.app.CrashReport
import com.ltots.app.audio.AudioEngine
import com.ltots.app.audio.EqState
import com.ltots.app.audio.OutputDevice
import com.ltots.app.audio.PhoneEq
import com.ltots.app.audio.PhoneEqLayout
import com.ltots.app.audio.PowerStats
import com.ltots.app.audio.StreamInfo
import com.ltots.app.data.AppSettings
import com.ltots.app.data.Awake
import com.ltots.app.data.Json
import com.ltots.app.data.PlayLog
import com.ltots.app.data.SongProfile
import com.ltots.app.data.StatsThread
import com.ltots.app.data.Store
import com.ltots.app.rooms.Rooms
import com.ltots.app.rooms.RoomsJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The line between LToTS's screen and the music, which live in two processes (see [AppProcess]).
 * It runs over the media session's own connection, so there's nothing extra to keep open:
 *
 *  - **Screen → `:playback`**: one session command ([COMMAND]) carrying an operation ([Op]).
 *    Edits travel as the finished value ("this song's sound is now …"), never as a change to
 *    apply, so a command that's repeated or overtaken does no harm.
 *  - **`:playback` → screen**: its state in [Section]s, small pieces of JSON in the session
 *    extras of the screen's own controller. The whole of it when the screen connects, afterwards
 *    only the sections that changed, when they change ([Publisher]). With no screen connected
 *    nothing follows the state and nothing is turned into JSON: listening with the screen off
 *    doesn't pay for any of this.
 *
 * **Edits and echoes.** The screen shows an edit at once and `:playback` reports it back a few
 * milliseconds later, when the slider may have moved on. So every command has a number and the
 * state says which one it includes ([ACK]); a [Section.SOUND] older than the last edit waits.
 *
 * Only LToTS itself (the same Android user id) may use the command or gets the state: the media
 * session is open to other apps (the car, the watch), and they see just the player.
 */
@UnstableApi
object PlaybackBridge {
    private const val ACTION = "com.ltots.app.BRIDGE"
    val COMMAND = SessionCommand(ACTION, Bundle.EMPTY)

    /** Connection hint of the screen's controller. */
    const val HINT_SCREEN = "ltots.screen"

    /** What a command asks for. */
    enum class Op {
        /** First thing on a connection: the settings, whether LToTS is on screen, a token that dies with the screen's process. */
        HELLO,
        /** LToTS came to the screen or left it. */
        FRONT,
        /** A sign of someone awake (see [Awake]). */
        AWAKE,
        /** Edits, saved already by the screen's process. */
        SETTINGS, DEFAULT_EQ, PROFILE,
        /** Another user is in use now; their files are saved. */
        RELOAD_USER,
        TIMER_START, TIMER_CANCEL, TIMER_TOGGLE,
        CLEAR_PRERENDER,
        /** The history was cleared: the song that's playing starts a new entry. */
        RESTART_PLAY_LOG,
        ROOMS,
        SPECTRUM_ON, SPECTRUM_OFF,
    }

    private const val OP = "op"
    private const val SEQ = "seq"
    /** In the state: the number of the last command it includes. */
    const val ACK = "ack"
    internal const val VALUE = "v"
    internal const val KEY = "key"
    internal const val BINDER = "binder"

    /** A piece of the state; [read] turns it into JSON, [changes] says when it may have changed. */
    enum class Section(internal val changes: () -> Flow<*>, internal val read: () -> JSONObject) {
        PLAY(
            { with(AudioEngine) { merge(direct, passedBy, isPlaying, songUri, batteryEqActive, screenOffModes, streamInfo) } },
            {
                val s = AudioEngine.playState()
                JSONObject().put("direct", s.direct).put("playing", s.playing).putOpt("uri", s.uri?.toString())
                    .put("batteryEq", s.batteryEq).put("offModes", s.screenOffModes).put("bassBlocked", s.bassBlocked).put("passedBy", s.passedBy)
                    .put("info", JSONArray().put(s.info.sampleRate).put(s.info.channels).put(s.info.inputEncoding).put(s.info.outputEncoding))
            },
        ),
        /** The song that's playing and how it's to sound: always together, so an edit never lands on another song. */
        SOUND(
            { with(AudioEngine) { merge(songKey, songProfile, defaultEq, pitchCents, speed, tape) } },
            {
                with(AudioEngine) {
                    JSONObject().putOpt("key", songKey.value).putOpt("profile", songProfile.value?.let { Json.profile(it) })
                        .put("eq", Json.eq(defaultEq.value)).put("cents", pitchCents.value).put("speed", speed.value.toDouble()).put("tape", tape.value)
                }
            },
        ),
        OUTPUT(
            { merge(AudioEngine.output.device, AudioEngine.output.bitPerfectStatus, AudioEngine.output.delayMs) },
            { with(AudioEngine.output) { JSONObject().put("name", device.value.name).put("kind", device.value.kind.name).put("bitPerfect", bitPerfectStatus.value).put("delay", delayMs.value) } },
        ),
        PHONE_EQ({ AudioEngine.phoneEq.status }, { phoneEqJson(AudioEngine.phoneEq.status.value) }),
        POWER({ PowerStats.session }, { JSONObject().putOpt("s", PowerStats.session.value?.let { PowerStats.json(it) }) }),
        TIMER(
            { SleepTimer.state },
            { JSONObject().apply { SleepTimer.state.value?.let { put("ends", it.endsAt).put("finishing", it.finishing).put("fading", it.fading) } } },
        ),
        ROOMS(
            { merge(Rooms.ui, Rooms.pairing) },
            {
                JSONObject().put("ui", RoomsJson.of(Rooms.ui.value))
                    .putOpt("pair", Rooms.pairing.value?.let { JSONObject().put("peer", it.peerName).put("code", it.code) })
            },
        ),
        /** How many lines the play log has had: a new number means there's something to add to the history. */
        PLAYS({ PlayLog.version }, { JSONObject().put("n", PlayLog.version.value) }),
    }

    private fun floats(a: Iterable<Float>) = JSONArray().apply { a.forEach { put(it.toDouble()) } }
    private fun floats(a: JSONArray?): List<Float> = if (a == null) emptyList() else List(a.length()) { a.getDouble(it).toFloat() }

    internal fun phoneEqJson(s: PhoneEq.Status): JSONObject = when (s) {
        PhoneEq.Status.Off -> JSONObject()
        PhoneEq.Status.Idle -> JSONObject().put("idle", true)
        is PhoneEq.Status.Unavailable -> JSONObject().put("why", s.reason)
        is PhoneEq.Status.Ready -> JSONObject().put("levels", floats(s.levels.asIterable())).put("bass", s.bassDb.toDouble())
            .put("c", floats(s.layout.centersHz)).put("lo", floats(s.layout.lowHz)).put("hi", floats(s.layout.highHz))
            .put("min", s.layout.minDb.toDouble()).put("max", s.layout.maxDb.toDouble())
    }

    internal fun phoneEqOf(o: JSONObject): PhoneEq.Status = when {
        o.has("why") -> PhoneEq.Status.Unavailable(o.getString("why"))
        o.optBoolean("idle") -> PhoneEq.Status.Idle
        o.has("levels") -> PhoneEq.Status.Ready(
            PhoneEqLayout(floats(o.optJSONArray("c")), floats(o.optJSONArray("lo")), floats(o.optJSONArray("hi")), o.optDouble("min", -15.0).toFloat(), o.optDouble("max", 15.0).toFloat()),
            floats(o.optJSONArray("levels")).toFloatArray(), o.optDouble("bass", 0.0).toFloat(),
        )
        else -> PhoneEq.Status.Off
    }

    private val main = Handler(Looper.getMainLooper())

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    // ============================================================================================
    // The screen's side

    private class Command(val op: Op, val key: String?, val args: Bundle)

    /** Commands not sent yet, in order (under its own lock). */
    private val waiting = ArrayDeque<Command>()
    private var lastSeq = 0L
    private var app: Context? = null
    /** How a command leaves; null while there's no connection. Main thread. */
    private var out: ((Bundle) -> Unit)? = null
    /** Sections that arrived but are older than the last edit. */
    private val held = HashMap<Section, String>()
    private var front = false
    /** Dies with this process, and `:playback` notices. */
    private val token by lazy { Binder() }

    /** In the screen's process, at its start. */
    fun startClient(context: Context) {
        app = context.applicationContext
        Awake.relay = { if (out != null) send(Op.AWAKE, "") }
    }

    /**
     * Queues a command and sends it as soon as there's a connection (made if need be). With [key]
     * a newer one replaces one still waiting: only the last value of a setting matters.
     */
    private fun send(op: Op, key: String? = null, args: Bundle.() -> Unit = {}) {
        val b = Bundle().apply(args)
        synchronized(waiting) {
            if (key != null) waiting.removeAll { it.op == op && it.key == key }
            b.putString(OP, op.name)
            b.putLong(SEQ, ++lastSeq)
            waiting.addLast(Command(op, key, b))
        }
        onMain(::drain)
    }

    private fun drain() {
        val o = out
        if (o == null) {
            app?.let { PlayerConnection.connect(it) }
            return
        }
        while (true) {
            val c = synchronized(waiting) { waiting.removeFirstOrNull() } ?: return
            o(c.args)
        }
    }

    /** Connected: [state] is everything `:playback` knows, [send] carries commands to it. Main thread. */
    internal fun connected(state: Bundle, send: (Bundle) -> Unit) {
        held.clear()
        synchronized(waiting) { if (waiting.isEmpty()) lastSeq = 0L }
        val hello = Bundle().apply {
            putString(OP, Op.HELLO.name)
            putBoolean("front", front)
            putString(VALUE, Json.settings(AudioEngine.settings.value).toString())
            putBinder(BINDER, token)
        }
        // The first command: the settings are right before anything else is.
        send(hello)
        out = send
        received(state)
        drain()
        RemoteSpectrum.reconnected()
    }

    internal fun disconnected() {
        out = null
        held.clear()
    }

    /** State from `:playback`: all of it, or the sections that changed. Main thread. */
    internal fun received(b: Bundle) {
        for (s in Section.entries) b.getString(s.name)?.let { held[s] = it }
        val upToDate = b.getLong(ACK, 0L) >= synchronized(waiting) { lastSeq }
        val it = held.iterator()
        while (it.hasNext()) {
            val (section, json) = it.next()
            // From before the last edit: the answer to that edit is on its way.
            if (section == Section.SOUND && !upToDate) continue
            it.remove()
            runCatching { show(section, JSONObject(json)) }.onFailure { e -> CrashReport.handled("PlaybackBridge.$section", e) }
        }
    }

    private fun show(section: Section, o: JSONObject) {
        when (section) {
            Section.PLAY -> {
                val i = o.getJSONArray("info")
                AudioEngine.mirror(
                    AudioEngine.PlayState(
                        o.getBoolean("direct"), o.getBoolean("playing"), o.optString("uri").takeIf { it.isNotEmpty() }?.let(Uri::parse),
                        o.getBoolean("batteryEq"), o.getBoolean("offModes"), o.getBoolean("bassBlocked"),
                        StreamInfo(i.getInt(0), i.getInt(1), i.getInt(2), i.getInt(3)), o.optBoolean("passedBy"),
                    )
                )
            }
            Section.SOUND -> AudioEngine.mirror(
                if (o.has("key")) o.getString("key") else null, o.optJSONObject("profile")?.let { Json.profile(it) },
                Json.eq(o.getJSONObject("eq")), o.getInt("cents"), o.getDouble("speed").toFloat(), o.getBoolean("tape"),
            )
            Section.OUTPUT -> AudioEngine.output.show(o.getString("name"), OutputDevice.Kind.valueOf(o.getString("kind")), o.getString("bitPerfect"), o.getInt("delay"))
            Section.PHONE_EQ -> AudioEngine.phoneEq.show(phoneEqOf(o))
            Section.POWER -> PowerStats.show(o.optJSONObject("s")?.let { PowerStats.parse(it) })
            Section.TIMER -> SleepTimer.show(if (o.has("ends")) SleepTimer.State(o.getLong("ends"), o.getBoolean("finishing"), o.getBoolean("fading")) else null)
            Section.ROOMS -> Rooms.show(RoomsJson.ui(o.getJSONObject("ui")), o.optJSONObject("pair")?.let { it.getString("peer") to it.getString("code") })
            Section.PLAYS -> StatsThread.post { PlayLog.fold() }
        }
    }

    // ---- what the screen asks for -----------------------------------------------------------------

    internal fun front(on: Boolean) {
        front = on
        // Not connected: the greeting says it (and with LToTS leaving there's nobody to tell).
        if (out != null) send(Op.FRONT, "") { putBoolean(VALUE, on) }
    }

    internal fun settings(s: AppSettings) = send(Op.SETTINGS, "") { putString(VALUE, Json.settings(s).toString()) }
    internal fun defaultEq(eq: EqState) = send(Op.DEFAULT_EQ, "") { putString(VALUE, Json.eq(eq).toString()) }
    internal fun profile(key: String, p: SongProfile?) = send(Op.PROFILE, key) {
        putString(KEY, key)
        putString(VALUE, p?.takeUnless { it.isEmpty }?.let { Json.profile(it).toString() })
    }
    internal fun reloadForUser() = send(Op.RELOAD_USER)
    internal fun startTimer(minutes: Int) = send(Op.TIMER_START) { putInt(VALUE, minutes) }
    internal fun cancelTimer() = send(Op.TIMER_CANCEL)
    internal fun toggleTimer() = send(Op.TIMER_TOGGLE)
    internal fun clearPreRendered() = send(Op.CLEAR_PRERENDER)
    /** (Used in either process: the log is wherever the player is.) */
    fun restartPlayLog() { if (AudioEngine.remote) send(Op.RESTART_PLAY_LOG) else StatsThread.post { PlayLog.restart() } }
    internal fun rooms(what: String, args: JSONObject) = send(Op.ROOMS) { putString(KEY, what); putString(VALUE, args.toString()) }
    internal fun spectrumOn(sink: IBinder, p: SpectrumStream.Params) {
        if (out != null) send(Op.SPECTRUM_ON) { putBinder(BINDER, sink); p.into(this) }
    }
    internal fun spectrumOff(sink: IBinder) {
        if (out != null) send(Op.SPECTRUM_OFF) { putBinder(BINDER, sink) }
    }

    /** For tests: as in a process that has just started. */
    internal fun resetClientForTest() {
        synchronized(waiting) { waiting.clear(); lastSeq = 0L }
        out = null; held.clear(); front = false; app = null
        Awake.relay = null
    }

    // ============================================================================================
    // The music's side

    /** How many sections have been turned into JSON (tests: none without a screen). */
    @Volatile internal var encoded = 0
        private set

    private fun encode(s: Section): String { encoded++; return s.read().toString() }

    /** The screen's controller, from LToTS's own process: nobody else gets the state or may send commands. */
    internal fun isScreen(c: MediaSession.ControllerInfo): Boolean =
        c.uid == Process.myUid() && c.connectionHints.getBoolean(HINT_SCREEN)

    /**
     * Follows the state while a screen is connected and passes on what changes. One per
     * [PlaybackService]; main thread. [post] sends extras to one screen.
     */
    internal class Publisher(private val service: Context, private val post: (MediaSession.ControllerInfo, Bundle) -> Unit) {
        private class Screen(val info: MediaSession.ControllerInfo) {
            var ack = 0L
            var toldAck = 0L
            var token: IBinder? = null
            var death: IBinder.DeathRecipient? = null
        }

        private val screens = ArrayList<Screen>()
        private var scope: CoroutineScope? = null
        private val dirty = java.util.EnumSet.noneOf(Section::class.java)
        /** What the screens have. */
        private val told = HashMap<Section, String>()
        private var scheduled = false
        private val flush = Runnable { scheduled = false; flushNow() }

        val spectrum = SpectrumStream()
        val connectedScreens: Int get() = screens.size

        /** Everything, for a screen that's connecting. */
        fun snapshot(): Bundle = Bundle().apply {
            // Those already connected (never more than one in practice) are told too.
            if (screens.isNotEmpty()) flushNow() else told.clear()
            for (s in Section.entries) {
                val json = told[s] ?: runCatching { encode(s) }.getOrElse { e -> CrashReport.handled("PlaybackBridge.$s", e); null } ?: continue
                told[s] = json
                putString(s.name, json)
            }
        }

        fun connected(info: MediaSession.ControllerInfo) {
            if (screens.any { it.info == info }) return
            screens += Screen(info)
            if (scope != null) return
            val sc = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CrashReport.guard("bridge"))
            scope = sc
            for (s in Section.entries) sc.launch { s.changes().collect { changed(s) } }
        }

        fun disconnected(info: MediaSession.ControllerInfo) {
            val gone = screens.filter { it.info == info }
            if (gone.isEmpty()) return
            screens.removeAll(gone.toSet())
            for (g in gone) g.death?.let { d -> runCatching { g.token?.unlinkToDeath(d, 0) } }
            if (screens.isNotEmpty()) return
            // Nobody looks any more: nothing is followed, worked out or timed for a screen.
            scope?.cancel(); scope = null
            main.removeCallbacks(flush); scheduled = false
            dirty.clear(); told.clear()
            spectrum.clear()
            // However it ended (closed, or Android took its process away), LToTS isn't in front now.
            if (AppProcess.isPlayback) AudioEngine.setAppInFront(false)
        }

        fun close() { for (s in screens.toList()) disconnected(s.info) }

        private fun changed(s: Section) {
            dirty += s
            schedule()
        }

        private fun schedule() {
            if (scheduled || screens.isEmpty()) return
            scheduled = true
            main.post(flush)
        }

        private fun flushNow() {
            val b = Bundle()
            for (s in dirty) {
                val json = runCatching { encode(s) }.getOrElse { e -> CrashReport.handled("PlaybackBridge.$s", e); null } ?: continue
                if (told.put(s, json) != json) b.putString(s.name, json)
            }
            dirty.clear()
            for (s in screens) {
                if (b.isEmpty && s.ack == s.toldAck) continue
                s.toldAck = s.ack
                post(s.info, Bundle(b).apply { putLong(ACK, s.ack) })
            }
        }

        /** A command from a screen. Whatever it changes goes back with its number. */
        fun handle(info: MediaSession.ControllerInfo, b: Bundle) {
            val screen = screens.firstOrNull { it.info == info } ?: return
            val op = runCatching { Op.valueOf(b.getString(OP)!!) }.getOrNull() ?: return
            runCatching { run(screen, op, b) }.onFailure { CrashReport.handled("PlaybackBridge.$op", it) }
            val seq = b.getLong(SEQ, 0L)
            if (seq > screen.ack) {
                screen.ack = seq
                schedule()
            }
        }

        private fun run(screen: Screen, op: Op, b: Bundle) {
            fun json() = JSONObject(b.getString(VALUE) ?: "{}")
            when (op) {
                Op.HELLO -> {
                    AudioEngine.settingsFromScreen(Json.settings(json()))
                    b.getBinder(BINDER)?.let { watch(screen, it) }
                    AudioEngine.setAppInFront(b.getBoolean("front"))
                }
                Op.FRONT -> AudioEngine.setAppInFront(b.getBoolean(VALUE))
                Op.AWAKE -> Awake.mark()
                Op.SETTINGS -> AudioEngine.settingsFromScreen(Json.settings(json()))
                Op.DEFAULT_EQ -> AudioEngine.defaultEqFromScreen(Json.eq(json()))
                Op.PROFILE -> AudioEngine.profileFromScreen(b.getString(KEY)!!, b.getString(VALUE)?.let { Json.profile(JSONObject(it)) })
                Op.RELOAD_USER -> {
                    // What was heard so far is the last user's, and stays with them.
                    StatsThread.post { PlayLog.onPlaying(false); PlayLog.reset() }
                    StatsThread.post { Store.reopen(); main.post { AudioEngine.reloadForUser() } }
                }
                Op.TIMER_START -> SleepTimer.start(service, b.getInt(VALUE))
                Op.TIMER_CANCEL -> SleepTimer.cancel()
                Op.TIMER_TOGGLE -> SleepTimer.toggle(service)
                Op.CLEAR_PRERENDER -> AudioEngine.clearPreRendered()
                Op.RESTART_PLAY_LOG -> StatsThread.post { PlayLog.restart() }
                Op.ROOMS -> Rooms.fromScreen(service, b.getString(KEY)!!, json())
                Op.SPECTRUM_ON -> b.getBinder(BINDER)?.let { spectrum.subscribe(it, SpectrumStream.Params.from(b)) }
                Op.SPECTRUM_OFF -> b.getBinder(BINDER)?.let { spectrum.unsubscribe(it) }
            }
        }

        /** Media3 only notices that a screen's process ended when it next has something for it; this is told at once. */
        private fun watch(screen: Screen, token: IBinder) {
            if (screen.token != null) return
            val death = IBinder.DeathRecipient { onMain { disconnected(screen.info) } }
            try {
                token.linkToDeath(death, 0)
                screen.token = token
                screen.death = death
            } catch (_: RemoteException) {
                main.post { disconnected(screen.info) } // gone already
            }
        }
    }
}
