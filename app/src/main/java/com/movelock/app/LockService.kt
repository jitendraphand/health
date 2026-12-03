package com.movelock.app

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.time.Duration
import java.time.format.DateTimeFormatter

/**
 * Draws the full-screen lock as an accessibility overlay, above every app, the status bar,
 * the notification shade and the lock screen. It shows one of two separate locks:
 *
 * ACTIVITY lock (yesterday's activity goals missed): everything is blocked, incoming calls too.
 *   Temporary passes hide it without unlocking:
 *   - Emergency: the phone dialer only.
 *   - Health Connect fix: this app and Health Connect's permission screens only.
 *   Opening anything else ends the pass and the lock returns at once.
 *
 * USAGE lock (an app went over its daily limit; 22:15-03:00 IST): everything is blocked except
 *   phone calls. The dialer and the incoming/ongoing call screens stay usable.
 *
 * If both apply, the activity lock wins (it's stricter).
 */
class LockService : AccessibilityService() {

    companion object {
        private var ref: WeakReference<LockService>? = null
        private val main = Handler(Looper.getMainLooper())
        private const val PREVIEW_MS = 15_000L
        private const val TICK_UI_MS = 60_000L

        fun isRunning(): Boolean = ref?.get() != null

        /** Re-reads both locks and shows/hides the overlay. Callable from any thread. */
        fun refresh() {
            main.post { ref?.get()?.applyState() }
        }

        fun preview() {
            main.post { ref?.get()?.startPreview() }
        }

        private val HEALTH_CONNECT_PACKAGES = setOf(
            HealthReader.PROVIDER_PACKAGE,
            "com.android.healthconnect.controller",
            "com.google.android.healthconnect.controller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
        )
        private val CALL_PACKAGES = setOf(
            "com.android.server.telecom", "com.android.phone",
            "com.google.android.dialer", "com.android.dialer",
            "com.samsung.android.dialer", "com.samsung.android.incallui", "com.android.incallui",
        )
    }

    private enum class Mode { NONE, ACTIVITY, USAGE, PREVIEW }

    private data class Pass(val allowed: Set<String>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a")
    private val dateFmt = DateTimeFormatter.ofPattern("d MMM")
    private lateinit var wm: WindowManager
    private var overlay: View? = null
    private var shownMode = Mode.NONE
    private var pass: Pass? = null
    private var foregroundPkg: String? = null
    private var previewUntil = 0L
    private var cheatArmedUntil = 0L

    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            applyState()
            periodicChecks()
        }
    }

    private val uiTicker = object : Runnable {
        override fun run() {
            applyState()
            periodicChecks()
            main.postDelayed(this, TICK_UI_MS)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WindowManager::class.java)
        ref = WeakReference(this)
        ContextCompat.registerReceiver(
            this, screenOnReceiver,
            IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT) },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        Scheduler.ensureScheduled(this)
        applyState()
        main.postDelayed(uiTicker, TICK_UI_MS)
        scope.launch(Dispatchers.Default) {
            ActivityEngine.tick(this@LockService, "service-start")
            UsageEngine.tick(this@LockService, "service-start")
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        if (isIgnorable(pkg, event)) return
        foregroundPkg = pkg
        val p = pass
        if (p != null && pkg !in p.allowed) pass = null // Left the allowed screens: lock again.
        applyState()
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        main.removeCallbacks(uiTicker)
        runCatching { unregisterReceiver(screenOnReceiver) }
        hideOverlay()
        scope.cancel()
        if (ref?.get() === this) ref = null
        super.onDestroy()
    }

    /** System UI and the keyboard can appear on top of an app without leaving it. */
    private fun isIgnorable(pkg: String, event: AccessibilityEvent): Boolean {
        if (pkg == "com.android.systemui") return true
        if (event.className?.toString()?.contains("SoftInputWindow") == true) return true
        val ime = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return ime?.substringBefore('/') == pkg
    }

    /** Backup checks in case alarms are late: each lock is checked by its own engine. */
    private fun periodicChecks() {
        val last = Store(this).lastTick
        val activityStale = last == null || Duration.between(last, Ist.nowInstant()) >= Scheduler.LOCKED_INTERVAL
        if (Store(this).state.locked && activityStale) {
            scope.launch(Dispatchers.Default) { ActivityEngine.tick(this@LockService, "service-stale") }
        }
        // Re-check usage every minute while a limited app is open (for timely warnings), and in the
        // night window (so going over a limit locks at once).
        val now = Ist.now().toLocalDateTime()
        val inLimitedApp = foregroundPkg != null &&
            LimitPlans.limitsFor(UsageStore(this).plans, now.toLocalDate()).any { it.packageName == foregroundPkg }
        if (inLimitedApp || (UsageLockRules.nightOf(now) != null && !UsageEngine.isLocked(this))) {
            scope.launch(Dispatchers.Default) { UsageEngine.tick(this@LockService, "service-night") }
        }
    }

    private fun startPreview() {
        previewUntil = SystemClock.elapsedRealtime() + PREVIEW_MS
        applyState()
        main.postDelayed({ applyState() }, PREVIEW_MS + 100)
    }

    private fun currentMode(): Mode = when {
        Store(this).state.locked -> Mode.ACTIVITY
        UsageEngine.isLocked(this) -> Mode.USAGE
        SystemClock.elapsedRealtime() < previewUntil -> Mode.PREVIEW
        else -> Mode.NONE
    }

    private fun callPackages(): Set<String> {
        val tm = getSystemService(TelecomManager::class.java)
        val system = if (Build.VERSION.SDK_INT >= 29) tm?.systemDialerPackage else null
        return CALL_PACKAGES + setOfNotNull(tm?.defaultDialerPackage, system)
    }

    private fun applyState() {
        val mode = currentMode()
        if (mode != Mode.ACTIVITY) pass = null
        val show = when (mode) {
            Mode.NONE -> false
            Mode.PREVIEW -> true
            Mode.ACTIVITY -> pass == null
            Mode.USAGE -> foregroundPkg !in callPackages()
        }
        if (show) showOverlay(mode) else hideOverlay()
    }

    @SuppressLint("InflateParams")
    private fun showOverlay(mode: Mode) {
        val view = overlay ?: run {
            val themed = ContextThemeWrapper(this, R.style.Theme_MoveLock)
            val v = LayoutInflater.from(themed).inflate(R.layout.lock_overlay, null)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE,
            )
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            wm.addView(v, lp)
            bindButtons(v)
            overlay = v
            v
        }
        if (mode != shownMode) cheatArmedUntil = 0
        shownMode = mode
        render(view)
    }

    private fun hideOverlay() {
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
        shownMode = Mode.NONE
    }

    private fun bindButtons(v: View) {
        v.findViewById<Button>(R.id.btnCheck).setOnClickListener {
            it.isEnabled = false
            v.findViewById<TextView>(R.id.lastChecked).text = getString(R.string.checking)
            scope.launch {
                launch(Dispatchers.Default) { ActivityEngine.tick(this@LockService, "manual") }.join()
                it.isEnabled = true
                applyState()
            }
        }
        v.findViewById<Button>(R.id.btnCheat).setOnClickListener {
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs > cheatArmedUntil) {
                cheatArmedUntil = nowMs + 5_000
                render(v)
                main.postDelayed({ overlay?.let(::render) }, 5_100)
            } else {
                cheatArmedUntil = 0
                val mode = shownMode
                scope.launch {
                    when (mode) {
                        Mode.ACTIVITY -> ActivityEngine.useCheat(this@LockService)
                        Mode.USAGE -> UsageEngine.useCheat(this@LockService)
                        else -> {}
                    }
                    applyState()
                }
            }
        }
        v.findViewById<Button>(R.id.btnEmergency).setOnClickListener {
            if (shownMode == Mode.USAGE) {
                // Calls are allowed during the usage lock: the overlay hides while a call app is in front.
                runCatching { startActivity(Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                return@setOnClickListener
            }
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:112")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { startActivity(intent) }.isSuccess) {
                pass = Pass(callPackages() + packageName)
                hideOverlay()
            }
        }
        v.findViewById<Button>(R.id.btnFixHealth).setOnClickListener {
            val intent = Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_FIX_HEALTH, true)
            startActivity(intent)
            pass = Pass(HEALTH_CONNECT_PACKAGES + packageName)
            hideOverlay()
        }
        v.findViewById<Button>(R.id.btnClosePreview).setOnClickListener {
            previewUntil = 0
            applyState()
        }
    }

    private fun render(v: View) {
        when (shownMode) {
            Mode.USAGE -> renderUsage(v)
            else -> renderActivity(v, preview = shownMode == Mode.PREVIEW)
        }
    }

    private fun setVisible(v: View, id: Int, visible: Boolean) {
        v.findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun cheatButtonText(left: Int, normal: Int): String = when {
        left <= 0 -> getString(R.string.cheat_none_left)
        SystemClock.elapsedRealtime() < cheatArmedUntil -> getString(R.string.cheat_confirm, left - 1)
        else -> getString(normal, left)
    }

    private fun renderActivity(v: View, preview: Boolean) {
        val store = Store(this)
        val state = store.state
        val today = Ist.today()

        v.findViewById<TextView>(R.id.title).text =
            getString(if (preview) R.string.lock_title_preview else R.string.lock_title)
        val missedDay = (state.lockedOn ?: today).minusDays(1)
        v.findViewById<TextView>(R.id.subtitle).text =
            if (preview) getString(R.string.lock_subtitle_preview)
            else getString(R.string.lock_subtitle, missedDay.format(dateFmt))

        val goals = GoalPlans.goalsFor(store.plans, today)
        val reading = store.reading(today)
        v.findViewById<TextView>(R.id.progress).text =
            if (goals.isEmpty()) getString(R.string.no_goals_today)
            else goals.joinToString("\n") { g ->
                val value = reading?.totals?.get(g.type) ?: 0.0
                val mark = if (value >= g.target) "✓" else "•"
                "$mark ${g.type.label}: ${g.type.format(value)} / ${g.type.format(g.target)} ${g.type.unit}"
            }

        val last = store.lastTick
        v.findViewById<TextView>(R.id.lastChecked).text =
            if (last == null) "" else getString(R.string.last_checked, last.atZone(Ist.ZONE).format(timeFmt))

        val error = store.readError
        val showError = error != null && !preview
        v.findViewById<TextView>(R.id.error).text = getString(R.string.read_error, error ?: "")
        setVisible(v, R.id.error, showError)
        setVisible(v, R.id.btnFixHealth, showError)

        val left = ActivityEngine.cheatsLeftThisMonth(this)
        v.findViewById<Button>(R.id.btnCheat).apply {
            isEnabled = left > 0
            text = cheatButtonText(left, R.string.cheat_button)
        }
        v.findViewById<Button>(R.id.btnEmergency).setText(R.string.emergency)
        setVisible(v, R.id.lastChecked, true)
        setVisible(v, R.id.btnCheat, !preview)
        setVisible(v, R.id.btnCheck, !preview)
        setVisible(v, R.id.btnEmergency, !preview)
        setVisible(v, R.id.btnClosePreview, preview)
    }

    private fun renderUsage(v: View) {
        val store = UsageStore(this)
        val now = Ist.now().toLocalDateTime()
        val night = UsageLockRules.nightOf(now) ?: now.toLocalDate()
        val by = store.state.exceededBy[night]

        v.findViewById<TextView>(R.id.title).setText(R.string.night_lock_title)
        v.findViewById<TextView>(R.id.subtitle).text =
            if (by == UsageLockRules.UNREADABLE) getString(R.string.night_lock_unreadable)
            else getString(R.string.night_lock_subtitle, by ?: getString(R.string.an_app))

        val limits = LimitPlans.limitsFor(store.plans, night)
        val usage = store.todayUsage?.takeIf { it.first == night }?.second
        v.findViewById<TextView>(R.id.progress).text =
            if (usage == null) "" else limits.joinToString("\n") { l ->
                val used = usage[l.packageName] ?: 0L
                val mark = if (used >= l.minutes) "✗" else "•"
                "$mark ${l.label}: $used / ${l.minutes} min"
            }

        val left = UsageEngine.cheatsLeftThisMonth(this)
        v.findViewById<Button>(R.id.btnCheat).apply {
            isEnabled = left > 0
            text = cheatButtonText(left, R.string.night_cheat_button)
        }
        v.findViewById<Button>(R.id.btnEmergency).setText(R.string.phone_calls)
        setVisible(v, R.id.lastChecked, false)
        setVisible(v, R.id.error, false)
        setVisible(v, R.id.btnFixHealth, false)
        setVisible(v, R.id.btnCheck, false)
        setVisible(v, R.id.btnClosePreview, false)
        setVisible(v, R.id.btnCheat, true)
        setVisible(v, R.id.btnEmergency, true)
    }
}
