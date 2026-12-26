package com.ltots.app.rooms

import androidx.media3.common.util.UnstableApi
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the Rooms page shows, as JSON: Rooms runs in the process that plays, the page in the
 * screen's (see [com.ltots.app.playback.PlaybackBridge]).
 */
@UnstableApi
internal object RoomsJson {
    /** JSON has no NaN (a phone that hasn't measured something yet): such a value is left out. */
    private fun JSONObject.num(key: String, v: Double?) = apply { if (v != null && v.isFinite()) put(key, v) }
    private fun JSONObject.dbl(key: String, or: Double = 0.0): Double = optDouble(key, or)
    private fun <T> list(a: JSONArray?, f: (JSONObject) -> T): List<T> = if (a == null) emptyList() else List(a.length()) { f(a.getJSONObject(it)) }
    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else List(a.length()) { a.getString(it) }
    private fun <T> array(l: List<T>, f: (T) -> Any) = JSONArray().apply { l.forEach { put(f(it)) } }
    private fun pairs(l: List<Pair<String, String>>) = array(l) { JSONArray().put(it.first).put(it.second) }
    private fun pairs(a: JSONArray?): List<Pair<String, String>> =
        if (a == null) emptyList() else List(a.length()) { i -> a.getJSONArray(i).let { it.getString(0) to it.getString(1) } }

    fun of(u: Rooms.Ui): JSONObject = JSONObject()
        .put("role", u.role.name).put("avail", u.available).put("mode", u.mode.name).put("main", u.mainName)
        .put("members", array(u.members, ::member))
        .put("nearby", array(u.nearby) { JSONObject().put("id", it.id).put("n", it.name).put("main", it.isMain).put("ok", it.trusted) })
        .put("title", u.nowTitle).put("artist", u.nowArtist).put("playing", u.playing)
        .put("ebName", u.earbudsName).put("ebAddr", u.earbudsAddress).put("ebs", pairs(u.earbudChoices))
        .put("status", u.status).put("cal", u.calibration).put("calOn", u.calibrating).put("last", u.lastSwitch)
        .put("handing", u.handingOver).put("delay", u.delayMs).put("addrs", pairs(u.myAddresses)).put("port", u.port)
        .put("err", u.connectError).put("align", u.autoAlign)

    fun ui(o: JSONObject): Rooms.Ui = Rooms.Ui(
        role = runCatching { Rooms.Role.valueOf(o.optString("role")) }.getOrDefault(Rooms.Role.OFF),
        available = o.optBoolean("avail"),
        mode = runCatching { Rooms.Mode.valueOf(o.optString("mode")) }.getOrDefault(Rooms.Mode.EARBUDS),
        mainName = o.optString("main"),
        members = list(o.optJSONArray("members"), ::member),
        nearby = list(o.optJSONArray("nearby")) { Rooms.NearbyPhone(it.optString("id"), it.optString("n"), it.optBoolean("main"), it.optBoolean("ok")) },
        nowTitle = o.optString("title"), nowArtist = o.optString("artist"), playing = o.optBoolean("playing"),
        earbudsName = o.optString("ebName"), earbudsAddress = o.optString("ebAddr"), earbudChoices = pairs(o.optJSONArray("ebs")),
        status = o.optString("status"), calibration = o.optString("cal"), calibrating = o.optBoolean("calOn"), lastSwitch = o.optString("last"),
        handingOver = o.optBoolean("handing"), delayMs = o.optLong("delay"), myAddresses = pairs(o.optJSONArray("addrs")), port = o.optInt("port"),
        connectError = o.optString("err"), autoAlign = o.optBoolean("align", true),
    )

    private fun member(m: Rooms.Member): JSONObject = JSONObject()
        .put("id", m.id).put("n", m.name).put("main", m.isMain).put("me", m.isMe).put("out", m.output).put("eb", m.earbuds)
        .putOpt("rssi", m.rssi).put("rssiSrc", m.rssiSource).num("stall", m.stall).put("active", m.active).put("rend", m.rendering)
        .num("sync", m.syncMs).num("adj", m.adjustMs).put("plays", m.plays).put("clock", m.clockReady)
        .num("lat", m.latencyMs).num("margin", m.marginMs).put("ts", m.tailscale)
        .put("outs", array(m.outputs) { JSONObject().put("k", it.key).put("n", it.name).put("t", it.kind) })
        .put("sel", JSONArray(m.selected))
        .put("sinks", array(m.sinks) {
            JSONObject().put("k", it.key).put("n", it.name).put("r", it.rendering).num("sync", it.syncMs).num("lat", it.latencyMs)
                .put("ok", it.routedOk).put("to", it.routedTo).num("adj", it.adjustMs)
        })

    private fun member(o: JSONObject): Rooms.Member = Rooms.Member(
        id = o.optString("id"), name = o.optString("n"), isMain = o.optBoolean("main"), isMe = o.optBoolean("me"),
        output = o.optString("out"), earbuds = o.optBoolean("eb"),
        rssi = if (o.has("rssi")) o.getInt("rssi") else null, rssiSource = o.optString("rssiSrc"),
        stall = o.dbl("stall"), active = o.optBoolean("active"), rendering = o.optBoolean("rend"),
        syncMs = if (o.has("sync")) o.dbl("sync") else null, adjustMs = o.dbl("adj"), plays = o.optBoolean("plays"), clockReady = o.optBoolean("clock"),
        latencyMs = if (o.has("lat")) o.dbl("lat") else null, marginMs = if (o.has("margin")) o.dbl("margin") else null,
        tailscale = o.optBoolean("ts"),
        outputs = list(o.optJSONArray("outs")) { Rooms.OutputChoice(it.optString("k"), it.optString("n"), it.optString("t")) },
        selected = strings(o.optJSONArray("sel")),
        sinks = list(o.optJSONArray("sinks")) {
            Rooms.OutputState(it.optString("k"), it.optString("n"), it.optBoolean("r"), it.dbl("sync"), it.dbl("lat"), it.optBoolean("ok", true), it.optString("to"), it.dbl("adj"))
        },
    )
}
