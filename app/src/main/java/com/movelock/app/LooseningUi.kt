package com.movelock.app

import android.content.Context
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Shared UI for the "looser settings wait 7 days" rule (activity goals and app limits). */
object LooseningUi {
    private val dateFmt = DateTimeFormatter.ofPattern("EEE d MMM")

    /** "Thu 10 Dec at 12:00 AM IST (in 7 days)" */
    fun whenText(context: Context, date: LocalDate, today: LocalDate): String {
        val days = ChronoUnit.DAYS.between(today, date)
        return context.getString(R.string.loosen_when, date.format(dateFmt), days)
    }

    /** Text shown while a loosening is waiting: what changes, when, and that editing is locked. */
    fun pendingNote(context: Context, what: Int, date: LocalDate, today: LocalDate, changes: List<String>): String =
        context.getString(R.string.loosen_pending, context.getString(what), whenText(context, date, today)) +
            "\n" + changes.joinToString("\n") { "• $it" } +
            "\n" + context.getString(R.string.loosen_pending_locked)

    /** Asks the user to type a sentence before saving a looser setting. */
    fun confirm(context: Context, title: Int, changes: List<String>, today: LocalDate, onConfirm: () -> Unit) {
        val phrase = context.getString(R.string.loosen_phrase)
        val input = EditText(context).apply { hint = phrase }
        val date = DatedPlans.loosenDate(today)
        val dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setMessage(
                context.getString(
                    R.string.loosen_message,
                    changes.joinToString("\n") { "• $it" },
                    whenText(context, date, today),
                    phrase,
                ),
            )
            .setView(input)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (input.text.toString().trim().equals(phrase, ignoreCase = true)) {
                dialog.dismiss()
                onConfirm()
            } else {
                input.error = context.getString(R.string.loosen_mismatch)
            }
        }
    }

    fun goalChanges(base: List<Goal>, new: List<Goal>): List<String> {
        val newByType = new.associateBy { it.type }
        return GoalPlans.loosenings(base, new).map { b ->
            val n = newByType[b.type]
            "${b.type.label}: ${b.type.format(b.target)} → " +
                (n?.let { "${it.type.format(it.target)} ${it.type.unit}" } ?: "removed")
        }
    }

    fun limitChanges(base: List<AppLimit>, new: List<AppLimit>): List<String> {
        val newByPkg = new.associateBy { it.packageName }
        return LimitPlans.loosenings(base, new).map { b ->
            val n = newByPkg[b.packageName]
            "${b.label}: ${b.minutes} → " + (n?.let { "${it.minutes} min/day" } ?: "no limit")
        }
    }
}
