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
import java.time.format.DateTimeFormatter

/** The "App usage lock" part of the main screen. Separate from the activity-goal UI. */
class AppLimitsSection(private val activity: AppCompatActivity) {
    private val store = UsageStore(activity)
    private val dateFmt = DateTimeFormatter.ofPattern("EEE d MMM")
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

    private fun latestSaved(): MutableList<AppLimit> =
        store.plans.maxByOrNull { it.from }?.limits.orEmpty().toMutableList()

    fun render(anyLockActive: Boolean) {
        editable = !anyLockActive
        val today = Ist.today()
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
                if (used != null || activeToday != null) {
                    append("\n")
                    append(activity.getString(R.string.limit_today, used ?: 0L))
                    if (activeToday == null) append(" · ").append(activity.getString(R.string.limit_not_active_yet))
                    else if (activeToday.minutes != limit.minutes) {
                        append(" · ").append(activity.getString(R.string.limit_today_is, activeToday.minutes))
                    }
                }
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

        val pendingDates = store.plans.filter { it.from.isAfter(today) }.map { it.from }.sorted()
        note.text = when {
            anyLockActive -> activity.getString(R.string.limits_locked)
            !hasAccess -> activity.getString(R.string.limits_need_access)
            draft != latestSaved() -> activity.getString(R.string.limits_unsaved)
            pendingDates.isNotEmpty() ->
                activity.getString(R.string.limits_pending, pendingDates.joinToString(", ") { it.format(dateFmt) })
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
        val from = DatedPlans.effectiveDate(today)
        val newLimits = draft.toList()
        val loosened = LimitPlans.loosenings(LimitPlans.committed(store.plans, today), newLimits)
        val commit = {
            store.plans = LimitPlans.withEdit(store.plans, today, newLimits)
            draft = latestSaved()
            Toast.makeText(activity, R.string.limits_saved, Toast.LENGTH_SHORT).show()
            render(false)
        }
        if (loosened.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.save_limits_title)
                .setMessage(activity.getString(R.string.save_limits_message, from.format(dateFmt)))
                .setPositiveButton(R.string.save) { _, _ -> commit() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        // Loosening: explain the delay and require typing a sentence.
        val phrase = activity.getString(R.string.loosen_phrase)
        val input = EditText(activity).apply { hint = phrase }
        val names = loosened.joinToString(", ") { it.label }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.loosen_title)
            .setMessage(
                activity.getString(
                    R.string.loosen_message, names,
                    LimitPlans.loosenDate(today).format(dateFmt), LimitPlans.LOOSEN_DELAY_DAYS, phrase,
                ),
            )
            .setView(input)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (input.text.toString().trim().equals(phrase, ignoreCase = true)) {
                dialog.dismiss()
                commit()
            } else {
                input.error = activity.getString(R.string.loosen_mismatch)
            }
        }
    }
}
