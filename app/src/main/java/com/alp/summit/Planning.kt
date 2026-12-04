package com.alp.summit

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID

// ---------- Auto-fill my day ----------

/** One untimed task given a place in the day. */
class Placement(val task: Task, val time: Int, val length: Int)

object Planner {

    /**
     * Places the day's open tasks without a time into the free gaps between calendar events and
     * timed tasks, 09:00–22:00 (from now on, today). High priority first, then tasks for a course
     * with an exam within 7 days. No duration = 30 min. Repeating tasks are left alone (a time
     * would change every day of the series). Returns (placed, did not fit).
     */
    fun autofill(ctx: android.content.Context, d: LocalDate, today: LocalDate): Pair<List<Placement>, List<Task>> {
        val FROM = DayLoad.from(ctx)     // "My day runs from–to" (Settings → Planning)
        val TO = DayLoad.to(ctx)
        val open = Store.on(d).filter { !it.isDone(d) && it.time < 0 && !it.repeating }
        val busy = ArrayList<Pair<Int, Int>>()
        for (t in Store.on(d)) if (t.time >= 0) busy.add(Pair(t.time, t.time + maxOf(t.duration, 30)))
        for (e in PhoneCalendar.on(ctx, d) + Courses.examEvents(d)) if (!e.allDay) busy.add(Pair(e.start, e.end))
        val now = LocalTime.now()
        val from = if (d == today) maxOf(FROM, (now.hour * 60 + now.minute + 14) / 15 * 15) else FROM
        fun examSoon(t: Task): Boolean {
            val c = Store.courseOf(t) ?: return false
            return c.exams.any { !it.date.isBefore(d) && ChronoUnit.DAYS.between(d, it.date) <= 7 }
        }
        val peak = Days.peak(d)
        val order = open.sortedWith(compareBy<Task>({ if (it === peak) 0 else 1 }, { if (it.priority == 3) 0 else 1 }, { if (examSoon(it)) 0 else 1 },
            { -it.priority }, { if (it.rank >= 0) it.rank else 999.0 }, { it.created }))
        val placed = ArrayList<Placement>()
        val left = ArrayList<Task>()
        for (t in order) {
            val len = if (t.duration > 0) t.duration else 30
            var at = (from + 4) / 5 * 5
            var slot = -1
            while (at + len <= TO) {
                if (busy.none { it.first < at + len && it.second > at }) {
                    slot = at
                    break
                }
                at += 5
            }
            if (slot < 0) left.add(t) else {
                placed.add(Placement(t, slot, len))
                busy.add(Pair(slot, slot + len))
            }
        }
        return Pair(placed.sortedBy { it.time }, left)
    }

    /** Shows what auto-fill would do; `accept` runs only after "Accept". */
    fun preview(a: Activity, d: LocalDate, today: LocalDate, accept: (List<Placement>) -> Unit) {
        val (placed, left) = autofill(a, d, today)
        val repeating = Store.on(d).count { !it.isDone(d) && it.time < 0 && it.repeating }
        if (placed.isEmpty() && left.isEmpty()) {
            android.widget.Toast.makeText(a, "Every open task of " + relDayInline(d, today) + " already has a time.",
                android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val sb = StringBuilder()
        for (p in placed) sb.append(fmtTime(p.time)).append("–").append(fmtTime(p.time + p.length)).append("   ").append(p.task.title).append("\n")
        if (left.isNotEmpty()) sb.append("\nDoes not fit between " + fmtTime(DayLoad.from(a)) + " and " + fmtTime(DayLoad.to(a)) + " (stays without a time):\n")
            .append(left.joinToString("\n") { "•  " + it.title }).append("\n")
        if (repeating > 0) sb.append("\n" + plural(repeating, "repeating task") + " left as is (a time would change every day it repeats).")
        AlertDialog.Builder(a)
            .setTitle("Auto-fill " + relDayInline(d, today))
            .setMessage(sb.toString().trim())
            .setPositiveButton(if (placed.isEmpty()) "OK" else "Accept") { _, _ -> if (placed.isNotEmpty()) accept(placed) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Puts tasks a day was dragged into back to the normal order (time, then priority). Returns what changed. */
    fun sortTasks(d: LocalDate): List<Pair<Task, Double>> {
        val out = ArrayList<Pair<Task, Double>>()
        for (t in Store.on(d)) if (t.rank >= 0) {
            out.add(Pair(t, t.rank))
            t.rank = -1.0
            t.updated = System.currentTimeMillis()
        }
        return out
    }

    fun hasOwnOrder(d: LocalDate): Boolean = Store.on(d).any { it.rank >= 0 }
}

// ---------- Routines ----------

/**
 * A task inside a routine: one step of a habit stack ("After [previous step], I will [this step]").
 * `time` is the step's pinned time (-1 = it simply follows the order).
 */
class RoutineItem(
    var title: String, var time: Int = -1, var duration: Int = 0, var categoryId: String = "", var priority: Int = 2,
    val subtasks: ArrayList<String> = ArrayList(), val reminds: ArrayList<Int> = ArrayList(),
    var id: String = UUID.randomUUID().toString()
) {
    var habitId = ""      // a Chains habit this step links when ticked
    var twoMin = ""       // the two-minute version, e.g. "Read 1 page"
    var appPkg = ""       // an app to open when the step starts ("" = none)
    var appName = ""

    fun json(): JSONObject {
        val o = JSONObject().put("title", title).put("time", time).put("duration", duration)
            .put("category", categoryId).put("priority", priority).put("subtasks", JSONArray(subtasks)).put("reminds", JSONArray(reminds))
            .put("id", id)
        if (habitId.isNotEmpty()) o.put("habit", habitId)
        if (twoMin.isNotEmpty()) o.put("twoMin", twoMin)
        if (appPkg.isNotEmpty()) o.put("app", appPkg).put("appName", appName)
        return o
    }

    /** A new ordinary task on day `d`. */
    fun toTask(d: LocalDate, taskId: String = UUID.randomUUID().toString()): Task {
        val t = Task(taskId)
        t.title = title
        t.date = d
        t.time = time
        t.duration = duration
        t.categoryId = categoryId
        t.priority = priority
        t.habitId = habitId
        for (s in subtasks) t.subtasks.add(Subtask(UUID.randomUUID().toString(), s))
        if (reminds.isEmpty()) t.remind = -1 else {
            val sorted = reminds.sorted()
            t.remind = sorted.first()
            t.moreReminds.addAll(sorted.drop(1))
        }
        return t
    }

    fun copy(): RoutineItem {
        val r = RoutineItem(title, time, duration, categoryId, priority, ArrayList(subtasks), ArrayList(reminds), id)
        r.habitId = habitId
        r.twoMin = twoMin
        r.appPkg = appPkg
        r.appName = appName
        return r
    }

    companion object {
        /** `fallbackId` is used for steps saved before 6.0 (the same on every device). */
        fun from(j: JSONObject, fallbackId: String = UUID.randomUUID().toString()): RoutineItem {
            val r = RoutineItem(j.optString("title"), j.optInt("time", -1), j.optInt("duration", 0), j.optString("category"), j.optInt("priority", 2))
            j.optJSONArray("subtasks")?.let { a -> for (i in 0 until a.length()) r.subtasks.add(a.getString(i)) }
            j.optJSONArray("reminds")?.let { a -> for (i in 0 until a.length()) r.reminds.add(a.optInt(i)) }
            r.id = j.optString("id").ifEmpty { fallbackId }
            r.habitId = j.optString("habit")
            r.twoMin = j.optString("twoMin")
            r.appPkg = j.optString("app")
            r.appName = j.optString("appName")
            return r
        }

        fun of(t: Task): RoutineItem {
            val r = RoutineItem(t.title, t.time, t.duration, t.categoryId, t.priority)
            r.subtasks.addAll(t.subtasks.map { it.title })
            r.reminds.addAll(t.reminders())
            r.habitId = t.habitId
            return r
        }
    }
}

/**
 * A named, saved set of tasks, e.g. "Morning routine". Applied to a day, it makes ordinary tasks.
 * Since 6.0 it is also a habit stack: its items are steps in order, it can start at a time or after
 * a habit or task, and on its weekdays (`days`) its tasks are made by themselves (see Stacks.ensure).
 * A routine without days works as before: applied by hand.
 */
class Routine(id: String = UUID.randomUUID().toString()) : Synced(id) {
    var name = ""
    val items = ArrayList<RoutineItem>()
    var created = System.currentTimeMillis()
    var days = 0                     // weekdays it runs by itself: bit 0 = Monday ... bit 6 = Sunday; 0 = by hand
    var anchor = ""                  // "" none, "time" (anchorTime), "habit:<id>", "task:<words>"
    var anchorTime = -1
    var focusRules = false           // app blocking and Do Not Disturb during Run
    val prep = ArrayList<String>()   // things to prepare the evening before
    val made = HashSet<String>()     // dates its tasks were made for (by itself or by hand), never twice

    override fun json(): JSONObject {
        val a = JSONArray()
        for (it in items) a.put(it.json())
        val o = JSONObject().put("id", id).put("name", name).put("items", a).put("created", created).put("updated", updated)
        // Written only when used, so routines from before keep the same fingerprint (apart from step ids).
        if (days != 0) o.put("days", days)
        if (anchor.isNotEmpty()) o.put("anchor", anchor).put("anchorTime", anchorTime)
        if (focusRules) o.put("focusRules", true)
        if (prep.isNotEmpty()) o.put("prep", JSONArray(prep))
        if (made.isNotEmpty()) o.put("made", JSONArray(made.sorted()))
        return o
    }

    fun runsOn(d: LocalDate): Boolean = days and (1 shl (d.dayOfWeek.value - 1)) != 0

    /** The new task for step `item` on day `d`, marked with this stack, the date and the step. */
    fun stepTask(item: RoutineItem, d: LocalDate, taskId: String = UUID.randomUUID().toString()): Task {
        val t = item.toTask(d, taskId)
        t.stackId = id
        t.stackDate = d.toString()
        t.stepId = item.id
        return t
    }

    /** Adds the routine's tasks to day `d`; returns them (for Undo). */
    fun apply(d: LocalDate): List<Task> {
        val made = items.map { stepTask(it, d) }
        Store.tasks.addAll(made)
        markMade(d)
        return made
    }

    fun markMade(d: LocalDate) {
        if (this.made.add(d.toString())) {
            // Only recent dates matter; older ones are forgotten.
            val keep = LocalDate.now().minusDays(40).toString()
            this.made.removeAll { it < keep }
            touch()
        }
    }

    companion object {
        fun from(j: JSONObject): Routine {
            val r = Routine(j.getString("id"))
            r.name = j.optString("name")
            j.optJSONArray("items")?.let { a -> for (i in 0 until a.length()) r.items.add(RoutineItem.from(a.getJSONObject(i), r.id + "-" + i)) }
            r.created = j.optLong("created", r.created)
            r.days = j.optInt("days", 0)
            r.anchor = j.optString("anchor")
            r.anchorTime = j.optInt("anchorTime", -1)
            r.focusRules = j.optBoolean("focusRules", false)
            j.optJSONArray("prep")?.let { a -> for (i in 0 until a.length()) r.prep.add(a.getString(i)) }
            j.optJSONArray("made")?.let { a -> for (i in 0 until a.length()) r.made.add(a.getString(i)) }
            return r
        }
    }
}

/** Asks for a name and saves the tasks of day `d` as a routine. */
fun Activity.saveDayAsRoutine(d: LocalDate) {
    val tasks = Store.on(d)
    if (tasks.isEmpty()) {
        android.widget.Toast.makeText(this, "No tasks on this day to save.", android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    val input = EditText(this)
    input.hint = "Name, e.g. Gym day"
    input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    val box = LinearLayout(this)
    box.setPadding(dp(24), dp(8), dp(24), 0)
    box.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    AlertDialog.Builder(this).setTitle("Save " + plural(tasks.size, "task") + " as a routine").setView(box)
        .setPositiveButton("Save") { _, _ ->
            val r = Routine()
            r.name = input.text.toString().trim().ifEmpty { weekdayName(d) + " routine" }
            for (t in tasks) r.items.add(RoutineItem.of(t))
            Store.routines.add(r)
            Store.save()
            android.widget.Toast.makeText(this, "Saved \"${r.name}\". Apply it from any day's menu.", android.widget.Toast.LENGTH_LONG).show()
        }
        .setNegativeButton("Cancel", null).show()
}

/** Lets the user pick a routine and applies it to day `d` with one tap. `applied` gets the new tasks (for Undo). */
fun Activity.pickRoutine(d: LocalDate, applied: (Routine, List<Task>) -> Unit) {
    val list = Store.routines.items.sortedBy { it.name.lowercase() }
    if (list.isEmpty()) {
        AlertDialog.Builder(this).setMessage("No routines yet. Save a day as a routine from its menu, or make one in Settings → Routines & stacks.")
            .setPositiveButton("New routine") { _, _ -> startActivity(Intent(this, RoutineActivity::class.java)) }
            .setNegativeButton("Close", null).show()
        return
    }
    AlertDialog.Builder(this).setTitle("Apply a routine to " + relDayInline(d, LocalDate.now()))
        .setItems(list.map { it.name + "  (" + plural(it.items.size, "task") + ")" }.toTypedArray()) { _, i ->
            val made = list[i].apply(d)
            Store.save()
            Reminders.schedule(this)
            applied(list[i], made)
        }.show()
}

// ---------- Upcoming: the next 4 weeks ----------

/**
 * Something coming up. `kind`: "exam", "deadline" (assignment), "homework", "session" (assignment),
 * "high" (High priority task), "task" or "event" (the "Everything" view only).
 */
class Upcoming(
    val date: LocalDate, val time: Int, val title: String, val sub: String, val color: Int, val kind: String,
    val open: ((Activity) -> Unit)?
)

/** The exam's colour by how close it is: calm (course colour), orange within 7 days, red within 2. */
fun examColor(ctx: android.content.Context, c: Course, date: LocalDate, from: LocalDate): Int {
    val n = ChronoUnit.DAYS.between(from, date)
    return when {
        n < 0 -> ctx.getColor(R.color.text_dim)
        n > 7 -> Look.tone(c.color)
        n > 2 -> ctx.getColor(R.color.accent)
        else -> ctx.getColor(R.color.danger)
    }
}

fun upcomingItems(
    ctx: android.content.Context, today: LocalDate, end: LocalDate = today.plusDays(27), everything: Boolean = false
): List<Upcoming> {
    val out = ArrayList<Upcoming>()
    fun inRange(d: LocalDate) = !d.isBefore(today) && !d.isAfter(end)
    // Exams, coloured by how close they are.
    for (c in Courses.active()) for (e in c.exams) if (inRange(e.date)) {
        out.add(Upcoming(e.date, e.time, c.code + " " + e.title.ifBlank { "exam" }, "Exam  ·  " + Courses.countdown(e.date, today),
            examColor(ctx, c, e.date, today), "exam") {
            it.startActivity(Intent(it, CoursesActivity::class.java))
        })
    }
    // Assignment deadlines.
    for (a in Store.assignments) {
        val course = Store.courses.get(a.courseId)
        val color = course?.let { Look.tone(it.color) } ?: ctx.getColor(R.color.accent)
        if (inRange(a.deadline)) out.add(Upcoming(a.deadline, -1, a.title, "Assignment due" + (course?.let { "  ·  " + it.code } ?: ""), color, "deadline") {
            it.startActivity(Intent(it, AssignmentActivity::class.java).putExtra("id", a.id))
        })
    }
    // Homework due dates from course notebooks.
    for (n in Store.notes.items) if (n.kind == "homework") {
        val d = n.due ?: continue
        if (!inRange(d)) continue
        val course = Store.courses.get(n.courseId)
        out.add(Upcoming(d, -1, n.title.ifBlank { "Homework" }, "Homework due" + (course?.let { "  ·  " + it.code } ?: ""),
            course?.let { Look.tone(it.color) } ?: ctx.getColor(R.color.accent), "homework") { it.openNote(n) })
    }
    // Tasks: assignment sessions and High tasks (a repeating one only on its next day); with "everything", all of them.
    for (t in Store.tasks) {
        val isSession = t.origin.startsWith("asg|")
        if (!everything && !isSession && t.priority != 3) continue
        val days = ArrayList<LocalDate>()
        if (!t.repeating) t.date?.takeIf { inRange(it) && !t.done }?.let { days.add(it) } else {
            var d = today
            while (!d.isAfter(end)) {
                if (t.occursOn(d) && !t.isDone(d)) {
                    days.add(d)
                    if (!everything) break
                }
                d = d.plusDays(1)
            }
        }
        for (day in days) {
            val kind = if (isSession) "session" else if (t.priority == 3) "high" else "task"
            out.add(Upcoming(day, t.time, t.title, (when (kind) {
                "session" -> "Assignment session"
                "high" -> "High priority"
                else -> "Task"
            }) + (if (t.repeating) "  ·  " + t.repeatText() else ""),
                Store.colorOf(t) ?: ctx.getColor(if (kind == "high") R.color.danger else R.color.accent), kind) {
                it.startActivity(Intent(it, EditTaskActivity::class.java).putExtra("id", t.id).putExtra("date", day.toString()))
            })
        }
    }
    // With "everything": the phone calendar's events too.
    if (everything) {
        var d = today
        while (!d.isAfter(end)) {
            for (e in PhoneCalendar.on(ctx, d)) out.add(Upcoming(d, if (e.allDay) -1 else e.start, e.title,
                "Calendar" + (if (e.place.isNotBlank()) "  ·  " + e.place else ""), Look.tone(e.color), "event", null))
            d = d.plusDays(1)
        }
    }
    return out.sortedWith(compareBy({ it.date }, { if (it.time >= 0) it.time else 9999 }))
}

/**
 * A tidy plain-text list for pasting into a chat (with Claude): exams with course, date and
 * time; deadlines; High priority tasks, between `from` and `to`.
 */
fun exportText(ctx: android.content.Context, from: LocalDate, to: LocalDate): String {
    val items = upcomingItems(ctx, from, to)
    fun line(u: Upcoming) = "- " + shortDay(u.date) + (if (u.date.year != from.year) " " + u.date.year else "") +
        (if (u.time >= 0) " " + fmtTime(u.time) else "") + "  " + u.title
    val sb = StringBuilder()
    sb.append("Summit: exams and important tasks, ").append(shortDay(from)).append(" – ").append(shortDay(to)).append(" ").append(to.year).append("\n")
    val exams = items.filter { it.kind == "exam" }
    sb.append("\nEXAMS\n")
    if (exams.isEmpty()) sb.append("- none\n")
    for (u in exams) sb.append(line(u)).append("  (").append(Courses.countdown(u.date, from)).append(")\n")
    val deadlines = items.filter { it.kind == "deadline" || it.kind == "homework" }
    sb.append("\nDEADLINES\n")
    if (deadlines.isEmpty()) sb.append("- none\n")
    for (u in deadlines) sb.append(line(u)).append("  (").append(u.sub.replace("  ·  ", ", ")).append(")\n")
    val high = items.filter { it.kind == "high" }
    sb.append("\nHIGH PRIORITY TASKS\n")
    if (high.isEmpty()) sb.append("- none\n")
    for (u in high) sb.append(line(u)).append("\n")
    return sb.toString().trim()
}

/** "Copy" and "Share" for the exported list. */
fun Activity.exportButtons(into: LinearLayout, from: LocalDate, to: LocalDate) {
    val row = FlowLayout(this)
    row.setPadding(0, dp(10), 0, 0)
    val copy = chip("Copy list", false)
    copy.setOnClickListener {
        getSystemService(android.content.ClipboardManager::class.java)
            ?.setPrimaryClip(android.content.ClipData.newPlainText("Summit exams and tasks", exportText(this, from, to)))
        android.widget.Toast.makeText(this, "Copied: exams, deadlines and High tasks. Paste it in your chat.", android.widget.Toast.LENGTH_SHORT).show()
    }
    row.addView(copy)
    val share = chip("Share…", false)
    share.setOnClickListener {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, exportText(this, from, to))
        startActivity(Intent.createChooser(send, "Share the list"))
    }
    row.addView(share)
    into.addView(row)
}

/** The Upcoming page under the calendar header: grouped by week. */
fun Activity.renderUpcoming(list: LinearLayout, today: LocalDate, rerender: () -> Unit) {
    // "Exams & deadlines" or "Everything" (remembered).
    val p = prefs(this)
    val everything = p.getBoolean("upcomingAll", false)
    val sw = FlowLayout(this)
    for ((label, v) in listOf("Exams & deadlines" to false, "Everything" to true)) {
        val c = chip(label, everything == v)
        c.setOnClickListener {
            p.edit().putBoolean("upcomingAll", v).apply()
            rerender()
        }
        sw.addView(c)
    }
    list.addView(sw)
    exportButtons(list, today, today.plusDays(27))
    val items = upcomingItems(this, today, today.plusDays(27), everything)
    if (items.isEmpty()) {
        val none = TextView(this)
        none.text = "Nothing coming up in the next 4 weeks: no exams, assignments, homework or High tasks."
        none.textSize = 15f
        none.setTextColor(getColor(R.color.text_dim))
        none.setPadding(0, dp(20), 0, dp(10))
        list.addView(none)
        return
    }
    val monday = today.minusDays((today.dayOfWeek.value - 1).toLong())
    var lastWeek = -1L
    for (u in items) {
        val week = ChronoUnit.WEEKS.between(monday, u.date.minusDays((u.date.dayOfWeek.value - 1).toLong()))
        if (week != lastWeek) {
            lastWeek = week
            val head = TextView(this)
            val wStart = monday.plusWeeks(week)
            head.text = (when (week) {
                0L -> "This week"
                1L -> "Next week"
                else -> "Week of " + dayMonth(wStart)
            }).uppercase()
            head.textSize = 11f
            head.letterSpacing = 0.14f
            head.setTextColor(getColor(R.color.text_dim))
            head.setPadding(0, dp(22), 0, dp(6))
            list.addView(head)
        }
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = rippled(rounded(getColor(R.color.surface), dp(14)), getColor(R.color.text_primary))
        row.setPadding(dp(12), dp(10), dp(14), dp(10))
        val when_ = LinearLayout(this)
        when_.orientation = LinearLayout.VERTICAL
        when_.gravity = Gravity.CENTER_HORIZONTAL
        val dname = TextView(this)
        dname.text = shortDay(u.date).substringBefore(' ')
        dname.textSize = 11f
        dname.setTextColor(getColor(R.color.text_secondary))
        when_.addView(dname)
        val dnum = TextView(this)
        dnum.text = u.date.dayOfMonth.toString()
        dnum.textSize = 18f
        dnum.setTextColor(if (u.date == today) getColor(R.color.accent) else getColor(R.color.text_primary))
        when_.addView(dnum)
        row.addView(when_, LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT))
        val bar = View(this)
        bar.background = rounded(u.color, dp(2))
        val bl = LinearLayout.LayoutParams(dp(4), dp(34))
        bl.marginStart = dp(8)
        bl.marginEnd = dp(12)
        row.addView(bar, bl)
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        val title = TextView(this)
        title.text = u.title
        title.textSize = 15.5f
        title.maxLines = 2
        title.setTextColor(getColor(R.color.text_primary))
        words.addView(title)
        val sub = TextView(this)
        sub.text = (if (u.time >= 0) fmtTime(u.time) + "  ·  " else "") + u.sub
        sub.textSize = 13f
        sub.setTextColor(u.color)
        words.addView(sub)
        row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        u.open?.let { go -> row.setOnClickListener { go(this) } }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(6)
        list.addView(row, lp)
    }
}

// ---------- Exams: every exam recorded ----------

/** All exams, grouped by month: upcoming first (with countdown colours), past ones greyed at the bottom. */
fun Activity.renderExams(list: LinearLayout, today: LocalDate) {
    val buttons = FlowLayout(this)
    val add = chip("+ Add exam", true)
    add.setOnClickListener {
        val courses = Courses.active()
        if (courses.isEmpty()) {
            android.widget.Toast.makeText(this, "Add a course first (cap icon on Today).", android.widget.Toast.LENGTH_LONG).show()
            return@setOnClickListener
        }
        AlertDialog.Builder(this).setTitle("Exam for which course?").setItems(courses.map { it.code }.toTypedArray()) { _, i ->
            startActivity(Intent(this, CoursesActivity::class.java).putExtra("addExamFor", courses[i].id))
        }.show()
    }
    buttons.addView(add)
    list.addView(buttons)
    val all = Courses.active().flatMap { c -> c.exams.map { Pair(c, it) } }
    val coming = all.filter { !it.second.date.isBefore(today) }
        .sortedWith(compareBy({ it.second.date }, { if (it.second.time >= 0) it.second.time else 9999 }))
    val past = all.filter { it.second.date.isBefore(today) }.sortedByDescending { it.second.date }
    exportButtons(list, today, coming.maxOfOrNull { it.second.date } ?: today.plusDays(27))
    if (all.isEmpty()) {
        val none = TextView(this)
        none.text = "No exams recorded yet. Tap \"+ Add exam\", or add them on the Courses screen (cap icon on Today)."
        none.textSize = 15f
        none.setTextColor(getColor(R.color.text_dim))
        none.setPadding(0, dp(20), 0, dp(10))
        list.addView(none)
        return
    }
    fun heading(text: String) {
        val h = TextView(this)
        h.text = text.uppercase()
        h.textSize = 11f
        h.letterSpacing = 0.14f
        h.setTextColor(getColor(R.color.text_dim))
        h.setPadding(0, dp(22), 0, dp(6))
        list.addView(h)
    }
    fun row(c: Course, e: Exam, isPast: Boolean) {
        val color = examColor(this, c, e.date, today)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.background = rippled(rounded(getColor(R.color.surface), dp(14)), getColor(R.color.text_primary))
        row.setPadding(dp(12), dp(10), dp(14), dp(10))
        if (isPast) row.alpha = 0.5f
        val day = LinearLayout(this)
        day.orientation = LinearLayout.VERTICAL
        day.gravity = Gravity.CENTER_HORIZONTAL
        val dn = TextView(this)
        dn.text = shortDay(e.date).substringBefore(' ')
        dn.textSize = 11f
        dn.setTextColor(getColor(R.color.text_secondary))
        day.addView(dn)
        val dd = TextView(this)
        dd.text = e.date.dayOfMonth.toString()
        dd.textSize = 18f
        dd.setTextColor(getColor(R.color.text_primary))
        day.addView(dd)
        row.addView(day, LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT))
        val bar = View(this)
        bar.background = rounded(Look.tone(c.color), dp(2))
        val bl = LinearLayout.LayoutParams(dp(4), dp(34))
        bl.marginStart = dp(8)
        bl.marginEnd = dp(12)
        row.addView(bar, bl)
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        val t = TextView(this)
        t.text = c.code + "  ·  " + e.title.ifBlank { "Exam" }
        t.textSize = 15.5f
        t.setTextColor(getColor(R.color.text_primary))
        words.addView(t)
        val sub = TextView(this)
        sub.text = shortDay(e.date) + (if (e.time >= 0) "  ·  " + fmtTime(e.time) else "") + "  ·  " +
            (if (isPast) "done" else Courses.countdown(e.date, today))
        sub.textSize = 13f
        sub.setTextColor(color)
        words.addView(sub)
        row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.setOnClickListener { startActivity(Intent(this, CoursesActivity::class.java)) }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(6)
        list.addView(row, lp)
    }
    var month: java.time.YearMonth? = null
    for ((c, e) in coming) {
        val m = java.time.YearMonth.from(e.date)
        if (m != month) {
            month = m
            heading(monthYear(e.date))
        }
        row(c, e, false)
    }
    if (past.isNotEmpty()) {
        heading("Past exams")
        for ((c, e) in past) row(c, e, true)
    }
}
