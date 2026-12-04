package com.alp.summit

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import java.time.LocalDate
import java.time.ZoneId

/**
 * Now/Next: a silent notification that stays while a timed task is running now or starts within
 * 2 hours. "Now: Study ECON · ends 15:30" with a countdown, and "Next: Gym at 16:00".
 * It is brought up to date by Reminders.schedule (so after every change) and by its own alarm at
 * the next boundary (a task starting or ending). During focus or Run mode only the focus
 * notification shows; it gets the "Next:" line instead (see Focus.notification).
 */
object NowNext {
    private const val CH = "now_next"
    private const val NID = 81
    const val ACTION_UPDATE = "com.alp.summit.action.NOWNEXT"
    const val ACTION_TICK = "com.alp.summit.action.NOWNEXT_TICK"
    const val ACTION_FOCUS = "com.alp.summit.action.NOWNEXT_FOCUS"
    private const val AHEAD = 120   // minutes: shows when the next task starts within 2 hours

    fun on(ctx: Context): Boolean = prefs(ctx).getBoolean("nowNext", true)

    private fun end(t: Task): Int = t.time + (if (t.duration > 0) t.duration else 30)

    private fun timed(today: LocalDate): List<Task> =
        Store.on(today).filter { it.time >= 0 && !it.isDone(today) }.sortedBy { it.time }

    /** The task running now (latest start that has not ended) and the next one that starts later. */
    fun pick(today: LocalDate, now: Int): Pair<Task?, Task?> {
        val list = timed(today)
        val current = list.lastOrNull { it.time <= now && end(it) > now }
        val next = list.firstOrNull { it.time > now && it !== current }
        return current to next
    }

    /** "Next: Gym at 16:00" for the focus notification, or null when nothing comes within 2 hours. */
    fun nextLine(ctx: Context, except: Task?): String? {
        if (!on(ctx)) return null
        val today = LocalDate.now()
        val now = nowMinutes()
        val next = timed(today).firstOrNull { it.time > now && it !== except } ?: return null
        if (next.time - now > AHEAD) return null
        return "Next: " + next.title + " at " + fmtTime(next.time)
    }

    private fun millis(d: LocalDate, minutes: Int): Long =
        d.atStartOfDay(ZoneId.systemDefault()).plusMinutes(minutes.toLong()).toInstant().toEpochMilli()

    /** Shows, updates or removes the notification and sets the alarm for the next change. */
    fun update(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val am = ctx.getSystemService(AlarmManager::class.java)
        val wake = PendingIntent.getBroadcast(
            ctx, 81, Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_UPDATE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (!on(ctx)) {
            nm.cancel(NID)
            am?.cancel(wake)
            return
        }
        val today = LocalDate.now()
        val now = nowMinutes()
        val (current, next) = pick(today, now)
        val soon = next != null && next.time - now <= AHEAD

        // The next moment something changes: the current task ends, the next starts or comes within 2 hours.
        val bounds = ArrayList<Int>()
        current?.let { bounds.add(end(it)) }
        for (t in timed(today)) {
            if (t.time > now) bounds.add(t.time)
            if (t.time - AHEAD > now) bounds.add(t.time - AHEAD)
            if (end(t) > now) bounds.add(end(t))
        }
        val at = bounds.filter { it > now }.minOrNull()?.let { millis(today, it) }
            ?: millis(today.plusDays(1), 1)   // after midnight: the new day's tasks
        am?.let { setAlarm(it, at, wake) }

        if ((current == null && !soon) || Focus.active(ctx) || !Reminders.canNotify(ctx)) {
            nm.cancel(NID)
            return
        }
        nm.createNotificationChannel(NotificationChannel(CH, "Now / Next", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
        })
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(
            ctx, 82, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags
        )
        val b = Notification.Builder(ctx, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(ctx.getColor(R.color.accent))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
        val nextText = if (next != null && soon) "Next: " + next.title + " at " + fmtTime(next.time) else null
        val main = current ?: next!!
        if (current != null) {
            b.setContentTitle("Now: " + current.title + " · ends " + fmtTime(end(current) % (24 * 60)))
                .setWhen(millis(today, end(current)))
            b.setContentText(nextText ?: "Nothing else within 2 hours")
        } else {
            b.setContentTitle(nextText!!).setWhen(millis(today, next!!.time))
                .setContentText("Starts in")
        }
        fun act(code: Int, action: String, label: String) = b.addAction(
            Notification.Action.Builder(
                Icon.createWithResource(ctx, R.drawable.ic_stat), label,
                PendingIntent.getBroadcast(
                    ctx, code, Intent(ctx, AlarmReceiver::class.java).setAction(action).putExtra("task", main.id), flags
                )
            ).build()
        )
        if (current != null) act(83, ACTION_TICK, "Tick")
        act(84, ACTION_FOCUS, "Start focus")
        if (DayLoad.late(ctx, today)) {
            b.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(ctx, R.drawable.ic_stat), "Reflow",
                    PendingIntent.getActivity(
                        ctx, 85, Intent(ctx, MainActivity::class.java).putExtra("reflow", true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags
                    )
                ).build()
            )
        }
        nm.notify(NID, b.build())
    }

    /** The Tick and Start focus buttons. */
    fun handle(ctx: Context, intent: Intent) {
        Store.load(ctx)
        val t = Store.task(intent.getStringExtra("task"))
        val today = LocalDate.now()
        if (t != null && intent.action == ACTION_TICK) {
            Store.setDone(t, today, true)
            Store.save()
            Reminders.taskTicked(ctx, t, today)
            Stacks.tickedOutside(ctx, t)
            TodayWidget.refresh(ctx)
        } else if (t != null && intent.action == ACTION_FOCUS) {
            Focus.start(ctx, t, today, if (t.duration > 0) t.duration else 0, false)
        }
        Reminders.schedule(ctx)
    }

    private fun setAlarm(am: AlarmManager, at: Long, pi: PendingIntent) {
        try {
            if (android.os.Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
        } catch (e: Exception) {
            am.set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }
}
