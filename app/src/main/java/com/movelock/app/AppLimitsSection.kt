package com.movelock.app

import android.content.Intent
import android.content.pm.PackageManager
import android.text.InputType
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/**
 * The "App usage lock" part of the main screen. Separate from the activity-goal UI.
 *
 * There is no draft and no Save step: every action is saved at once.
 * - Add app / lower minutes: stricter, applies today.
 * - Remove / raise minutes: looser, needs a typed confirmation and takes 7 days. The app stays
 *   listed, with the date the change takes effect. Nothing can be edited while it waits.
 */
class AppLimitsSection(private val activity: AppCompatActivity) {
    private val store = UsageStore(activity)
    private var editable = true
    private var anyLockActive = false

    private val container: LinearLayout = activity.findViewById(R.id.limitsContainer)
    private val note: TextView = activity.findViewById(R.id.limitsNote)
    private val btnAdd: Button = activity.findViewById(R.id.btnAddApp)
    private val cheatText: TextView = activity.findViewById(R.id.usageCheatText)

    init {
        btnAdd.setOnClickListener { pickApp() }
    }

    private fun current(): List<AppLimit> = LimitPlans.limitsFor(store.plans, Ist.today())

    fun render(anyLockActive: Boolean) {
        this.anyLockActive = anyLockActive
        val today = Ist.today()
        val pending = LimitPlans.pending(store.plans, today)
        editable = !anyLockActive && pending == null
        val usage = store.todayUsage?.takeIf { it.first == today }?.second.orEmpty()
        val limits = current()
        val pendingByPkg = pending?.limits?.associateBy { it.packageName }

        container.removeAllViews()
        if (limits.isEmpty()) {
            container.addView(TextView(activity).apply { setText(R.string.limits_empty) })
        }
        limits.forEach { limit ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 8, 0, 8)
            }
            val text = buildString {
                append("${limit.label}: ${limit.minutes} min/day")
                append("\n").append(activity.getString(R.string.limit_today, usage[limit.packageName] ?: 0L))
                if (pending != null) {
                    val after = pendingByPkg?.get(limit.packageName)
                    val change = when {
                        after == null -> activity.getString(R.string.limit_change_remove)
                        after.minutes != limit.minutes -> activity.getString(R.string.limit_change_minutes, after.minutes)
                        else -> null
                    }
                    if (change != null) {
                        append("\n").append(change).append(" ")
                            .append(LooseningUi.whenText(activity, pending.from, today))
                    }
                }
            }
            row.addView(TextView(activity).apply {
                this.text = text
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                setText(R.string.change)
                isEnabled = editable
                setOnClickListener { askMinutes(limit.packageName, limit.label, limit.minutes) }
            })
            row.addView(Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                setText(R.string.remove)
                isEnabled = editable
                setOnClickListener { apply(current().filter { it.packageName != limit.packageName }) }
            })
            container.addView(row)
        }

        note.text = when {
            anyLockActive -> activity.getString(R.string.limits_locked)
            pending != null -> LooseningUi.pendingNote(
                activity, R.string.what_limits, pending.from, today,
                LooseningUi.limitChanges(limits, pending.limits),
            )
            !UsageReader(activity).hasAccess() -> activity.getString(R.string.limits_need_access)
            else -> activity.getString(R.string.limits_note)
        }
        btnAdd.isEnabled = editable
        cheatText.text = activity.getString(
            R.string.usage_cheat_status, UsageEngine.cheatsLeftThisMonth(activity), UsageLockRules.CHEATS_PER_MONTH,
        )
    }

    private fun pickApp() {
        val pm = activity.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val existing = current().map { it.packageName }.toSet()
        val apps = pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
            .filter { it.first != activity.packageName && it.first !in existing }
            .sortedBy { it.second.lowercase() }
        AlertDialog.Builder(activity)
            .setTitle(R.string.pick_app)
            .setItems(apps.map { it.second }.toTypedArray()) { _, i -> askMinutes(apps[i].first, apps[i].second, null) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Asks for minutes for a new app ([currentMinutes] null) or a change to an existing one. */
    private fun askMinutes(pkg: String, label: String, currentMinutes: Int?) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = activity.getString(R.string.minutes_hint)
            currentMinutes?.let { setText(it.toString()) }
        }
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.limit_for, label))
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val minutes = input.text.toString().toIntOrNull()
                if (minutes == null || minutes <= 0 || minutes > 1440) {
                    Toast.makeText(activity, R.string.minutes_invalid, Toast.LENGTH_SHORT).show()
                } else if (minutes != currentMinutes) {
                    val others = current().filter { it.packageName != pkg }
                    val existing = current().map { it.packageName }
                    // Keep the list order: a changed app stays where it was, a new one goes last.
                    val updated = if (pkg in existing) current().map {
                        if (it.packageName == pkg) it.copy(minutes = minutes) else it
                    } else others + AppLimit(pkg, label, minutes)
                    apply(updated)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Saves [newLimits] at once: stricter parts today, looser parts after a typed confirmation and 7 days. */
    private fun apply(newLimits: List<AppLimit>) {
        if (UsageEngine.isLocked(activity) || ActivityEngine.isLocked(activity)) {
            Toast.makeText(activity, R.string.limits_locked, Toast.LENGTH_LONG).show()
            return
        }
        val today = Ist.today()
        if (LimitPlans.pending(store.plans, today) != null) {
            Toast.makeText(activity, R.string.edit_blocked_pending, Toast.LENGTH_LONG).show()
            return
        }
        val base = current()
        val commit = {
            store.plans = LimitPlans.withEdit(store.plans, today, newLimits)
            Toast.makeText(activity, R.string.limits_saved, Toast.LENGTH_SHORT).show()
            render(anyLockActive)
        }
        val loosened = LooseningUi.limitChanges(base, newLimits)
        if (loosened.isNotEmpty()) {
            LooseningUi.confirm(activity, R.string.loosen_title, loosened, today, commit)
        } else {
            commit() // Stricter: applies today, no confirmation needed.
        }
    }
}
