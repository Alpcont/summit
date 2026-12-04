package com.alp.summit

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.time.LocalDate

// ---------- Weekly themes (6.0) ----------

/** A weekday's theme, e.g. Saturday "📚 Library day", with an optional routine/stack as its template. Id "wd1" (Monday) … "wd7". */
class WeekTheme(id: String) : Synced(id) {
    var name = ""
    var emoji = ""
    var color = 0xFF5B9DFF.toInt()
    var template = ""                    // a Routine id applied once on each date with this theme ("" = none)

    val weekday: Int get() = id.removePrefix("wd").toIntOrNull() ?: 1
    val isSet: Boolean get() = name.isNotBlank() || emoji.isNotBlank()

    /** "📚 Library day". */
    fun label(): String = (emoji.trim() + " " + name.trim()).trim()

    override fun json(): JSONObject = JSONObject().put("id", id).put("name", name).put("emoji", emoji)
        .put("color", color).put("template", template).put("updated", updated)

    companion object {
        fun from(j: JSONObject): WeekTheme {
            val t = WeekTheme(j.getString("id"))
            t.name = j.optString("name")
            t.emoji = j.optString("emoji")
            t.color = j.optInt("color", t.color)
            t.template = j.optString("template")
            return t
        }
    }
}

/** What belongs to one date: a theme chosen for that date only, and the day's Peak. Id = the date. */
class DayInfo(id: String) : Synced(id) {
    var theme = ""                       // "" = the weekday's theme, "none" = no theme, "wd3" = that weekday's theme
    var peak = ""                        // the task that is this day's Peak ("" = none)

    override fun json(): JSONObject {
        val o = JSONObject().put("id", id).put("updated", updated)
        if (theme.isNotEmpty()) o.put("theme", theme)
        if (peak.isNotEmpty()) o.put("peak", peak)
        return o
    }

    companion object {
        fun from(j: JSONObject): DayInfo {
            val d = DayInfo(j.getString("id"))
            d.theme = j.optString("theme")
            d.peak = j.optString("peak")
            return d
        }
    }
}

object Days {
    fun info(d: LocalDate): DayInfo? = Store.days.get(d.toString())

    /** The day's own record, made when needed. */
    fun edit(d: LocalDate): DayInfo = info(d) ?: DayInfo(d.toString()).also { Store.days.add(it) }

    fun weekTheme(weekday: Int): WeekTheme? = Store.themes.get("wd$weekday")

    /** The theme of a date: the one chosen for it, else its weekday's. Null = none. */
    fun theme(d: LocalDate): WeekTheme? {
        val chosen = info(d)?.theme ?: ""
        val t = when {
            chosen == "none" -> null
            chosen.isNotEmpty() -> Store.themes.get(chosen)
            else -> weekTheme(d.dayOfWeek.value)
        }
        return t?.takeIf { it.isSet }
    }

    /** The routine/stack applied by itself on date `d` because of its theme. */
    fun template(d: LocalDate): Routine? = theme(d)?.template?.takeIf { it.isNotEmpty() }?.let { Store.routines.get(it) }

    // ----- Peak -----

    fun peak(d: LocalDate): Task? = info(d)?.peak?.takeIf { it.isNotEmpty() }?.let { Store.task(it) }?.takeIf { it.occursOn(d) }

    fun isPeak(t: Task, d: LocalDate?): Boolean = d != null && info(d)?.peak == t.id && t.occursOn(d)

    /** Makes `t` the Peak of `d` (replacing another one), or no Peak with null. */
    fun setPeak(d: LocalDate, t: Task?) {
        val i = edit(d)
        i.peak = t?.id ?: ""
        i.touch()
    }

    /** The day's tasks with its Peak moved to the very top. */
    fun peakFirst(d: LocalDate, list: List<Task>): List<Task> {
        val p = peak(d) ?: return list
        if (p !in list) return list
        return listOf(p) + list.filter { it !== p }
    }
}

/** The theme of `d` as a chip ("📚 Library day"); tap it to choose another theme for that date only. */
fun Activity.themeChip(d: LocalDate, changed: (removed: List<Task>) -> Unit): TextView? {
    val t = Days.theme(d)
    val c = chip(t?.label() ?: "+ Theme", t != null, if (t != null) Look.tone(t.color) else getColor(R.color.accent))
    if (t == null && Store.themes.items.none { it.isSet }) return null
    c.setOnClickListener { pickDayTheme(d, changed) }
    return c
}

/** Another theme (or none) for one date; offers to remove the tasks the old theme's template made that day. */
fun Activity.pickDayTheme(d: LocalDate, changed: (removed: List<Task>) -> Unit) {
    val themes = Store.themes.items.filter { it.isSet }.sortedBy { it.weekday }
    val names = listOf("Weekday's own (" + (Days.weekTheme(d.dayOfWeek.value)?.takeIf { it.isSet }?.label() ?: "none") + ")", "No theme") +
        themes.map { it.label() }
    AlertDialog.Builder(this).setTitle("Theme for " + relDayInline(d, LocalDate.now()))
        .setItems(names.toTypedArray()) { _, i ->
            val before = Days.template(d)
            val info = Days.edit(d)
            info.theme = when (i) {
                0 -> ""
                1 -> "none"
                else -> themes[i - 2].id
            }
            info.touch()
            Store.save()
            val made = if (before != null && before !== Days.template(d))
                Store.tasks.filter { it.stackId == before.id && it.stackDate == d.toString() } else emptyList()
            if (made.isEmpty()) {
                changed(emptyList())
                return@setItems
            }
            AlertDialog.Builder(this)
                .setMessage("Remove the " + plural(made.size, "task") + " \"" + before?.name + "\" made for this day?")
                .setPositiveButton("Remove") { _, _ ->
                    Store.tasks.removeAll(made.toSet())
                    Store.save()
                    Reminders.schedule(this)
                    changed(made)
                }
                .setNegativeButton("Keep them") { _, _ -> changed(emptyList()) }
                .show()
        }.show()
}

/** Settings → Weekly themes: a name, emoji and colour per weekday, and optionally a routine/stack as its template. */
class ThemesActivity : SheetActivity() {
    private val names = arrayOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setup("Weekly themes")
        render()
    }

    private fun render() {
        body.removeAllViews()
        text(body, "Give a weekday a theme, e.g. Saturday \"📚 Library day\". It shows on Today, in the Calendar and in the " +
            "evening planning. A template routine or stack is added by itself on that weekday (once per date).", 13f, R.color.text_dim, 4)
            .setLineSpacing(dp(2).toFloat(), 1f)
        for (wd in 1..7) {
            val t = Days.weekTheme(wd)
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.background = rippled(rounded(getColor(R.color.surface), dp(14)), getColor(R.color.text_primary))
            row.setPadding(dp(16), dp(12), dp(16), dp(12))
            val top = mtext(names[wd - 1], 13f, 700, getColor(R.color.text_secondary))
            row.addView(top)
            val main = mtext(t?.takeIf { it.isSet }?.label() ?: "No theme", 17f, 700,
                if (t != null && t.isSet) Look.tone(t.color) else getColor(R.color.text_dim))
            row.addView(main)
            Store.routines.get(t?.template)?.let { r ->
                row.addView(mtext("Template: " + r.name, 13f, 500, getColor(R.color.text_secondary)))
            }
            row.setOnClickListener { edit(wd) }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(8)
            body.addView(row, lp)
        }
    }

    private fun edit(wd: Int) {
        val old = Days.weekTheme(wd)
        var color = old?.color ?: HABIT_COLORS[(wd - 1) % HABIT_COLORS.size].second
        var template = old?.template ?: ""
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(22), dp(8), dp(22), 0)
        val emoji = EditText(this)
        emoji.hint = "Emoji, e.g. 📚"
        emoji.setText(old?.emoji ?: "")
        box.addView(emoji)
        val name = EditText(this)
        name.hint = "Theme, e.g. Library day"
        name.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        name.setText(old?.name ?: "")
        box.addView(name)
        val chips = FlowLayout(this)
        chips.setPadding(0, dp(12), 0, 0)
        box.addView(chips)
        fun paint() {
            chips.removeAllViews()
            for ((label, col) in HABIT_COLORS) {
                val c = chip(label, color == col, Look.tone(col))
                c.setOnClickListener {
                    color = col
                    paint()
                }
                chips.addView(c)
            }
            chips.addView(View(this), ViewGroup.LayoutParams(dp(2000), dp(1)))
            val t = mtext("Template", 12f, 700, getColor(R.color.text_dim))
            t.setPadding(0, dp(8), dp(8), dp(4))
            chips.addView(t)
            val none = chip("None", template.isEmpty())
            none.setOnClickListener {
                template = ""
                paint()
            }
            chips.addView(none)
            for (r in Store.routines.items.sortedBy { it.name.lowercase() }) {
                val c = chip(r.name, template == r.id)
                c.setOnClickListener {
                    template = if (template == r.id) "" else r.id
                    paint()
                }
                chips.addView(c)
            }
        }
        paint()
        AlertDialog.Builder(this).setTitle(names[wd - 1])
            .setView(android.widget.ScrollView(this).also { it.addView(box) })
            .setPositiveButton("Save") { _, _ ->
                val t = old ?: WeekTheme("wd$wd").also { Store.themes.add(it) }
                t.emoji = emoji.text.toString().trim()
                t.name = name.text.toString().trim()
                t.color = color
                t.template = template
                t.touch()
                Store.save()
                if (Stacks.ensure(this)) Reminders.schedule(this)
                render()
            }
            .setNeutralButton("Clear") { _, _ ->
                old?.let { Store.themes.remove(it) }
                Store.save()
                render()
            }
            .setNegativeButton("Cancel", null).show()
    }
}

/** Opens Settings → Weekly themes. */
fun Activity.openThemes() = startActivity(Intent(this, ThemesActivity::class.java))

// ---------- The Peak's moment ----------

/** A short flag-up when the day's Peak is ticked: the mountain celebration, smaller and quicker. */
class PeakMomentView(ctx: android.content.Context) : View(ctx) {
    private var t = 0f
    private val accent = ctx.getColor(R.color.accent)
    private val line = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
        color = accent
    }
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val text = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textAlign = android.graphics.Paint.Align.CENTER }
    private val ridge = android.graphics.Path()
    private val flag = android.graphics.Path()

    fun play(end: () -> Unit) {
        val a = android.animation.ValueAnimator.ofFloat(0f, 1f)
        a.duration = 1300
        a.interpolator = android.view.animation.LinearInterpolator()
        a.addUpdateListener {
            t = it.animatedValue as Float
            invalidate()
        }
        a.addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = end()
        })
        a.start()
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val d = resources.displayMetrics.density
        val alpha = minOf(1f, t / 0.1f) * minOf(1f, (1f - t) / 0.2f)
        val w = 190f * d
        val h = 150f * d
        val left = (width - w) / 2f
        val top = height * 0.38f - h / 2f
        fill.color = context.getColor(R.color.surface)
        fill.alpha = (245 * alpha).toInt()
        c.drawRoundRect(left, top, left + w, top + h, 28f * d, 28f * d, fill)
        val base = top + h * 0.62f
        val cx = left + w / 2f
        val peakX = cx + 6f * d
        val peakY = base - 44f * d
        ridge.rewind()
        ridge.moveTo(cx - 60f * d, base)
        ridge.lineTo(cx - 22f * d, base - 22f * d)
        ridge.lineTo(peakX, peakY)
        ridge.lineTo(cx + 34f * d, base - 20f * d)
        ridge.lineTo(cx + 60f * d, base)
        line.strokeWidth = 3f * d
        line.alpha = (255 * alpha).toInt()
        c.drawPath(ridge, line)
        val f = ((t - 0.12f) / 0.3f).coerceIn(0f, 1f)
        if (f > 0f) {
            val k = android.view.animation.OvershootInterpolator(2.5f).getInterpolation(f)
            val ft = peakY - 26f * d * k
            c.drawLine(peakX, peakY, peakX, ft, line)
            flag.rewind()
            flag.moveTo(peakX, ft)
            flag.lineTo(peakX + 17f * d * k, ft + 7f * d * k)
            flag.lineTo(peakX, ft + 14f * d * k)
            flag.close()
            fill.color = accent
            fill.alpha = (255 * alpha).toInt()
            c.drawPath(flag, fill)
        }
        text.color = withAlpha(context.getColor(R.color.text_primary), (255 * alpha * ((t - 0.25f) / 0.15f).coerceIn(0f, 1f)).toInt())
        text.textSize = 17f * d
        text.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        c.drawText("Peak done", cx, base + 30f * d, text)
    }
}

/** Plays the Peak's flag-up moment over the screen. */
fun peakMoment(a: Activity) {
    if (a.isFinishing) return
    val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
    val v = PeakMomentView(a)
    content.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    v.play { content.removeView(v) }
}

// ---------- Day hours, the overcommit bar and "Reflow my day" ----------

object DayLoad {
    fun from(ctx: android.content.Context): Int = prefs(ctx).getInt("dayFrom", 9 * 60)
    fun to(ctx: android.content.Context): Int = prefs(ctx).getInt("dayTo", 22 * 60)

    /** Minutes of open tasks (no duration = 30 min, like auto-fill). */
    fun planned(d: LocalDate): Int = Store.on(d).filter { !it.isDone(d) }.sumOf { if (it.duration > 0) it.duration else 30 }

    /** The day's hours minus phone calendar events and exams; today only from now on. */
    fun free(ctx: android.content.Context, d: LocalDate, today: LocalDate): Int {
        if (d.isBefore(today)) return 0
        val start = if (d == today) maxOf(from(ctx), nowMinutes()) else from(ctx)
        val end = to(ctx)
        if (start >= end) return 0
        val busy = (PhoneCalendar.on(ctx, d) + Courses.examEvents(d)).filter { !it.allDay }
            .map { Pair(maxOf(start, it.start), minOf(end, it.end)) }.filter { it.first < it.second }.sortedBy { it.first }
        var taken = 0
        var reach = start
        for ((a, b) in busy) {
            val s = maxOf(a, reach)
            if (b > s) {
                taken += b - s
                reach = b
            }
        }
        return maxOf(0, end - start - taken)
    }

    /** "9 h 10 m", "45 m", "2 h". */
    fun hm(m: Int): String = when {
        m < 60 -> "$m m"
        m % 60 == 0 -> "${m / 60} h"
        else -> "${m / 60} h ${m % 60} m"
    }

    /** 0 calm, 1 orange (above 90%), 2 red (over). */
    fun level(planned: Int, free: Int): Int = when {
        planned > free -> 2
        planned * 10 > free * 9 -> 1
        else -> 0
    }

    /** Running late: an open timed task ended more than 10 minutes ago, or "Start my day" is over its planned time. */
    fun late(ctx: android.content.Context, today: LocalDate): Boolean {
        val now = nowMinutes()
        val running = Focus.task(ctx)
        if (Store.on(today).any { !it.isDone(today) && it.time >= 0 && it !== running && it.time + (if (it.duration > 0) it.duration else 30) + 10 < now }) return true
        if (running != null && Focus.dayMode(ctx) && running.duration > 0 &&
            running.worked(today) + Focus.unloggedMinutes(ctx) > running.duration) return true
        return false
    }
}

/** "Planned 9 h 10 m · Free 7 h 30 m" with a bar: calm when it fits, orange above 90%, red when over. Tap (orange or red) to lighten the day. */
fun Activity.loadBar(d: LocalDate, today: LocalDate, changed: () -> Unit): View {
    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(0, dp(12), 0, dp(2))
    val words = mtext("", 13f, 600, getColor(R.color.text_secondary))
    box.addView(words)
    val bar = BarView(this)
    val bl = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    bl.topMargin = dp(6)
    box.addView(bar, bl)
    fun paint() {
        val planned = DayLoad.planned(d)
        val free = DayLoad.free(this, d, today)
        val level = DayLoad.level(planned, free)
        val color = when (level) {
            0 -> Look.tone(0xFF3DDC97.toInt())
            1 -> getColor(R.color.accent)
            else -> getColor(R.color.danger)
        }
        words.text = "Planned " + DayLoad.hm(planned) + "  ·  Free " + DayLoad.hm(free) +
            (if (level == 2) "  ·  over by " + DayLoad.hm(planned - free) + "  ›" else if (level == 1) "  ·  tight  ›" else "")
        words.setTextColor(if (level == 0) getColor(R.color.text_secondary) else color)
        bar.color = color
        bar.fraction = if (free <= 0) (if (planned > 0) 1f else 0f) else planned.toFloat() / free
        bar.invalidate()
        box.isClickable = level > 0
    }
    paint()
    box.setOnClickListener {
        if (DayLoad.level(DayLoad.planned(d), DayLoad.free(this, d, today)) > 0) lightenSheet(d, today) {
            paint()
            changed()
        }
    }
    return box
}

/** Low, then Medium tasks of the day, each with one-tap "Tomorrow" or "Someday"; the numbers update as you go. */
fun Activity.lightenSheet(d: LocalDate, today: LocalDate, closed: () -> Unit) {
    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(22), dp(8), dp(22), dp(8))
    fun fill() {
        box.removeAllViews()
        val planned = DayLoad.planned(d)
        val free = DayLoad.free(this, d, today)
        val level = DayLoad.level(planned, free)
        box.addView(mtext("Planned " + DayLoad.hm(planned) + "  ·  Free " + DayLoad.hm(free), 15f, 700,
            getColor(if (level == 2) R.color.danger else if (level == 1) R.color.accent else R.color.text_primary)))
        val peak = Days.peak(d)
        val candidates = Store.on(d).filter { !it.isDone(d) && !it.repeating && !it.fixed && it !== peak && it.priority <= 2 }
            .sortedWith(compareBy({ it.priority }, { if (it.time >= 0) it.time else 9999 }))
        if (candidates.isEmpty()) box.addView(mtext("No Low or Medium tasks left to move.", 14f, 500, getColor(R.color.text_dim)))
        var lastPriority = 0
        for (t in candidates) {
            if (t.priority != lastPriority) {
                lastPriority = t.priority
                val h = mtext(if (t.priority == 1) "LOW" else "MEDIUM", 11f, 700, getColor(R.color.text_dim))
                h.letterSpacing = 0.14f
                h.setPadding(0, dp(14), 0, dp(4))
                box.addView(h)
            }
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = android.view.Gravity.CENTER_VERTICAL
            row.setPadding(0, dp(4), 0, dp(4))
            val words = LinearLayout(this)
            words.orientation = LinearLayout.VERTICAL
            words.addView(mtext(t.title, 15f, 600, getColor(R.color.text_primary)))
            words.addView(mtext((if (t.time >= 0) fmtTime(t.time) + "  ·  " else "") + DayLoad.hm(if (t.duration > 0) t.duration else 30),
                12f, 500, getColor(R.color.text_secondary)))
            row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            for ((label, target) in listOf("Tomorrow" to d.plusDays(1), "Someday" to null)) {
                val c = chip(label, false)
                c.textSize = 13f
                c.setOnClickListener {
                    Store.move(t, target)
                    Store.save()
                    Reminders.schedule(this)
                    fill()
                }
                row.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
            }
            box.addView(row)
        }
    }
    fill()
    AlertDialog.Builder(this).setTitle("Lighten " + relDayInline(d, today))
        .setView(android.widget.ScrollView(this).also { it.addView(box) })
        .setPositiveButton("Done", null)
        .setOnDismissListener { closed() }
        .show()
}

/** One task moved by Reflow: from `old` to `time`. */
class Move(val task: Task, val old: Int, val time: Int)

object Reflow {
    /**
     * Today's open, non-fixed timed tasks that have not been started move to start from now on,
     * in their order and with their durations, jumping over fixed things (fixed and repeating
     * tasks, the running one, calendar events, exams). A task is never moved earlier than it was.
     * Returns (moves, did not fit before the day's end).
     */
    fun plan(ctx: android.content.Context, today: LocalDate): Pair<List<Move>, List<Task>> {
        val end = DayLoad.to(ctx)
        val now = nowMinutes()
        val running = Focus.task(ctx)
        val all = Store.on(today)
        val movable = all.filter { !it.isDone(today) && it.time >= 0 && !it.fixed && !it.repeating && it !== running && it.worked(today) == 0 }
            .sortedBy { it.time }
        val busy = ArrayList<Pair<Int, Int>>()
        for (t in all) if (!t.isDone(today) && t.time >= 0 && t !in movable && t !== running) busy.add(Pair(t.time, t.time + maxOf(t.duration, 15)))
        if (running != null) busy.add(Pair(now, now + maxOf(5, running.duration - running.worked(today) - Focus.unloggedMinutes(ctx))))
        for (e in PhoneCalendar.on(ctx, today) + Courses.examEvents(today)) if (!e.allDay) busy.add(Pair(e.start, e.end))
        var cursor = (now + 4) / 5 * 5
        val moves = ArrayList<Move>()
        val left = ArrayList<Task>()
        for (t in movable) {
            val len = if (t.duration > 0) t.duration else 30
            var at = maxOf(cursor, t.time)
            while (at + len <= end && busy.any { it.first < at + len && it.second > at }) {
                at = busy.filter { it.first < at + len && it.second > at }.maxOf { it.second }
            }
            if (at + len > end) {
                left.add(t)
                continue
            }
            if (at != t.time) moves.add(Move(t, t.time, at))
            busy.add(Pair(at, at + len))
            cursor = at + len
        }
        return Pair(moves, left)
    }
}

/** The preview: what moves where, and what does not fit (Tomorrow / Someday / Leave without time). `accept` after "Accept". */
fun Activity.reflowPreview(today: LocalDate, accept: (List<Move>, Map<Task, Int>) -> Unit) {
    val (moves, left) = Reflow.plan(this, today)
    if (moves.isEmpty() && left.isEmpty()) {
        android.widget.Toast.makeText(this, "Nothing to reflow: every open task with a time already fits from now on.",
            android.widget.Toast.LENGTH_LONG).show()
        return
    }
    val choice = HashMap<Task, Int>()     // 0 tomorrow, 1 someday, 2 leave without time
    for (t in left) choice[t] = 0
    val box = LinearLayout(this)
    box.orientation = LinearLayout.VERTICAL
    box.setPadding(dp(22), dp(8), dp(22), dp(8))
    for (m in moves) {
        box.addView(mtext(fmtTime(m.old) + " → " + fmtTime(m.time) + "   " + m.task.title, 15f, 500, getColor(R.color.text_primary))
            .also { it.setPadding(0, dp(3), 0, dp(3)) })
    }
    if (left.isNotEmpty()) {
        box.addView(mtext("Does not fit before " + fmtTime(DayLoad.to(this)) + ":", 13f, 700, getColor(R.color.danger))
            .also { it.setPadding(0, dp(14), 0, dp(4)) })
        for (t in left) {
            box.addView(mtext(t.title, 15f, 600, getColor(R.color.text_primary)).also { it.setPadding(0, dp(6), 0, dp(2)) })
            val row = FlowLayout(this)
            fun paint() {
                row.removeAllViews()
                for ((i, label) in listOf("Tomorrow", "Someday", "Leave without time").withIndex()) {
                    val c = chip(label, choice[t] == i)
                    c.textSize = 13f
                    c.setOnClickListener {
                        choice[t] = i
                        paint()
                    }
                    row.addView(c)
                }
            }
            paint()
            box.addView(row)
        }
    }
    AlertDialog.Builder(this).setTitle("Reflow my day")
        .setView(android.widget.ScrollView(this).also { it.addView(box) })
        .setPositiveButton("Accept") { _, _ -> accept(moves, choice) }
        .setNegativeButton("Cancel", null)
        .show()
}
