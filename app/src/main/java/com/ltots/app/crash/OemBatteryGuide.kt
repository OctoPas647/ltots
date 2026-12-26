package com.ltots.app.crash

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.ltots.app.CrashReport

/**
 * How to stop this phone's own battery manager from ending LToTS while it plays. Android itself
 * leaves a playing app alone, but many makers add a manager that doesn't, each with its own
 * switches in its own place, and no app can change them: only the person can. This knows the
 * steps for the phone's maker and the settings page closest to them.
 */
object OemBatteryGuide {
    enum class Oem(val label: String) {
        XIAOMI("Xiaomi · HyperOS / MIUI"),
        SAMSUNG("Samsung · One UI"),
        OPPO("OnePlus / Oppo / realme · OxygenOS / ColorOS"),
        VIVO("vivo / iQOO · Funtouch OS / OriginOS"),
        HUAWEI("Huawei / Honor · EMUI / MagicOS"),
        MOTOROLA("Motorola"),
        GENERIC("Android"),
    }

    data class Guide(val oem: Oem, val steps: List<String>)

    /** The maker, from the names the phone gives itself (a POCO's manufacturer is Xiaomi, its brand POCO). */
    fun detect(manufacturer: String? = Build.MANUFACTURER, brand: String? = Build.BRAND): Oem {
        val names = listOfNotNull(manufacturer, brand).map { it.trim().lowercase() }
        fun any(vararg makers: String) = names.any { n -> makers.any { n == it || n.startsWith("$it ") } }
        return when {
            any("xiaomi", "redmi", "poco", "blackshark") -> Oem.XIAOMI
            any("samsung") -> Oem.SAMSUNG
            any("oneplus", "oppo", "realme") -> Oem.OPPO
            any("vivo", "iqoo") -> Oem.VIVO
            any("huawei", "honor") -> Oem.HUAWEI
            any("motorola", "moto") -> Oem.MOTOROLA
            else -> Oem.GENERIC
        }
    }

    fun guide(oem: Oem = detect()): Guide = Guide(
        oem,
        when (oem) {
            Oem.XIAOMI -> listOf(
                "Open Settings › Apps › Manage apps › LToTS.",
                "Turn on Autostart (Background autostart).",
                "Tap Battery saver and choose No restrictions.",
                "Open Recents, hold LToTS and tap the lock, so cleaning up doesn't close it.",
            )
            Oem.SAMSUNG -> listOf(
                "Open Settings › Apps › LToTS › Battery and choose Unrestricted.",
                "Open Settings › Battery › Background usage limits.",
                "Add LToTS to Never auto sleeping apps, and check it isn't under Sleeping or Deep sleeping apps.",
            )
            Oem.OPPO -> listOf(
                "Open Settings › Apps › App management › LToTS › Battery usage.",
                "Turn on Allow background activity and, if it's there, Allow auto launch.",
                "Open Recents, tap ⋮ on LToTS and choose Lock.",
            )
            Oem.VIVO -> listOf(
                "Open Settings › Battery › Background power consumption management › LToTS.",
                "Choose Don't restrict background power usage.",
                "Open Settings › Apps › Permissions › Autostart and turn LToTS on.",
            )
            Oem.HUAWEI -> listOf(
                "Open Settings › Battery › App launch.",
                "Turn off Manage automatically for LToTS.",
                "In the list that opens, leave Auto-launch, Secondary launch and Run in background on.",
            )
            Oem.MOTOROLA -> listOf(
                "Open Settings › Apps › LToTS › App battery usage.",
                "Tap Allow background usage and choose Unrestricted.",
            )
            Oem.GENERIC -> listOf(
                "Open Settings › Apps › LToTS › App battery usage.",
                "Choose Unrestricted.",
            )
        },
    )

    /** Android's own battery optimisation already leaves LToTS alone (the maker's may still not). */
    fun isExempt(context: Context): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }.getOrDefault(false)

    /**
     * The settings pages to try, best first. The makers' own pages aren't part of Android: they
     * move between versions and some refuse other apps, so the last ones are Android's, which are
     * always there.
     */
    @SuppressLint("BatteryLife") // a music player that keeps playing with the screen off is what the exemption is for
    fun intents(context: Context, oem: Oem = detect(), exempt: Boolean = isExempt(context)): List<Intent> {
        val pkg = context.packageName
        fun page(app: String, screen: String) = Intent().setComponent(ComponentName(app, screen))
        val own = when (oem) {
            Oem.XIAOMI -> listOf(
                page("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
                    .putExtra("package_name", pkg).putExtra("package_label", "LToTS"),
                page("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            )
            Oem.SAMSUNG -> listOf(
                page("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
                page("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
            )
            Oem.OPPO -> listOf(
                page("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                page("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
                page("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
            )
            Oem.VIVO -> listOf(
                page("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                page("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
            )
            Oem.HUAWEI -> listOf(
                page("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                page("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            )
            Oem.MOTOROLA, Oem.GENERIC -> emptyList()
        }
        val self = Uri.parse("package:$pkg")
        // Asking again once it's allowed would open nothing at all.
        val ask = if (exempt) emptyList() else listOf(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self))
        return (own + ask + Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self)).map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    }

    /** Opens the closest settings page this phone has. False when not even Android's own opened. */
    fun open(context: Context, oem: Oem = detect()): Boolean = openFirst(context, intents(context, oem))

    /** Android's own question ("Let app always run in background?"), else LToTS's page in Settings. */
    fun askAndroid(context: Context): Boolean = openFirst(context, intents(context, Oem.GENERIC))

    /** Tried rather than looked up: Android hides other apps' screens from a look-up. */
    private fun openFirst(context: Context, pages: List<Intent>): Boolean = pages.any { page ->
        try {
            context.startActivity(page)
            true
        } catch (_: android.content.ActivityNotFoundException) {
            false // not on this phone, or this version of it
        } catch (e: SecurityException) {
            CrashReport.handled("OemBatteryGuide.open", e) // there, but not for other apps
            false
        }
    }
}
