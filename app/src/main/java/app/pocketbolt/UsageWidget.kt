package app.pocketbolt

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import app.pocketbolt.engine.Limits
import app.pocketbolt.engine.Say

/** What is left of each plan, on the home screen. As much of it as there is room for. */
class UsageWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, m: AppWidgetManager, ids: IntArray) = ctx.appState.usage.run { show(); schedule() }

    override fun onAppWidgetOptionsChanged(ctx: Context, m: AppWidgetManager, id: Int, o: Bundle) = ctx.appState.usage.show()

    override fun onDisabled(ctx: Context) = ctx.appState.usage.schedule()

    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action != REFRESH) return super.onReceive(ctx, i)
        UsageJob.now(ctx)
        update(ctx, ctx.appState.usage, asking = true)
    }

    /** [left] is null for a heading. */
    internal data class Row(val label: String, val left: Double?, val detail: String = "", /** Which of the windows, where it stands beside a name. */ val tag: String = "")

    /** [model]: decides which limits count where there is no room for all. */
    internal data class Plan(val name: String, val limits: Limits?, val model: String = "")

    companion object {
        private const val REFRESH = "app.pocketbolt.USAGE_REFRESH"
        private const val ROW_DP = 23
        private const val AROUND_DP = 58

        private fun ids(ctx: Context) = AppWidgetManager.getInstance(ctx)?.getAppWidgetIds(ComponentName(ctx, UsageWidget::class.java)) ?: IntArray(0)

        fun placed(ctx: Context) = ids(ctx).isNotEmpty()

        fun canPin(ctx: Context) = AppWidgetManager.getInstance(ctx)?.isRequestPinAppWidgetSupported == true

        fun pin(ctx: Context) = AppWidgetManager.getInstance(ctx)?.requestPinAppWidget(ComponentName(ctx, UsageWidget::class.java), null, null)

        /**
         * Every limit under its agent's name, if there is room for [room] rows; else each agent's 5 hours and
         * week; else one row for each agent, of whatever it has least of.
         */
        internal fun rows(agents: List<Plan>, room: Int, now: Long): List<Row> {
            val known = agents.mapNotNull { p -> p.limits?.takeIf { it.all.isNotEmpty() }?.let { Triple(p.name, it, p.model) } }
            val all = known.flatMap { (n, l) -> listOf(Row(n, null, l.plan)) + l.all.map { Row(Say.tag(it), it.left(now), Say.at(it.resets, now)) } }
            if (all.size <= room) return all
            val some = known.flatMap { (n, l, m) -> l.windows(now, m).mapIndexed { i, x -> Row(if (i == 0) n else "", x.left(now), Say.at(x.resets, now), x.short) } }
            if (some.size <= room) return some
            return known.map { (n, l, m) -> l.tightest(now, m)!!.let { Row(n, it.left(now), Say.at(it.resets, now), it.short) } }.take(room.coerceAtLeast(1))
        }

        fun update(ctx: Context, usage: Usage, asking: Boolean = usage.agents.any { it.asking }) {
            val m = AppWidgetManager.getInstance(ctx) ?: return
            for (id in ids(ctx)) {
                val o = m.getAppWidgetOptions(id)
                // Portrait, which is how phones are held: the least width and the most height.
                val high = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110).takeIf { it > 0 } ?: 110
                val wide = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250).takeIf { it > 0 } ?: 250
                m.updateAppWidget(id, draw(ctx, usage, high, wide, asking))
            }
        }

        private fun draw(ctx: Context, usage: Usage, high: Int, wide: Int, asking: Boolean): RemoteViews {
            val now = System.currentTimeMillis()
            val v = RemoteViews(ctx.packageName, R.layout.usage_widget)
            val agents = usage.agents
            val rows = rows(agents.map { Plan(it.spec.label, it.limits, it.usualModel) }, (high - AROUND_DP) / ROW_DP, now)
            v.setTextViewText(R.id.asked, if (asking) "Asking" else agents.mapNotNull { it.limits?.at }.maxOrNull()?.let { Say.at(it, now) }.orEmpty())
            v.removeAllViews(R.id.rows)
            for (r in rows) v.addView(R.id.rows, row(ctx, r, wide))
            v.setViewVisibility(R.id.none, if (rows.isEmpty()) View.VISIBLE else View.GONE)
            v.setOnClickPendingIntent(R.id.widget, Notify.open(ctx, Notify.USAGE))
            v.setOnClickPendingIntent(
                R.id.refresh,
                PendingIntent.getBroadcast(ctx, 0, Intent(ctx, UsageWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_IMMUTABLE),
            )
            return v
        }

        private fun row(ctx: Context, r: Row, wide: Int): RemoteViews {
            if (r.left == null) return RemoteViews(ctx.packageName, R.layout.usage_head).apply {
                setTextViewText(R.id.label, r.label)
                setTextViewText(R.id.detail, r.detail)
            }
            val v = RemoteViews(ctx.packageName, R.layout.usage_row)
            val level = Say.level(r.left)
            v.setTextViewText(R.id.label, r.label)
            v.setTextViewText(R.id.tag, r.tag)
            v.setViewVisibility(R.id.tag, if (r.tag.isEmpty()) View.GONE else View.VISIBLE)
            v.setTextViewText(R.id.percent, Say.percent(r.left))
            v.setTextViewText(R.id.detail, r.detail)
            v.setViewVisibility(R.id.detail, if (wide < 220) View.GONE else View.VISIBLE)
            for ((bar, levels) in listOf(R.id.good to 0..0, R.id.low to 1..1, R.id.out to 2..3)) {
                v.setViewVisibility(bar, if (level in levels) View.VISIBLE else View.GONE)
                v.setProgressBar(bar, 100, (r.left * 100).toInt(), false)
            }
            return v
        }
    }
}
