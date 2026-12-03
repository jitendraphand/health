package com.movelock.app

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FIX_HEALTH = "fix_health"
    }

    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a")
    private lateinit var reader: HealthReader
    private lateinit var store: Store
    private lateinit var limits: AppLimitsSection
    private val goalRows = mutableMapOf<GoalType, Pair<CheckBox, EditText>>()

    private val requestHealthPermissions =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) {
            refreshAll(runTick = true)
        }

    private val requestNotifications =
        registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted) {
                // Denied before (or "don't ask again"): open the app's notification settings instead.
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                    )
                }
            }
            refreshAll(runTick = false)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        reader = HealthReader(this)
        store = Store(this)
        buildGoalRows()
        limits = AppLimitsSection(this)

        findViewById<Button>(R.id.btnHealth).setOnClickListener { onHealthButton() }
        findViewById<Button>(R.id.btnA11y).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.btnAlarm).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 31) {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        }
        findViewById<Button>(R.id.btnUsage).setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        findViewById<Button>(R.id.btnNotif).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33) requestNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { requestBatteryExemption() }
        findViewById<Button>(R.id.btnRefresh).setOnClickListener { refreshAll(runTick = true) }
        findViewById<Button>(R.id.btnSaveGoals).setOnClickListener { saveGoals() }
        findViewById<Button>(R.id.btnPreview).setOnClickListener {
            if (LockService.isRunning()) LockService.preview()
            else Toast.makeText(this, R.string.enable_a11y_first, Toast.LENGTH_LONG).show()
        }

        Scheduler.ensureScheduled(this)
        if (intent.getBooleanExtra(EXTRA_FIX_HEALTH, false)) onHealthButton()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FIX_HEALTH, false)) onHealthButton()
    }

    override fun onResume() {
        super.onResume()
        refreshAll(runTick = true)
    }

    // ---------- Setup ----------

    private fun onHealthButton() {
        when (reader.sdkStatus()) {
            HealthConnectClient.SDK_AVAILABLE ->
                requestHealthPermissions.launch(reader.permissionsToRequest())
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED, HealthConnectClient.SDK_UNAVAILABLE -> {
                val uri = Uri.parse("market://details?id=${HealthReader.PROVIDER_PACKAGE}&url=healthconnect%3A%2F%2Fonboarding")
                runCatching {
                    startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending"))
                }
            }
        }
    }

    private fun isA11yEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val me = ComponentName(this, LockService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    private fun isBatteryExempt(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
            )
        }.onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    private suspend fun renderSetup() {
        val status = reader.sdkStatus()
        val missing = if (status == HealthConnectClient.SDK_AVAILABLE) {
            runCatching { reader.missingPermissions() }.getOrDefault(reader.permissionsToRequest())
        } else null
        val hcOk = missing != null && missing.isEmpty()
        setRow(
            R.id.healthStatus, R.id.btnHealth, hcOk,
            when {
                status != HealthConnectClient.SDK_AVAILABLE -> getString(R.string.hc_missing)
                hcOk && !reader.backgroundReadSupported() -> getString(R.string.hc_ok_no_background)
                hcOk -> getString(R.string.hc_ok)
                else -> getString(R.string.hc_needs_permission)
            },
            if (status == HealthConnectClient.SDK_AVAILABLE) R.string.grant else R.string.install,
        )
        val a11y = isA11yEnabled()
        setRow(
            R.id.a11yStatus, R.id.btnA11y, a11y,
            getString(if (a11y) R.string.a11y_ok else R.string.a11y_off), R.string.open_settings,
        )
        findViewById<TextView>(R.id.a11yHint).visibility = if (a11y) View.GONE else View.VISIBLE
        val alarms = Scheduler.canScheduleExact(this)
        setRow(
            R.id.alarmStatus, R.id.btnAlarm, alarms,
            getString(if (alarms) R.string.alarm_ok else R.string.alarm_off), R.string.allow,
        )
        val usageAccess = UsageReader(this).hasAccess()
        setRow(
            R.id.usageStatus, R.id.btnUsage, usageAccess,
            getString(if (usageAccess) R.string.usage_ok else R.string.usage_off), R.string.open_settings,
        )
        val notif = Notifier.canNotify(this)
        setRow(
            R.id.notifStatus, R.id.btnNotif, notif,
            getString(if (notif) R.string.notif_ok else R.string.notif_off), R.string.allow,
        )
        val battery = isBatteryExempt()
        setRow(
            R.id.batteryStatus, R.id.btnBattery, battery,
            getString(if (battery) R.string.battery_ok else R.string.battery_off), R.string.allow,
        )
    }

    private fun setRow(statusId: Int, buttonId: Int, ok: Boolean, text: String, buttonText: Int) {
        findViewById<TextView>(statusId).text = (if (ok) "✓ " else "✗ ") + text
        findViewById<Button>(buttonId).apply {
            visibility = if (ok) View.GONE else View.VISIBLE
            setText(buttonText)
        }
    }

    // ---------- Goals ----------

    private fun buildGoalRows() {
        val container = findViewById<LinearLayout>(R.id.goalsContainer)
        GoalType.entries.forEach { type ->
            val row = layoutInflater.inflate(R.layout.item_goal, container, false)
            val check = row.findViewById<CheckBox>(R.id.goalCheck).apply { text = type.label }
            val input = row.findViewById<EditText>(R.id.goalTarget).apply {
                inputType = if (type.decimals) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                else InputType.TYPE_CLASS_NUMBER
            }
            row.findViewById<TextView>(R.id.goalUnit).text = type.unit
            check.setOnCheckedChangeListener { _, on -> input.isEnabled = on && goalsEditable() }
            goalRows[type] = check to input
            container.addView(row)
        }
        loadGoalsIntoForm()
    }

    /** Goals can be edited only while unlocked and with no looser change waiting. */
    private fun goalsEditable(): Boolean =
        !store.state.locked && GoalPlans.pending(store.plans, Ist.today()) == null

    /** Shows the goals in force today. */
    private fun loadGoalsIntoForm() {
        val latest = GoalPlans.goalsFor(store.plans, Ist.today()).associateBy { it.type }
        goalRows.forEach { (type, views) ->
            val goal = latest[type]
            views.first.isChecked = goal != null
            views.second.setText(goal?.let { type.format(it.target).replace(",", "") } ?: "")
        }
    }

    private fun saveGoals() {
        if (store.state.locked) {
            Toast.makeText(this, R.string.goals_locked, Toast.LENGTH_LONG).show()
            return
        }
        val goals = mutableListOf<Goal>()
        for ((type, views) in goalRows) {
            if (!views.first.isChecked) continue
            val target = views.second.text.toString().toDoubleOrNull()
            if (target == null || target <= 0) {
                views.second.error = getString(R.string.enter_target)
                return
            }
            goals += Goal(type, target)
        }
        val today = Ist.today()
        if (GoalPlans.pending(store.plans, today) != null) {
            Toast.makeText(this, R.string.edit_blocked_pending, Toast.LENGTH_LONG).show()
            return
        }
        val base = GoalPlans.goalsFor(store.plans, today)
        if (base.sortedBy { it.type } == goals.sortedBy { it.type }) return
        val save = {
            store.plans = GoalPlans.withEdit(store.plans, today, goals)
            Toast.makeText(this, R.string.goals_saved, Toast.LENGTH_SHORT).show()
            loadGoalsIntoForm()
            refreshAll(runTick = true)
        }
        val loosened = LooseningUi.goalChanges(base, goals)
        if (loosened.isNotEmpty()) {
            LooseningUi.confirm(this, R.string.loosen_goals_title, loosened, today, save)
        } else {
            AlertDialog.Builder(this)
                .setTitle(R.string.save_goals_title)
                .setMessage(R.string.save_goals_message)
                .setPositiveButton(R.string.save) { _, _ -> save() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    // ---------- Status ----------

    private fun refreshAll(runTick: Boolean) {
        lifecycleScope.launch {
            if (runTick) withContext(Dispatchers.Default) {
                ActivityEngine.tick(this@MainActivity, "app")
                UsageEngine.tick(this@MainActivity, "app")
            }
            renderSetup()
            renderStatus()
            limits.render(store.state.locked || UsageEngine.isLocked(this@MainActivity))
        }
    }

    private fun renderStatus() {
        val state = store.state
        val today = Ist.today()
        val plans = store.plans
        val locked = state.locked

        findViewById<TextView>(R.id.statusTitle).text =
            getString(if (locked) R.string.status_locked else R.string.status_normal)
        val todayGoals = GoalPlans.goalsFor(plans, today)
        val nextPlan = GoalPlans.pending(plans, today)
        findViewById<TextView>(R.id.statusDetail).text = buildString {
            append(getString(R.string.ist_now, Ist.now().format(DateTimeFormatter.ofPattern("EEE d MMM, h:mm a"))))
            append('\n')
            append(
                when {
                    locked -> getString(R.string.status_locked_detail)
                    todayGoals.isEmpty() && nextPlan == null -> getString(R.string.status_no_goals)
                    else -> getString(R.string.status_normal_detail)
                },
            )
        }

        val reading = store.reading(today)
        findViewById<TextView>(R.id.progressText).text = buildString {
            if (todayGoals.isEmpty()) {
                append(getString(R.string.no_goals_today))
            } else {
                todayGoals.forEach { g ->
                    val v = reading?.totals?.get(g.type) ?: 0.0
                    append(if (v >= g.target) "✓ " else "• ")
                    append("${g.type.label}: ${g.type.format(v)} / ${g.type.format(g.target)} ${g.type.unit}\n")
                }
            }
            store.lastTick?.let { append("\n" + getString(R.string.last_checked, it.atZone(Ist.ZONE).format(timeFmt))) }
            store.readError?.let { append("\n" + getString(R.string.read_error, it)) }
        }

        findViewById<TextView>(R.id.goalsNote).text = when {
            locked -> getString(R.string.goals_locked)
            nextPlan != null -> LooseningUi.pendingNote(
                this, R.string.what_goals, nextPlan.from, today, LooseningUi.goalChanges(todayGoals, nextPlan.goals),
            )
            else -> getString(R.string.goals_note)
        }
        val editable = goalsEditable()
        goalRows.values.forEach { (check, input) ->
            check.isEnabled = editable
            input.isEnabled = editable && check.isChecked
        }
        findViewById<Button>(R.id.btnSaveGoals).isEnabled = editable

        findViewById<TextView>(R.id.cheatText).text =
            getString(R.string.cheat_status, ActivityEngine.cheatsLeftThisMonth(this), ActivityLockRules.CHEATS_PER_MONTH)
    }
}
