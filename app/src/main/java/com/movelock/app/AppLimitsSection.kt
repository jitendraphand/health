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

/** The "App usage lock" part of the main screen. Separate from the activity-goal UI. */
class AppLimitsSection(private val activity: AppCompatActivity) {
    private val store = UsageStore(activity)
    private var draft: MutableList<AppLimit> = latestSaved()
    private var editable = true

    private val container: LinearLayout = activity.findViewById(R.id.limitsContainer)
    private val note: TextView = activity.findViewById(R.id.limitsNote)
    private val btnAdd: Button = activity.findViewById(R.id.btnAddApp)
    private val btnSave: Button = activity.findViewById(R.id.btnSaveLimits)
    private val cheatText: TextView = activity.findViewById(R.id.usageCheatText)

    init {
        btnAdd.setOnClickListener { pickApp() }
        btnSave.setOnClickListener { save() }
    }

    /** The limits in force today. */
    private fun latestSaved(): MutableList<AppLimit> =
        LimitPlans.limitsFor(store.plans, Ist.today()).toMutableList()

    fun render(anyLockActive: Boolean) {
        val today = Ist.today()
        val pending = LimitPlans.pending(store.plans, today)
        editable = !anyLockActive && pending == null
        if (pending != null) draft = latestSaved()
        val usage = store.todayUsage?.takeIf { it.first == today }?.second.orEmpty()
        val todayLimits = LimitPlans.limitsFor(store.plans, today).associateBy { it.packageName }
        val hasAccess = UsageReader(activity).hasAccess()

        container.removeAllViews()
        if (draft.isEmpty()) {
            container.addView(TextView(activity).apply { setText(R.string.limits_empty) })
        }
        draft.forEach { limit ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val used = usage[limit.packageName]
            val activeToday = todayLimits[limit.packageName]
            val text = buildString {
                append("${limit.label}: ${limit.minutes} min/day")
                append("\n")
                append(activity.getString(R.string.limit_today, used ?: 0L))
                if (activeToday == null) append(" · ").append(activity.getString(R.string.limit_not_saved))
            }
            row.addView(TextView(activity).apply {
                this.text = text
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Button(activity, null, android.R.attr.borderlessButtonStyle).apply {
                setText(R.string.remove)
                isEnabled = editable
                setOnClickListener { draft.remove(limit); render(anyLockActive) }
            })
            container.addView(row)
        }

        note.text = when {
            anyLockActive -> activity.getString(R.string.limits_locked)
            pending != null -> LooseningUi.pendingNote(
                activity, R.string.what_limits, pending.from, today,
                LooseningUi.limitChanges(LimitPlans.limitsFor(store.plans, today), pending.limits),
            )
            !hasAccess -> activity.getString(R.string.limits_need_access)
            draft != latestSaved() -> activity.getString(R.string.limits_unsaved)
            else -> activity.getString(R.string.limits_note)
        }
        btnAdd.isEnabled = editable
        btnSave.isEnabled = editable
        cheatText.text = activity.getString(
            R.string.usage_cheat_status, UsageEngine.cheatsLeftThisMonth(activity), UsageLockRules.CHEATS_PER_MONTH,
        )
    }

    private fun pickApp() {
        val pm = activity.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
            .filter { it.first != activity.packageName && draft.none { d -> d.packageName == it.first } }
            .sortedBy { it.second.lowercase() }
        AlertDialog.Builder(activity)
            .setTitle(R.string.pick_app)
            .setItems(apps.map { it.second }.toTypedArray()) { _, i -> askMinutes(apps[i].first, apps[i].second) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun askMinutes(pkg: String, label: String) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = activity.getString(R.string.minutes_hint)
        }
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.limit_for, label))
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val minutes = input.text.toString().toIntOrNull()
                if (minutes == null || minutes <= 0 || minutes > 1440) {
                    Toast.makeText(activity, R.string.minutes_invalid, Toast.LENGTH_SHORT).show()
                } else {
                    draft.add(AppLimit(pkg, label, minutes))
                    render(!editable)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun save() {
        if (UsageEngine.isLocked(activity) || ActivityEngine.isLocked(activity)) {
            Toast.makeText(activity, R.string.limits_locked, Toast.LENGTH_LONG).show()
            return
        }
        val today = Ist.today()
        if (LimitPlans.pending(store.plans, today) != null) {
            Toast.makeText(activity, R.string.edit_blocked_pending, Toast.LENGTH_LONG).show()
            return
        }
        val base = LimitPlans.limitsFor(store.plans, today)
        val newLimits = draft.toList()
        if (base.sortedBy { it.packageName } == newLimits.sortedBy { it.packageName }) return
        val commit = {
            store.plans = LimitPlans.withEdit(store.plans, today, newLimits)
            draft = latestSaved()
            Toast.makeText(activity, R.string.limits_saved, Toast.LENGTH_SHORT).show()
            render(false)
        }
        val loosened = LooseningUi.limitChanges(base, newLimits)
        if (loosened.isNotEmpty()) {
            LooseningUi.confirm(activity, R.string.loosen_title, loosened, today, commit)
        } else {
            AlertDialog.Builder(activity)
                .setTitle(R.string.save_limits_title)
                .setMessage(R.string.save_limits_message)
                .setPositiveButton(R.string.save) { _, _ -> commit() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
}
