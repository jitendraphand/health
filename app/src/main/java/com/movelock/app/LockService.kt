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
import java.time.Duration
import java.time.format.DateTimeFormatter
import java.lang.ref.WeakReference

/**
 * Shows a full-screen accessibility overlay while the phone is locked. The overlay sits
 * above every app, the status bar, the notification shade and the lock screen.
 *
 * Two temporary "passes" hide it without unlocking:
 * - Emergency: the phone dialer only, so emergency numbers can be called.
 * - Health Connect fix: this app and Health Connect's permission screens only, so a broken
 *   permission can be repaired (otherwise the lock could never be lifted).
 * Opening anything else ends the pass and the overlay returns immediately.
 */
class LockService : AccessibilityService() {

    companion object {
        private var ref: WeakReference<LockService>? = null
        private val main = Handler(Looper.getMainLooper())
        private const val PREVIEW_MS = 15_000L
        private const val TICK_UI_MS = 60_000L

        fun isRunning(): Boolean = ref?.get() != null

        /** Re-reads state and shows/hides the overlay. Callable from any thread. */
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
        private val DIALER_PACKAGES = setOf(
            "com.android.server.telecom", "com.android.phone",
            "com.google.android.dialer", "com.android.dialer",
            "com.samsung.android.dialer", "com.samsung.android.incallui", "com.android.incallui",
        )
    }

    private data class Pass(val allowed: Set<String>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a")
    private val dateFmt = DateTimeFormatter.ofPattern("d MMM")
    private lateinit var wm: WindowManager
    private var overlay: View? = null
    private var pass: Pass? = null
    private var previewUntil = 0L
    private var cheatArmedUntil = 0L

    private val screenOnReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            applyState()
            if (Store(context).state.locked) tickIfStale()
        }
    }

    private val uiTicker = object : Runnable {
        override fun run() {
            applyState()
            if (Store(this@LockService).state.locked) tickIfStale()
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
        scope.launch(Dispatchers.Default) { Engine.tick(this@LockService, "service-start") }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val p = pass
        if (p != null && pkg !in p.allowed && !isIgnorable(pkg, event)) {
            pass = null // Left the allowed screens: lock again.
        }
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

    /** System UI and the keyboard can appear on top of an allowed app without leaving it. */
    private fun isIgnorable(pkg: String, event: AccessibilityEvent): Boolean {
        if (pkg == "com.android.systemui") return true
        if (event.className?.toString()?.contains("SoftInputWindow") == true) return true
        val ime = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        return ime?.substringBefore('/') == pkg
    }

    private fun tickIfStale() {
        val last = Store(this).lastTick
        val stale = last == null || Duration.between(last, Ist.nowInstant()) >= Scheduler.LOCKED_INTERVAL
        if (stale) scope.launch(Dispatchers.Default) { Engine.tick(this@LockService, "service-stale") }
    }

    private fun startPreview() {
        previewUntil = SystemClock.elapsedRealtime() + PREVIEW_MS
        applyState()
        main.postDelayed({ applyState() }, PREVIEW_MS + 100)
    }

    private fun isPreview() = SystemClock.elapsedRealtime() < previewUntil

    private fun applyState() {
        val locked = Store(this).state.locked
        if (!locked) pass = null
        val show = (locked && pass == null) || isPreview()
        if (show) showOverlay() else hideOverlay()
    }

    @SuppressLint("InflateParams")
    private fun showOverlay() {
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
        render(view)
    }

    private fun hideOverlay() {
        overlay?.let { runCatching { wm.removeView(it) } }
        overlay = null
    }

    private fun bindButtons(v: View) {
        v.findViewById<Button>(R.id.btnCheck).setOnClickListener {
            it.isEnabled = false
            v.findViewById<TextView>(R.id.lastChecked).text = getString(R.string.checking)
            scope.launch {
                launch(Dispatchers.Default) { Engine.tick(this@LockService, "manual") }.join()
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
                scope.launch { Engine.useCheat(this@LockService); applyState() }
            }
        }
        v.findViewById<Button>(R.id.btnEmergency).setOnClickListener {
            val allowed = DIALER_PACKAGES + packageName + defaultDialers()
            val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:112"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { startActivity(intent) }.isSuccess) {
                pass = Pass(allowed)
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

    private fun defaultDialers(): Set<String> {
        val tm = getSystemService(TelecomManager::class.java) ?: return emptySet()
        val system = if (Build.VERSION.SDK_INT >= 29) tm.systemDialerPackage else null
        return setOfNotNull(tm.defaultDialerPackage, system)
    }

    private fun render(v: View) {
        val store = Store(this)
        val state = store.state
        val preview = isPreview() && !state.locked
        val today = Ist.today()
        val plans = store.plans

        v.findViewById<TextView>(R.id.title).text =
            getString(if (preview) R.string.lock_title_preview else R.string.lock_title)
        val missedDay = (state.lockedOn ?: today).minusDays(1)
        v.findViewById<TextView>(R.id.subtitle).text =
            if (preview) getString(R.string.lock_subtitle_preview)
            else getString(R.string.lock_subtitle, missedDay.format(dateFmt))

        val goals = GoalPlans.goalsFor(plans, today)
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
        v.findViewById<TextView>(R.id.error).apply {
            visibility = if (error != null && !preview) View.VISIBLE else View.GONE
            text = getString(R.string.read_error, error ?: "")
        }
        v.findViewById<Button>(R.id.btnFixHealth).visibility =
            if (error != null && !preview) View.VISIBLE else View.GONE

        val left = Engine.cheatsLeftThisMonth(this)
        v.findViewById<Button>(R.id.btnCheat).apply {
            visibility = if (preview) View.GONE else View.VISIBLE
            isEnabled = left > 0
            text = when {
                left <= 0 -> getString(R.string.cheat_none_left)
                SystemClock.elapsedRealtime() < cheatArmedUntil -> getString(R.string.cheat_confirm, left - 1)
                else -> getString(R.string.cheat_button, left)
            }
        }
        v.findViewById<Button>(R.id.btnCheck).visibility = if (preview) View.GONE else View.VISIBLE
        v.findViewById<Button>(R.id.btnEmergency).visibility = if (preview) View.GONE else View.VISIBLE
        v.findViewById<Button>(R.id.btnClosePreview).visibility = if (preview) View.VISIBLE else View.GONE
    }
}
