package com.alp.summit

import android.app.Activity
import android.content.Context
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.util.Calendar
import java.util.UUID

/** Create a task or change one. Nothing is stored until Save is tapped. */
class EditTaskActivity : Activity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(Look.wrap(newBase))
    }

    private var task: Task? = null
    private var occurrence: LocalDate? = null   // the day the task was opened from
    private val today: LocalDate = LocalDate.now()

    // Working copy of the fields.
    private var date: LocalDate? = null
    private var time = -1
    private val reminds = java.util.TreeSet<Int>()   // minutes before; empty = no reminder
    private var mask = 0
    private var rule = ""        // see Task.repeatRule
    private var duration = 0
    private var priority = 2
    private var category = ""
    private var habit = ""
    private var course = ""
    private var peak = false     // the Peak of its day
    private var fixed = false    // Reflow never moves it
    private var startDate: LocalDate? = null   // the task's date when the form opened
    private val subs = ArrayList<Subtask>()

    private lateinit var titleInput: EditText
    private lateinit var notesInput: EditText
    private lateinit var subInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sheetMotion()
        Store.load(this)
        setContentView(R.layout.activity_edit)
        fitSystem(findViewById(R.id.root))
        centerColumn(findViewById(R.id.root), findViewById(R.id.edit_body))
        titleInput = findViewById(R.id.edit_title)
        notesInput = findViewById(R.id.edit_notes)
        subInput = findViewById(R.id.sub_input)

        val day = intent.getStringExtra("date")?.let { LocalDate.parse(it) }
        val t = Store.task(intent.getStringExtra("id"))
        task = t
        if (t != null) {
            occurrence = day
            date = t.date
            time = t.time
            reminds.addAll(t.reminders())
            mask = t.repeatMask
            rule = t.repeatRule
            duration = t.duration
            priority = t.priority
            category = t.categoryId
            habit = t.habitId
            course = t.courseId.ifEmpty { Store.courseOf(t)?.id ?: "" }
            peak = Days.isPeak(t, day ?: t.date)
            startDate = t.date
            fixed = t.fixed
            for (s in t.subtasks) subs.add(Subtask(s.id, s.title))
            titleInput.setText(t.title)
            notesInput.setText(t.notes)
        } else {
            date = day
            time = intent.getIntExtra("time", -1)
            reminds.add(0)   // a new task reminds at its time, as before
            category = intent.getStringExtra("category") ?: ""
            course = intent.getStringExtra("course") ?: ""
            titleInput.setText(intent.getStringExtra("title") ?: "")
            titleInput.setSelection(titleInput.text.length)
            titleInput.requestFocus()
            // A brand-new task starts with the keyboard open on the title.
            if (titleInput.text.isEmpty()) {
                window.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                )
            }
        }

        findViewById<TextView>(R.id.edit_heading).text = if (t == null) "New task" else "Edit task"
        findViewById<View>(R.id.edit_close).setOnClickListener { finish() }
        findViewById<View>(R.id.edit_save).setOnClickListener { save() }
        findViewById<View>(R.id.sub_add).setOnClickListener { addSubtask() }
        subInput.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                addSubtask()
                true
            } else false
        }
        val delete = findViewById<View>(R.id.edit_delete)
        if (t != null) {
            delete.visibility = View.VISIBLE
            delete.setOnClickListener { delete(t) }
        }
        render()
    }

    // ---------- Choices ----------

    private fun render() {
        val repeats = mask != 0 && date != null
        findViewById<TextView>(R.id.label_when).text = if (repeats) "Starts" else "When"

        val whenRow = findViewById<FlowLayout>(R.id.when_chips)
        whenRow.removeAllViews()
        val tomorrow = today.plusDays(1)
        val other = date != null && date != today && date != tomorrow
        add(whenRow, "Today", date == today) { date = today }
        add(whenRow, "Tomorrow", date == tomorrow) { date = tomorrow }
        val picked = date
        val pick = chip(if (other && picked != null) shortDay(picked) else "Pick a date", other)
        pick.setOnClickListener { pickDate() }
        whenRow.addView(pick)
        add(whenRow, "Someday", date == null) { date = null }

        val timeRow = findViewById<FlowLayout>(R.id.time_chips)
        timeRow.removeAllViews()
        val timeChip = chip(if (time >= 0) fmtTime(time) else "Add a time", time >= 0)
        timeChip.setOnClickListener { pickTime() }
        timeRow.addView(timeChip)
        if (time >= 0) add(timeRow, "No time", false) { time = -1 }
        if (time >= 0) add(timeRow, "📌 Fixed time", fixed) { fixed = !fixed }

        val remindRow = findViewById<FlowLayout>(R.id.remind_chips)
        remindRow.removeAllViews()
        val showRemind = time >= 0 && date != null
        findViewById<View>(R.id.label_remind).visibility = if (showRemind) View.VISIBLE else View.GONE
        remindRow.visibility = if (showRemind) View.VISIBLE else View.GONE
        // Several can be on at once; "Custom" adds any amount before.
        add(remindRow, "Off", reminds.isEmpty()) { reminds.clear() }
        val remindPresets = listOf(0, 10, 30, 60, 24 * 60)
        for (m in (remindPresets + reminds).distinct().sorted()) {
            add(remindRow, if (m == 0) "At the time" else beforeLabel(m) + " before", m in reminds) {
                if (!reminds.remove(m)) reminds.add(m)
            }
        }
        val customRemind = chip("+ Custom", false)
        customRemind.setOnClickListener { customReminder() }
        remindRow.addView(customRemind)

        val repeatRow = findViewById<FlowLayout>(R.id.repeat_chips)
        repeatRow.removeAllViews()
        val showRepeat = date != null
        findViewById<View>(R.id.label_repeat).visibility = if (showRepeat) View.VISIBLE else View.GONE
        repeatRow.visibility = if (showRepeat) View.VISIBLE else View.GONE
        repeatChips(repeatRow)

        val durationRow = findViewById<FlowLayout>(R.id.duration_chips)
        durationRow.removeAllViews()
        val presets = intArrayOf(15, 30, 45, 60, 90, 120)
        for (m in presets) {
            add(durationRow, fmtDuration(m), duration == m) { duration = if (duration == m) 0 else m }
        }
        // Any other length: a chip that opens an hours-and-minutes picker.
        val custom = duration > 0 && duration !in presets
        val customChip = chip(if (custom) fmtDuration(duration) else "Custom", custom)
        customChip.setOnClickListener { pickDuration() }
        durationRow.addView(customChip)
        findViewById<TextView>(R.id.label_duration).text =
            if (time >= 0 && duration > 0) "Estimated duration  ·  ends " + fmtTime((time + duration) % (24 * 60))
            else "Estimated duration"

        val priorityRow = findViewById<FlowLayout>(R.id.priority_chips)
        priorityRow.removeAllViews()
        add(priorityRow, "Low", priority == 1) { priority = 1 }
        add(priorityRow, "Medium", priority == 2) { priority = 2 }
        add(priorityRow, "High", priority == 3, getColor(R.color.danger)) { priority = 3 }
        if (date != null) add(priorityRow, if (date == today) "⛰ Today's Peak" else "⛰ The day's Peak", peak) { peak = !peak }

        val categoryRow = findViewById<FlowLayout>(R.id.category_chips)
        categoryRow.removeAllViews()
        for (c in Store.categories) {
            add(categoryRow, c.name, category == c.id, Look.tone(c.color)) { category = if (category == c.id) "" else c.id }
        }

        // The course this task is for: its focus time counts as study time for the course.
        val courseRow = findViewById<FlowLayout>(R.id.course_chips)
        courseRow.removeAllViews()
        val courses = Courses.active()
        findViewById<View>(R.id.label_course).visibility = if (courses.isEmpty()) View.GONE else View.VISIBLE
        if (courses.isNotEmpty()) {
            add(courseRow, "None", course.isEmpty()) { course = "" }
            for (c in courses) add(courseRow, c.code, course == c.id, Look.tone(c.color)) { course = if (course == c.id) "" else c.id }
        }

        // Connect the task to a habit (only when there are habits).
        val habitRow = findViewById<FlowLayout>(R.id.habit_chips)
        habitRow.removeAllViews()
        val habits = Store.habits.items.sortedBy { it.created }
        findViewById<View>(R.id.label_habit).visibility = if (habits.isEmpty()) View.GONE else View.VISIBLE
        if (habits.isNotEmpty()) {
            add(habitRow, "None", habit.isEmpty()) { habit = "" }
            for (h in habits) add(habitRow, h.title, habit == h.id, Look.tone(h.color)) { habit = if (habit == h.id) "" else h.id }
        }

        val subList = findViewById<LinearLayout>(R.id.sub_list)
        subList.removeAllViews()
        for (s in subs) {
            val line = LinearLayout(this)
            line.orientation = LinearLayout.HORIZONTAL
            line.gravity = Gravity.CENTER_VERTICAL
            // Tap the text to change it right here.
            val name = EditText(this)
            name.setText(s.title)
            name.textSize = 15f
            name.background = null
            name.setPadding(0, dp(8), 0, dp(8))
            name.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            name.imeOptions = EditorInfo.IME_ACTION_DONE
            name.setTextColor(getColor(R.color.text_primary))
            name.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(t: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) {
                    val v = e?.toString()?.trim() ?: ""
                    if (v.isNotEmpty()) s.title = v
                }
            })
            line.addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val remove = ImageButton(this)
            remove.setImageResource(R.drawable.ic_close)
            remove.setColorFilter(getColor(R.color.text_dim))
            remove.background = null
            remove.contentDescription = "Remove subtask"
            remove.setOnClickListener {
                subs.remove(s)
                render()
            }
            line.addView(remove, LinearLayout.LayoutParams(dp(44), dp(44)))
            subList.addView(line)
        }
    }

    /**
     * The repeat choices: how (weekdays, every N days, every N weeks, a monthly date, a monthly
     * weekday), then the details of that choice.
     */
    private fun repeatChips(row: FlowLayout) {
        val letters = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        val start = date ?: today
        val kind = if (mask == 0) "off" else rule.substringBefore(':').ifEmpty { "weekly" }
        val parts = rule.split(':')
        val n = parts.getOrNull(1)?.toIntOrNull() ?: 2
        add(row, "No repeat", kind == "off") { mask = 0; rule = "" }
        add(row, "Weekly", kind == "weekly") { mask = 1 shl (start.dayOfWeek.value - 1); rule = "" }
        add(row, "Every N days", kind == "d") { mask = 127; rule = "d:2" }
        add(row, "Every N weeks", kind == "w") { mask = 1 shl (start.dayOfWeek.value - 1); rule = "w:2" }
        add(row, "Monthly on a date", kind == "md") { mask = 127; rule = "md:" + start.dayOfMonth }
        add(row, "Monthly on a weekday", kind == "mw") {
            mask = 127
            val nth = if (start.plusWeeks(1).month != start.month) -1 else (start.dayOfMonth - 1) / 7 + 1
            rule = "mw:$nth:" + start.dayOfWeek.value
        }
        // A thin divider, then the details.
        val gap = View(this)
        row.addView(gap, ViewGroup.LayoutParams(dp(2000), dp(1)))
        fun stepper(prefix: String, value: Int, min: Int, max: Int, set: (Int) -> Unit) {
            add(row, "−", false) { set((value - 1).coerceAtLeast(min)) }
            val mid = chip("$prefix $value", true)
            row.addView(mid)
            add(row, "+", false) { set((value + 1).coerceAtMost(max)) }
        }
        when (kind) {
            "weekly" -> {
                for (i in 0 until 7) {
                    val bit = 1 shl i
                    add(row, letters[i], mask and bit != 0) { if (mask xor bit != 0) mask = mask xor bit }
                }
                add(row, "Every day", mask == 127) { mask = 127 }
                add(row, "Weekdays", mask == 31) { mask = 31 }
            }
            "d" -> stepper("Every", n, 2, 365) { rule = "d:$it" }
            "w" -> {
                stepper("Every", n, 2, 52) { rule = "w:$it" }
                for (i in 0 until 7) {
                    val bit = 1 shl i
                    add(row, letters[i], mask and bit != 0) { if (mask xor bit != 0) mask = mask xor bit }
                }
            }
            "md" -> {
                val dom = parts.getOrNull(1)?.toIntOrNull() ?: start.dayOfMonth
                stepper("On the", dom, 1, 31) { rule = "md:$it" }
            }
            "mw" -> {
                val nth = parts.getOrNull(1)?.toIntOrNull() ?: 1
                val dow = parts.getOrNull(2)?.toIntOrNull() ?: start.dayOfWeek.value
                for ((label, v) in listOf("1st" to 1, "2nd" to 2, "3rd" to 3, "4th" to 4, "Last" to -1)) {
                    add(row, label, nth == v) { rule = "mw:$v:$dow" }
                }
                for (i in 0 until 7) add(row, letters[i], dow == i + 1) { rule = "mw:$nth:" + (i + 1) }
            }
        }
        if (kind != "off") {
            val words = TextView(this)
            words.text = ruleText(rule, mask, start) + (if (kind == "md") "  (the last day in shorter months)" else "")
            words.textSize = 13f
            words.setTextColor(getColor(R.color.text_secondary))
            row.addView(words, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun add(row: FlowLayout, label: String, on: Boolean, tint: Int = getColor(R.color.accent), action: () -> Unit) {
        val c = chip(label, on, tint)
        c.setOnClickListener {
            action()
            render()
        }
        row.addView(c)
    }

    private fun pickDate() {
        val start = date ?: today
        val dialog = DatePickerDialog(this, R.style.AppDialog, { _, y, m, d ->
            date = LocalDate.of(y, m + 1, d)
            render()
        }, start.year, start.monthValue - 1, start.dayOfMonth)
        dialog.datePicker.firstDayOfWeek = Calendar.MONDAY
        dialog.show()
    }

    private fun pickTime() {
        val start = if (time >= 0) time else 9 * 60
        TimePickerDialog(this, R.style.AppDialog, { _, h, m ->
            time = h * 60 + m
            render()
        }, start / 60, start % 60, true).show()
    }

    /** How long the task takes, as hours and minutes. */
    private fun pickDuration() {
        val hours = NumberPicker(this)
        hours.minValue = 0
        hours.maxValue = 12
        hours.value = (duration / 60).coerceAtMost(12)
        val minutes = NumberPicker(this)
        minutes.minValue = 0
        minutes.maxValue = 11
        minutes.displayedValues = Array(12) { String.format(java.util.Locale.ENGLISH, "%02d", it * 5) }
        minutes.value = (duration % 60) / 5
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER
        row.setPadding(0, dp(8), 0, 0)
        fun unit(s: String): TextView {
            val tv = TextView(this)
            tv.text = s
            tv.textSize = 16f
            tv.setTextColor(getColor(R.color.text_secondary))
            tv.setPadding(dp(8), 0, dp(20), 0)
            return tv
        }
        row.addView(hours)
        row.addView(unit("h"))
        row.addView(minutes)
        row.addView(unit("min"))
        AlertDialog.Builder(this)
            .setTitle("How long does it take?")
            .setView(row)
            .setPositiveButton("Set") { _, _ ->
                duration = hours.value * 60 + minutes.value * 5
                render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun addSubtask() {
        val text = subInput.text.toString().trim()
        if (text.isEmpty()) return
        subs.add(Subtask(UUID.randomUUID().toString(), text))
        subInput.setText("")
        render()
    }

    /** A reminder at any amount before: a number and minutes, hours or days. */
    private fun customReminder() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(24), dp(8), dp(24), 0)
        val number = EditText(this)
        number.hint = "How many"
        number.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        number.setText("45")
        number.setSelection(number.text.length)
        box.addView(number)
        val units = FlowLayout(this)
        units.setPadding(0, dp(12), 0, 0)
        box.addView(units)
        var unit = 1
        fun paint() {
            units.removeAllViews()
            for ((label, factor) in listOf("minutes" to 1, "hours" to 60, "days" to 24 * 60)) {
                val c = chip("$label before", unit == factor)
                c.setOnClickListener {
                    unit = factor
                    paint()
                }
                units.addView(c)
            }
        }
        paint()
        AlertDialog.Builder(this)
            .setTitle("Custom reminder")
            .setView(box)
            .setPositiveButton("Add") { _, _ ->
                val n = number.text.toString().toIntOrNull() ?: return@setPositiveButton
                val m = n * unit
                if (m in 0..(14 * 24 * 60)) {
                    reminds.add(m)
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Save and delete ----------

    private fun save() {
        val title = titleInput.text.toString().trim()
        if (title.isEmpty()) {
            Toast.makeText(this, "Give the task a title first", Toast.LENGTH_SHORT).show()
            titleInput.requestFocus()
            return
        }
        addSubtask()   // keep a subtask that was typed but not added yet
        val t = task ?: Task().also { Store.tasks.add(it) }
        t.title = title
        t.notes = notesInput.text.toString().trim()
        t.date = date
        t.time = time
        t.remind = reminds.firstOrNull() ?: -1
        t.moreReminds.clear()
        t.moreReminds.addAll(reminds.drop(1))
        t.repeatMask = if (date == null) 0 else mask
        t.repeatRule = if (date == null || mask == 0) "" else rule
        if (!t.repeating) t.endDate = null
        t.duration = duration
        t.priority = priority
        t.categoryId = category
        t.habitId = habit
        t.courseId = course
        t.fixed = fixed && time >= 0
        t.subtasks.clear()
        t.subtasks.addAll(subs)
        // The Peak of the day it is on (for a repeating task: the day it was opened from).
        val peakDay = if (t.repeating) occurrence ?: date else date
        val oldDay = occurrence ?: startDate
        if (oldDay != null && oldDay != peakDay && Days.isPeak(t, oldDay)) Days.setPeak(oldDay, null)
        if (peakDay != null) {
            if (peak) Days.setPeak(peakDay, t) else if (Days.info(peakDay)?.peak == t.id) Days.setPeak(peakDay, null)
        }
        val ids = subs.map { it.id }
        t.subDone.retainAll { key -> ids.any { key.endsWith("|$it") } }
        t.updated = System.currentTimeMillis()
        Store.save()
        Reminders.schedule(this)
        finish()
    }

    private fun delete(t: Task) {
        val day = occurrence
        if (t.repeating && day != null) {
            val options = arrayOf("Only " + relDayInline(day, today), "This day and all later ones", "Every day it repeats")
            AlertDialog.Builder(this)
                .setTitle("Delete repeating task")
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> t.skipDates.add(day.toString())
                        1 -> {
                            val start = t.date
                            if (start != null && !day.isAfter(start)) Store.tasks.remove(t)
                            else t.endDate = day.minusDays(1)
                        }
                        else -> Store.tasks.remove(t)
                    }
                    t.updated = System.currentTimeMillis()
                    done()
                }
                .setNegativeButton("Cancel", null)
                .show()
        } else {
            AlertDialog.Builder(this)
                .setMessage("Delete this task?")
                .setPositiveButton("Delete") { _, _ ->
                    Store.tasks.remove(t)
                    done()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun done() {
        Store.save()
        Reminders.schedule(this)
        finish()
    }

    /** Esc on a keyboard goes back to the main screen. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) finish()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
