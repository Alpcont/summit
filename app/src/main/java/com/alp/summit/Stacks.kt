package com.alp.summit

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate

/**
 * Habit stacks (6.0). A stack is a Routine with its steps in order ("After [previous step], I will
 * [next step]"). On its weekdays its tasks are made by themselves, once per date; the tasks carry
 * the stack, the date and the step (Task.stackId, stackDate, stepId), so they are never made twice.
 */
object Stacks {
    private const val CH_STEP = "stack_steps"
    private const val NID_STEP = 79

    /** A stack whose card should slide in (after its step was ticked on the Next up card). */
    var slideIn = ""

    // ---------- Making the day's tasks ----------

    /**
     * The first time a date becomes today or tomorrow, the stacks planned for it make their tasks.
     * Ids are fixed per stack, date and step, so phone and tablet make the very same tasks.
     */
    fun ensure(ctx: Context): Boolean {
        Store.load(ctx)
        val today = LocalDate.now()
        var changed = false
        for (d in listOf(today, today.plusDays(1))) {
            for (r in wanted(d)) if (d.toString() !in r.made && r.items.isNotEmpty()) {
                for (item in r.items) {
                    val id = "stk-" + r.id + "-" + d + "-" + item.id
                    if (Store.task(id) == null) Store.tasks.add(r.stepTask(item, d, id))
                }
                r.markMade(d)
                changed = true
            }
        }
        if (changed) Store.save()
        return changed
    }

    /** The stacks that make their tasks by themselves on day `d`. */
    fun wanted(d: LocalDate): List<Routine> =
        (Store.routines.items.filter { it.runsOn(d) } + listOfNotNull(Days.template(d))).distinct()

    // ---------- Questions about stacks and steps ----------

    fun stackOf(t: Task): Routine? = if (t.stackId.isEmpty()) null else Store.routines.get(t.stackId)

    fun stepOf(t: Task): RoutineItem? = stackOf(t)?.items?.firstOrNull { it.id == t.stepId }

    /** The stack's tasks made for `date`, in the order of its steps. */
    fun tasksOf(r: Routine, date: LocalDate): List<Task> {
        val key = date.toString()
        val order = r.items.map { it.id }
        return Store.tasks.filter { it.stackId == r.id && it.stackDate == key }
            .sortedBy { order.indexOf(it.stepId).let { i -> if (i < 0) 999 else i } }
    }

    /** The next open step of the same stack and date after `t` (or the first open one before it). */
    fun nextStep(t: Task): Task? {
        val r = stackOf(t) ?: return null
        val d = try { LocalDate.parse(t.stackDate) } catch (e: Exception) { return null }
        val all = tasksOf(r, d)
        val i = all.indexOf(t)
        return all.drop(i + 1).firstOrNull { !it.isDone(it.date) } ?: all.take(maxOf(0, i)).firstOrNull { !it.isDone(it.date) }
    }

    /** How many planned days in a row before this one the same step was missed (0, 1 or 2 = two or more). */
    fun missRun(t: Task): Int {
        if (t.stackId.isEmpty() || t.stepId.isEmpty()) return 0
        val earlier = Store.tasks.filter { it.stackId == t.stackId && it.stepId == t.stepId && it.stackDate < t.stackDate }
            .sortedByDescending { it.stackDate }
        var n = 0
        for (e in earlier) {
            if (e.isDone(e.date)) break
            n++
            if (n >= 2) break
        }
        return n
    }

    /** "After Wake up", "At 08:30", or "" for the first step of a stack without an anchor. */
    fun anchorText(r: Routine): String {
        val p = r.anchor.substringAfter(':', "")
        return when {
            r.anchor == "time" && r.anchorTime >= 0 -> "At " + fmtTime(r.anchorTime)
            r.anchor.startsWith("habit:") -> Store.habits.get(p)?.let { "After " + it.title } ?: ""
            r.anchor.startsWith("task:") && p.isNotBlank() -> "After $p"
            else -> ""
        }
    }

    /** "After *Wake up*, I will *Weigh myself*" for step `i` (a pinned time: "At 08:30, I will …"). */
    fun sentence(ctx: Context, r: Routine, items: List<RoutineItem>, i: Int): CharSequence {
        val sb = SpannableStringBuilder()
        fun strong(s: String) {
            val start = sb.length
            sb.append(s)
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(ctx.getColor(R.color.text_primary)), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val item = items[i]
        val anchor = if (i == 0) anchorText(r) else ""
        when {
            item.time >= 0 -> sb.append("At " + fmtTime(item.time) + ", I will ")
            i > 0 -> {
                sb.append("After ")
                strong(items[i - 1].title)
                sb.append(", I will ")
            }
            anchor.startsWith("After ") -> {
                sb.append("After ")
                strong(anchor.removePrefix("After "))
                sb.append(", I will ")
            }
            anchor.isNotEmpty() -> sb.append("$anchor, I will ")
            else -> sb.append("First, I will ")
        }
        strong(item.title)
        return sb
    }

    /** "Mon–Fri · at 08:30" or "By hand". */
    fun whenText(r: Routine): String {
        val days = when (r.days) {
            0 -> "By hand"
            else -> habitDays(r.days)
        }
        val a = anchorText(r)
        return if (a.isEmpty()) days else days + "  ·  " + a.replaceFirstChar { it.lowercase() }
    }

    // ---------- Apps ----------

    /** The installed apps that can be opened, as (package, name), by name. */
    fun apps(ctx: Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(i, 0)
            .map { Pair(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
            .filter { it.first != ctx.packageName }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }

    /** How to open the step's app, or null (no app, or not installed). */
    fun appIntent(ctx: Context, item: RoutineItem?): Intent? {
        val pkg = item?.appPkg ?: return null
        if (pkg.isEmpty()) return null
        return try {
            ctx.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } catch (e: Exception) {
            null
        }
    }

    fun openApp(ctx: Context, item: RoutineItem?) {
        val i = appIntent(ctx, item) ?: return
        try {
            ctx.startActivity(i)
        } catch (e: Exception) {
            // Gone in the meantime.
        }
    }

    // ---------- Run mode, the two-minute version, weak links ----------

    /**
     * Runs a stack with the focus engine, one step at a time. A stack with no tasks today gets
     * them first (as if applied by hand).
     */
    fun run(a: Activity, r: Routine) {
        val today = LocalDate.now()
        if (tasksOf(r, today).isEmpty()) {
            if (r.items.isEmpty()) return
            r.apply(today)
            Store.save()
            Reminders.schedule(a)
        }
        val first = tasksOf(r, today).firstOrNull { !it.isDone(it.date) }
        if (first == null) {
            android.widget.Toast.makeText(a, "Every step of " + r.name + " is done today.", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        a.beginFocus(first, today, 0, true, r.id, r.focusRules) {
            a.startActivity(Intent(a, FocusActivity::class.java).putExtra("runStart", true))
        }
    }

    /** "Did the 2-minute version": ticked, marked Mini (2′), and its habit linked like any tick. */
    fun doMini(ctx: Context, t: Task, d: LocalDate?) {
        t.mini = true
        Store.setDone(t, d, true)
    }

    /** Per step over its last 30 planned days before today: (step, days planned, days done, of those Mini). */
    class StepStat(val item: RoutineItem, val planned: Int, val done: Int, val mini: Int)

    fun stats(r: Routine, today: LocalDate): List<StepStat> = r.items.map { item ->
        val past = Store.tasks.filter { it.stackId == r.id && it.stepId == item.id && it.stackDate < today.toString() }
            .sortedByDescending { it.stackDate }.distinctBy { it.stackDate }.take(30)
        val done = past.filter { it.isDone(it.date) }
        StepStat(item, past.size, done.size, done.count { it.mini })
    }

    fun showStats(a: Activity, r: Routine) {
        val list = stats(r, LocalDate.now())
        val box = LinearLayout(a)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(a.dp(24), a.dp(8), a.dp(24), 0)
        val weak = list.filter { it.planned >= 3 }.minByOrNull { it.done.toFloat() / it.planned }
            ?.takeIf { it.done < it.planned }
        if (list.all { it.planned == 0 }) {
            box.addView(a.mtext("No planned days yet. Stats show up after the stack has run for a day.", 14f, 500, a.getColor(R.color.text_secondary)))
        }
        if (weak != null) {
            val s = a.mtext(weak.item.title + " is your weak link: done ${weak.done} of ${weak.planned} days.", 15f, 700, a.getColor(R.color.danger))
            s.setPadding(0, 0, 0, a.dp(10))
            box.addView(s)
        }
        for (st in list) {
            val line = a.mtext(st.item.title, 15f, 700, a.getColor(if (st === weak) R.color.danger else R.color.text_primary))
            line.setPadding(0, a.dp(8), 0, 0)
            box.addView(line)
            val pct = if (st.planned == 0) 0 else st.done * 100 / st.planned
            val miniPct = if (st.done == 0) 0 else st.mini * 100 / st.done
            box.addView(a.mtext(
                if (st.planned == 0) "No planned days yet"
                else "$pct% done  ·  ${st.done} of ${plural(st.planned, "day")}" + (if (st.mini > 0) "  ·  $miniPct% of that as 2′" else ""),
                13f, 500, a.getColor(R.color.text_secondary)))
        }
        AlertDialog.Builder(a).setTitle(r.name + "  ·  last 30 planned days")
            .setView(android.widget.ScrollView(a).also { it.addView(box) })
            .setPositiveButton("Close", null).show()
    }

    // ---------- "Next step" notification ----------

    /** A step was ticked outside the app (widget or notification): say what comes next. */
    fun tickedOutside(ctx: Context, t: Task) {
        if (t.stackId.isEmpty() || !t.isDone(t.date)) return
        if (!prefs(ctx).getBoolean("nextStepNote", true) || !Reminders.canNotify(ctx)) return
        val next = nextStep(t) ?: return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CH_STEP, "Habit stack: next step", NotificationManager.IMPORTANCE_DEFAULT))
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val b = Notification.Builder(ctx, CH_STEP)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(ctx.getColor(R.color.accent))
            .setContentTitle("Next: " + next.title)
            .setContentText("After " + t.title + (stackOf(t)?.let { "  ·  " + it.name } ?: ""))
            .setContentIntent(PendingIntent.getActivity(ctx, 81, open, flags))
            .setAutoCancel(true)
            .setTimeoutAfter(60 * 60_000L)
        val step = stepOf(next)
        appIntent(ctx, step)?.let {
            b.addAction(Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_stat), "Open " + step?.appName,
                PendingIntent.getActivity(ctx, 82, it, flags)
            ).build())
        }
        nm.notify(NID_STEP, b.build())
    }
}

// ---------- The Stacks view of the Chains tab ----------

/** The line on the left of a stack's steps: a dot per step, joined by a line. */
class StepRail(ctx: Context) : View(ctx) {
    var first = false
    var last = false
    var color = 0
    var filled = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = resources.displayMetrics.density

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = 17f * d
        p.color = withAlpha(color, 0x66)
        p.strokeWidth = 2f * d
        if (!first) c.drawLine(cx, 0f, cx, cy, p)
        if (!last) c.drawLine(cx, cy, cx, height.toFloat(), p)
        p.style = if (filled) Paint.Style.FILL else Paint.Style.STROKE
        p.color = color
        c.drawCircle(cx, cy, 6f * d, p)
        p.style = Paint.Style.FILL
    }
}

/** Every stack as a card: its steps as a chain, today's progress, Run, Edit and Stats. */
fun Activity.stackCards(list: LinearLayout, rerender: () -> Unit) {
    val today = LocalDate.now()
    val stacks = Store.routines.items.sortedWith(compareBy({ if (it.days == 0) 1 else 0 }, { it.name.lowercase() }))
    if (stacks.isEmpty()) {
        val none = mtext("No stacks yet. A stack is a chain of steps: \"After I wake up, I will weigh myself.\" " +
            "Pick weekdays and its tasks appear by themselves.", 14f, 500, getColor(R.color.text_dim))
        none.setLineSpacing(dp(3).toFloat(), 1f)
        none.setPadding(0, dp(20), 0, dp(8))
        list.addView(none)
    }
    for (r in stacks) list.addView(stackCard(r, today, rerender))
    val add = chip("+ New stack", true)
    add.setOnClickListener { startActivity(Intent(this, RoutineActivity::class.java).putExtra("stack", true)) }
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    lp.topMargin = dp(16)
    list.addView(add, lp)
}

private fun Activity.stackCard(r: Routine, today: LocalDate, rerender: () -> Unit): View {
    val accent = getColor(R.color.accent)
    val card = LinearLayout(this)
    card.orientation = LinearLayout.VERTICAL
    card.background = rounded(getColor(R.color.surface), dp(22))
    card.setPadding(dp(16), dp(14), dp(16), dp(14))
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    lp.topMargin = dp(14)
    card.layoutParams = lp

    val todays = Stacks.tasksOf(r, today)
    val head = LinearLayout(this)
    head.orientation = LinearLayout.HORIZONTAL
    head.gravity = Gravity.CENTER_VERTICAL
    val words = LinearLayout(this)
    words.orientation = LinearLayout.VERTICAL
    val name = mtext(r.name.ifBlank { "Stack" }, 18f, 800, getColor(R.color.text_primary))
    words.addView(name)
    val sub = mtext(Stacks.whenText(r), 12.5f, 600, getColor(R.color.text_secondary))
    sub.setPadding(0, dp(2), 0, 0)
    words.addView(sub)
    head.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    if (todays.isNotEmpty()) {
        val done = todays.count { it.isDone(it.date) }
        val score = mtext("$done/${todays.size}", 20f, 800, if (done == todays.size) accent else getColor(R.color.text_primary))
        head.addView(score)
    }
    card.addView(head)

    // The steps, one under another, joined by a line.
    val chain = LinearLayout(this)
    chain.orientation = LinearLayout.VERTICAL
    chain.setPadding(0, dp(10), 0, 0)
    card.addView(chain)
    if (r.items.isEmpty()) {
        val none = mtext("No steps yet. Tap Edit to add some.", 13.5f, 500, getColor(R.color.text_dim))
        chain.addView(none)
    }
    for ((i, item) in r.items.withIndex()) {
        val t = todays.firstOrNull { it.stepId == item.id }
        val done = t != null && t.isDone(t.date)
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val rail = StepRail(this)
        rail.first = i == 0
        rail.last = i == r.items.size - 1
        rail.color = accent
        rail.filled = done
        row.addView(rail, LinearLayout.LayoutParams(dp(22), ViewGroup.LayoutParams.MATCH_PARENT))
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(8), dp(6), 0, dp(8))
        val title = mtext(item.title + (if (t?.mini == true) "  2′" else ""), 15f, 600,
            getColor(if (done) R.color.text_dim else R.color.text_primary))
        if (done) title.paintFlags = title.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        box.addView(title)
        val parts = ArrayList<String>()
        if (item.time >= 0) parts.add(fmtTime(item.time))
        if (item.duration > 0) parts.add(fmtDuration(item.duration))
        if (item.twoMin.isNotBlank()) parts.add("2′: " + item.twoMin)
        if (item.appPkg.isNotEmpty() && Stacks.appIntent(this, item) != null) parts.add("opens " + item.appName)
        if (parts.isNotEmpty()) box.addView(mtext(parts.joinToString("  ·  "), 12f, 500, getColor(R.color.text_secondary)))
        // Never miss twice: orange after one missed day, red after two.
        if (t != null && !done) {
            val miss = Stacks.missRun(t)
            if (miss > 0) {
                val tag = mtext(if (miss >= 2) "Missed twice: today counts" else "Don't miss twice", 11.5f, 800,
                    getColor(if (miss >= 2) R.color.danger else R.color.accent))
                tag.setPadding(0, dp(2), 0, 0)
                box.addView(tag)
            }
        }
        row.addView(box, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // A step linked to a habit shows that habit's flame and chain.
        Store.habits.get(item.habitId)?.let { h ->
            val streak = h.streak(today)
            val flame = ImageView(this)
            flame.setImageResource(R.drawable.ic_flame)
            flame.setColorFilter(habitGlow(h, streak))
            flame.imageAlpha = if (h.ticked(today)) 255 else 110
            row.addView(flame, LinearLayout.LayoutParams(dp(22), dp(22)).apply { topMargin = dp(6) })
            row.addView(mtext(streak.toString(), 13f, 800, getColor(R.color.text_primary)),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(7)
                    marginStart = dp(2)
                })
        }
        chain.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    val buttons = FlowLayout(this)
    buttons.setPadding(0, dp(8), 0, 0)
    if (r.items.isNotEmpty()) {
        val run = chip("▶  Run", true)
        run.setOnClickListener { Stacks.run(this, r) }
        buttons.addView(run)
    }
    val edit = chip("Edit", false)
    edit.setOnClickListener { startActivity(Intent(this, RoutineActivity::class.java).putExtra("id", r.id).putExtra("stack", true)) }
    buttons.addView(edit)
    val stats = chip("Stats", false)
    stats.setOnClickListener { Stacks.showStats(this, r) }
    buttons.addView(stats)
    card.addView(buttons)
    return card
}

// ---------- "Next up" on Today ----------

/** A slim card per stack with open steps today: "After Weigh yourself → now Go to campus". */
fun Activity.nextUpCards(today: LocalDate, onTick: (Task) -> Unit): List<View> {
    val out = ArrayList<View>()
    val stacks = Store.routines.items.sortedBy { r -> r.anchorTime.takeIf { it >= 0 } ?: r.items.firstOrNull { it.time >= 0 }?.time ?: 9999 }
    for (r in stacks) {
        val all = Stacks.tasksOf(r, today).filter { it.date == today }
        val now = all.firstOrNull { !it.isDone(today) } ?: continue
        val i = all.indexOf(now)
        val before = if (i > 0) all[i - 1].title else Stacks.anchorText(r).removePrefix("After ").takeIf { !it.startsWith("At ") } ?: ""
        val card = LinearLayout(this)
        card.orientation = LinearLayout.HORIZONTAL
        card.gravity = Gravity.CENTER_VERTICAL
        card.background = rounded(getColor(R.color.surface), dp(18))
        card.setPadding(dp(6), dp(8), dp(12), dp(8))
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(10)
        card.layoutParams = lp
        val box = BoxView(this)
        box.color = getColor(R.color.accent)
        box.contentDescription = "Tick " + now.title
        card.addView(box, LinearLayout.LayoutParams(dp(44), dp(44)))
        val words = LinearLayout(this)
        words.orientation = LinearLayout.VERTICAL
        words.setPadding(dp(4), 0, dp(6), 0)
        val top = (if (before.isNotEmpty()) "After $before  →  now" else r.name + "  ·  now") + "  ·  ${i + 1}/${all.size}"
        val small = mtext(top, 12f, 600, getColor(R.color.text_secondary))
        small.maxLines = 1
        small.ellipsize = android.text.TextUtils.TruncateAt.END
        words.addView(small)
        val big = mtext(now.title, 16f, 800, getColor(R.color.text_primary))
        big.maxLines = 2
        words.addView(big)
        val miss = Stacks.missRun(now)
        if (miss > 0) words.addView(mtext("Don't miss twice", 11.5f, 800, getColor(R.color.accent)))
        card.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Run (the whole stack), Start (focus on this step), Open (the step's app).
        val acts = FlowLayout(this)
        acts.setPadding(0, dp(6), 0, 0)
        words.addView(acts)
        fun small(label: String, on: Boolean, act: () -> Unit) {
            val c = chip(label, on)
            c.textSize = 13f
            c.setPadding(dp(12), dp(5), dp(12), dp(5))
            c.setOnClickListener { act() }
            acts.addView(c)
        }
        small("▶ Run", true) { Stacks.run(this, r) }
        small("Start", false) {
            val len = if (now.duration > 0) now.duration else prefs(this).getInt("focusLen", 50)
            beginFocus(now, today, len, false) { startActivity(Intent(this, FocusActivity::class.java)) }
        }
        val item = Stacks.stepOf(now)
        if (Stacks.appIntent(this, item) != null) small("Open " + (item?.appName ?: ""), false) { Stacks.openApp(this, item) }
        box.setOnClickListener {
            box.setChecked(true, true)
            card.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            Stacks.slideIn = r.id
            words.animate().alpha(0f).translationX(-dp(40).toFloat()).setDuration(180).start()
            card.postDelayed({ onTick(now) }, 220)
        }
        if (Stacks.slideIn == r.id) {
            Stacks.slideIn = ""
            words.alpha = 0f
            words.translationX = dp(40).toFloat()
            words.animate().alpha(1f).translationX(0f).setDuration(260).setInterpolator(DecelerateInterpolator(1.6f)).start()
        }
        out.add(card)
    }
    return out
}

// ---------- Moving rows by dragging a handle ----------

/** Hold the `handle` of `row` (a child of `box`) and drag it up or down; `drop(from, to)` after letting go. */
@SuppressLint("ClickableViewAccessibility")
fun dragToReorder(box: LinearLayout, handle: View, row: View, drop: (Int, Int) -> Unit) {
    var downY = 0f
    var from = 0
    var to = 0
    handle.setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.parent?.requestDisallowInterceptTouchEvent(true)
                downY = e.rawY
                from = box.indexOfChild(row)
                to = from
                row.translationZ = v.dp(8).toFloat()
                row.alpha = 0.92f
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            MotionEvent.ACTION_MOVE -> {
                v.parent?.requestDisallowInterceptTouchEvent(true)
                val firstChild = box.getChildAt(0)
                val lastChild = box.getChildAt(box.childCount - 1)
                val y = (e.rawY - downY).coerceIn((firstChild.top - row.top).toFloat(), (lastChild.bottom - row.bottom).toFloat())
                row.translationY = y
                val center = row.top + row.height / 2f + y
                var index = 0
                for (k in 0 until box.childCount) {
                    val c = box.getChildAt(k)
                    if (c !== row && c.top + c.height / 2f < center) index++
                }
                if (index != to) {
                    to = index
                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    val step = row.height + ((row.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0).toFloat()
                    for (k in 0 until box.childCount) {
                        val c = box.getChildAt(k)
                        if (c === row) continue
                        val target = when {
                            from < to && k in (from + 1)..to -> -step
                            to < from && k in to until from -> step
                            else -> 0f
                        }
                        c.animate().translationY(target).setDuration(150).start()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                for (k in 0 until box.childCount) {
                    val c = box.getChildAt(k)
                    c.animate().cancel()
                    c.translationY = 0f
                }
                row.translationZ = 0f
                row.alpha = 1f
                if (to != from) drop(from, to)
            }
        }
        true
    }
}

// ---------- Making or changing a routine / stack ----------

/** A routine or habit stack: name, when it starts, its weekdays, its steps in order, prep for the evening before. */
class RoutineActivity : SheetActivity() {
    private lateinit var routine: Routine
    private var isNew = false
    private lateinit var nameInput: EditText
    private lateinit var prepInput: EditText
    private lateinit var setupBox: LinearLayout
    private lateinit var itemsBox: LinearLayout
    // Working copies; nothing is stored until Save.
    private val items = ArrayList<RoutineItem>()
    private var days = 0
    private var anchor = ""
    private var anchorTime = -1
    private var focusRules = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val found = Store.routines.get(intent.getStringExtra("id"))
        isNew = found == null
        routine = found ?: Routine()
        val word = if (intent.getBooleanExtra("stack", false) || routine.days != 0 || routine.anchor.isNotEmpty()) "stack" else "routine"
        setup(if (isNew) "New $word" else word.replaceFirstChar { it.uppercase() })
        for (it in routine.items) items.add(it.copy())
        days = routine.days
        anchor = routine.anchor
        anchorTime = routine.anchorTime
        focusRules = routine.focusRules

        nameInput = EditText(this)
        nameInput.hint = "Name, e.g. Morning stack"
        nameInput.textSize = 20f
        nameInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        nameInput.setTextColor(getColor(R.color.text_primary))
        nameInput.setHintTextColor(getColor(R.color.text_dim))
        nameInput.background = null
        nameInput.setText(routine.name)
        body.addView(nameInput)

        setupBox = LinearLayout(this)
        setupBox.orientation = LinearLayout.VERTICAL
        body.addView(setupBox)

        label(body, "Steps  ·  drag ≡ to reorder")
        itemsBox = LinearLayout(this)
        itemsBox.orientation = LinearLayout.VERTICAL
        body.addView(itemsBox)
        val add = chip("+ Add a step", true)
        add.setOnClickListener { editItem(null) }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12)
        body.addView(add, lp)

        label(body, "Prepare the evening before")
        prepInput = EditText(this)
        prepInput.hint = "One per line, e.g. Pack your meal"
        prepInput.textSize = 15f
        prepInput.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        prepInput.setTextColor(getColor(R.color.text_primary))
        prepInput.setHintTextColor(getColor(R.color.text_dim))
        prepInput.background = rounded(getColor(R.color.surface), dp(14))
        prepInput.setPadding(dp(14), dp(12), dp(14), dp(12))
        prepInput.setText(routine.prep.joinToString("\n"))
        body.addView(prepInput)
        text(body, "Shown in the evening planning the day before this stack runs.", 12f, R.color.text_dim, 6)

        if (!isNew) {
            val del = text(body, "Delete", 15f, R.color.danger, 26)
            del.setPadding(0, dp(26), 0, dp(10))
            del.setOnClickListener {
                AlertDialog.Builder(this).setMessage("Delete \"${routine.name}\"? Tasks it already made stay.")
                    .setPositiveButton("Delete") { _, _ ->
                        Store.routines.get(routine.id)?.let { Store.routines.remove(it) }
                        Store.save()
                        finish()
                    }.setNegativeButton("Cancel", null).show()
            }
        }
        action.visibility = View.VISIBLE
        action.text = "Save"
        action.setOnClickListener { save() }
        renderSetup()
        render()
    }

    private fun save() {
        routine.name = nameInput.text.toString().trim().ifEmpty { "Routine" }
        routine.items.clear()
        routine.items.addAll(items)
        routine.days = days
        routine.anchor = anchor
        routine.anchorTime = anchorTime
        routine.focusRules = focusRules
        routine.prep.clear()
        routine.prep.addAll(prepInput.text.toString().lines().mapNotNull { noteLine(it) })
        routine.touch()
        if (Store.routines.get(routine.id) == null) Store.routines.add(routine)
        Store.save()
        // A stack for today or tomorrow makes its tasks right away.
        if (Stacks.ensure(this)) Reminders.schedule(this)
        finish()
    }

    /** When it starts, which weekdays it runs by itself, and the focus rules during Run. */
    private fun renderSetup() {
        setupBox.removeAllViews()
        label(setupBox, "Starts")
        val start = FlowLayout(this)
        setupBox.addView(start)
        fun c(row: FlowLayout, label: String, on: Boolean, act: () -> Unit) {
            val v = chip(label, on)
            v.setOnClickListener {
                act()
                renderSetup()
                render()
            }
            row.addView(v)
        }
        c(start, "No anchor", anchor.isEmpty()) { anchor = "" }
        c(start, if (anchor == "time" && anchorTime >= 0) "At " + fmtTime(anchorTime) else "At a time", anchor == "time") {
            val from = if (anchorTime >= 0) anchorTime else 8 * 60 + 30
            TimePickerDialog(this, R.style.AppDialog, { _, h, m ->
                anchor = "time"
                anchorTime = h * 60 + m
                renderSetup()
                render()
            }, from / 60, from % 60, true).show()
        }
        val habit = if (anchor.startsWith("habit:")) Store.habits.get(anchor.substringAfter(':')) else null
        if (Store.habits.items.isNotEmpty()) c(start, if (habit != null) "After " + habit.title else "After a habit…", habit != null) {
            val hs = Store.habits.items.sortedBy { it.created }
            AlertDialog.Builder(this).setTitle("After which habit?").setItems(hs.map { it.title }.toTypedArray()) { _, i ->
                anchor = "habit:" + hs[i].id
                renderSetup()
                render()
            }.show()
        }
        val task = if (anchor.startsWith("task:")) anchor.substringAfter(':') else ""
        c(start, if (task.isNotEmpty()) "After $task" else "After a task…", task.isNotEmpty()) {
            val input = EditText(this)
            input.hint = "e.g. Breakfast"
            input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            input.setText(task)
            val box = LinearLayout(this)
            box.setPadding(dp(24), dp(8), dp(24), 0)
            box.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            AlertDialog.Builder(this).setTitle("After which task?").setView(box)
                .setPositiveButton("Set") { _, _ ->
                    val w = input.text.toString().trim().replace(":", " ")
                    anchor = if (w.isEmpty()) "" else "task:$w"
                    renderSetup()
                    render()
                }.setNegativeButton("Cancel", null).show()
        }

        label(setupBox, "Days  ·  its tasks appear by themselves")
        val dayRow = FlowLayout(this)
        setupBox.addView(dayRow)
        val names = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        for (i in 0 until 7) {
            val bit = 1 shl i
            c(dayRow, names[i], days and bit != 0) { days = days xor bit }
        }
        c(dayRow, "Weekdays", days == 31) { days = if (days == 31) 0 else 31 }
        c(dayRow, "Weekend", days == 96) { days = if (days == 96) 0 else 96 }
        text(setupBox, if (days == 0) "No days: apply it by hand from a day's ⋮ menu or the evening planning."
            else "On these days its tasks are made once, the evening before (or the day itself).", 12f, R.color.text_dim, 6)

        label(setupBox, "During Run")
        val rules = FlowLayout(this)
        setupBox.addView(rules)
        c(rules, if (focusRules) "Focus rules: on" else "Focus rules: off", focusRules) { focusRules = !focusRules }
        text(setupBox, "On: app blocking and Do Not Disturb, like a focus session. Off is best when steps need the phone.",
            12f, R.color.text_dim, 6)
    }

    /** The steps as sentences, in order. */
    private fun render() {
        itemsBox.removeAllViews()
        if (items.isEmpty()) {
            text(itemsBox, "No steps yet.", 14f, R.color.text_dim)
            return
        }
        val work = Routine(routine.id)
        work.anchor = anchor
        work.anchorTime = anchorTime
        for ((i, it) in items.withIndex()) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = rippled(rounded(getColor(R.color.surface), dp(14)), getColor(R.color.text_primary))
            row.setPadding(dp(14), dp(10), dp(4), dp(10))
            val words = LinearLayout(this)
            words.orientation = LinearLayout.VERTICAL
            val s = TextView(this)
            s.text = Stacks.sentence(this, work, items, i)
            s.textSize = 15f
            s.setTextColor(getColor(R.color.text_secondary))
            words.addView(s)
            val parts = ArrayList<String>()
            if (it.duration > 0) parts.add(fmtDuration(it.duration))
            if (it.priority == 3) parts.add("High") else if (it.priority == 1) parts.add("Low")
            Store.category(it.categoryId)?.let { c -> parts.add(c.name) }
            Store.habits.get(it.habitId)?.let { h -> parts.add("Chain: " + h.title) }
            if (it.twoMin.isNotBlank()) parts.add("2′: " + it.twoMin)
            if (it.appPkg.isNotEmpty()) parts.add("opens " + it.appName)
            if (it.subtasks.isNotEmpty()) parts.add(plural(it.subtasks.size, "subtask"))
            if (it.reminds.isNotEmpty()) parts.add(plural(it.reminds.size, "reminder"))
            if (parts.isNotEmpty()) text(words, parts.joinToString("  ·  "), 12.5f, R.color.text_dim, 2)
            row.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val handle = TextView(this)
            handle.text = "≡"
            handle.textSize = 22f
            handle.gravity = Gravity.CENTER
            handle.setTextColor(getColor(R.color.text_dim))
            handle.contentDescription = "Drag to reorder"
            row.addView(handle, LinearLayout.LayoutParams(dp(44), dp(44)))
            val item = it
            row.setOnClickListener { editItem(item) }
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(6)
            itemsBox.addView(row, lp)
            dragToReorder(itemsBox, handle, row) { from, to ->
                val moved = items.removeAt(from)
                items.add(to, moved)
                render()
            }
        }
    }

    /** One step: title, pinned time, duration, priority, category, habit, two-minute version, app, subtasks, reminders. */
    private fun editItem(item: RoutineItem?) {
        val work = item?.copy() ?: RoutineItem("")
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(22), dp(8), dp(22), 0)
        val title = EditText(this)
        title.hint = "Step, e.g. Weigh yourself"
        title.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        title.setText(work.title)
        box.addView(title)
        val chips = FlowLayout(this)
        chips.setPadding(0, dp(10), 0, 0)
        box.addView(chips)
        val two = EditText(this)
        two.hint = "Two-minute version (optional), e.g. Read 1 page"
        two.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        two.setText(work.twoMin)
        box.addView(two)
        val subs = EditText(this)
        subs.hint = "Subtasks, one per line"
        subs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        subs.setText(work.subtasks.joinToString("\n"))
        box.addView(subs)
        fun paint() {
            chips.removeAllViews()
            fun c(label: String, on: Boolean, tint: Int = getColor(R.color.accent), act: () -> Unit) {
                val v = chip(label, on, tint)
                v.setOnClickListener {
                    act()
                    paint()
                }
                chips.addView(v)
            }
            fun gap() = chips.addView(View(this), ViewGroup.LayoutParams(dp(2000), dp(1)))
            c(if (work.time >= 0) "Pinned " + fmtTime(work.time) else "Pin a time", work.time >= 0) {
                val start = if (work.time >= 0) work.time else 8 * 60
                TimePickerDialog(this, R.style.AppDialog, { _, h, m ->
                    work.time = h * 60 + m
                    paint()
                }, start / 60, start % 60, true).show()
            }
            if (work.time >= 0) c("No time", false) { work.time = -1 }
            gap()
            for (m in intArrayOf(5, 15, 30, 45, 60, 90)) c(fmtDuration(m), work.duration == m) { work.duration = if (work.duration == m) 0 else m }
            gap()
            c("Low", work.priority == 1) { work.priority = 1 }
            c("Medium", work.priority == 2) { work.priority = 2 }
            c("High", work.priority == 3, getColor(R.color.danger)) { work.priority = 3 }
            gap()
            for (cat in Store.categories) c(cat.name, work.categoryId == cat.id, Look.tone(cat.color)) {
                work.categoryId = if (work.categoryId == cat.id) "" else cat.id
            }
            val habits = Store.habits.items.sortedBy { it.created }
            if (habits.isNotEmpty()) {
                gap()
                for (h in habits) c("🔥 " + h.title, work.habitId == h.id, Look.tone(h.color)) {
                    work.habitId = if (work.habitId == h.id) "" else h.id
                }
            }
            gap()
            if (work.appPkg.isEmpty()) c("Open an app…", false) {
                val list = Stacks.apps(this)
                AlertDialog.Builder(this).setTitle("Open which app when this step starts?")
                    .setItems(list.map { it.second }.toTypedArray()) { _, i ->
                        work.appPkg = list[i].first
                        work.appName = list[i].second
                        paint()
                    }.show()
            } else {
                c("Opens " + work.appName, true) {}
                c("No app", false) {
                    work.appPkg = ""
                    work.appName = ""
                }
            }
            if (work.time >= 0) {
                gap()
                c("No reminder", work.reminds.isEmpty()) { work.reminds.clear() }
                for (m in intArrayOf(0, 10, 30, 60)) c(if (m == 0) "Remind at the time" else "$m min before", m in work.reminds) {
                    if (!work.reminds.remove(m)) work.reminds.add(m)
                }
            }
        }
        paint()
        val b = AlertDialog.Builder(this).setTitle(if (item == null) "Add a step" else "Step")
            .setView(android.widget.ScrollView(this).also { it.addView(box) })
            .setPositiveButton("Save") { _, _ ->
                work.title = title.text.toString().trim()
                if (work.title.isEmpty()) return@setPositiveButton
                work.twoMin = two.text.toString().trim()
                work.subtasks.clear()
                work.subtasks.addAll(subs.text.toString().lines().mapNotNull { noteLine(it) })
                val i = items.indexOfFirst { it.id == work.id }
                if (i < 0) items.add(work) else items[i] = work
                render()
            }
            .setNegativeButton("Cancel", null)
        if (item != null) b.setNeutralButton("Remove") { _, _ ->
            items.removeAll { it.id == item.id }
            render()
        }
        b.show()
    }
}
