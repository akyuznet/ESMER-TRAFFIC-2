package com.rfsentinel.app.ui

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.rfsentinel.app.util.Prefs
import java.lang.ref.WeakReference

/**
 * The centre alert box: a big coloured box in the middle of the screen for a few seconds ([Prefs.centerAlertSeconds]),
 * on top of the notification, banner and voice. Shown only while the app itself is on screen (it is drawn in the
 * app's own window, so it needs no "display over other apps" permission). The newest alert replaces the one showing.
 * The distance to the camera / report counts down live; the loud close warning flashes and edges the screen in red.
 * Taps go through to the map, except on the box itself, which closes it.
 */
object CenterAlert : Application.ActivityLifecycleCallbacks {

    /** What the box is about; each has its own colour ([Prefs.centerAlertColor]). */
    enum class Kind(val key: String, val label: String, val defaultColor: Int) {
        CAMERA("camera", "Speed & red-light cameras", CENTER_ALERT_COLORS[0].second),
        POLICE("police", "Waze police & mobile cameras", CENTER_ALERT_COLORS[4].second),
        WAZE("waze", "Other Waze reports", CENTER_ALERT_COLORS[5].second),
        OVERSPEED("overspeed", "Over the speed limit", CENTER_ALERT_COLORS[1].second),
        SCHOOL("school", "School zones", CENTER_ALERT_COLORS[2].second),
        URGENT("urgent", "Loud \"Slow down!\" warning", CENTER_ALERT_COLORS[0].second)
    }

    data class Alert(
        val kind: Kind, val title: String, val detail: String?,
        /** Where it is: the box counts the distance down. Null: no distance (over the speed limit, inside a zone). */
        val lat: Double?, val lon: Double?,
        /** Over the speed limit: the box shows your speed live against this limit. */
        val limitKmh: Int? = null,
        val until: Long
    )

    private val main = Handler(Looper.getMainLooper())
    private var activity: WeakReference<Activity>? = null
    private var shown: View? = null
    private var shownIn: WeakReference<Activity>? = null
    private var alert: Alert? = null
    @Volatile private var here: android.location.Location? = null

    fun install(app: Application) = app.registerActivityLifecycleCallbacks(this)

    /** Your latest position (and speed), for the live distance. */
    fun onFix(loc: android.location.Location) { here = loc }

    /** Shows the box (any thread); nothing when it's turned off in Settings. */
    fun show(context: android.content.Context, kind: Kind, title: String, detail: String? = null,
             lat: Double? = null, lon: Double? = null, limitKmh: Int? = null) {
        if (!Prefs.centerAlert(context)) return
        val until = System.currentTimeMillis() + Prefs.centerAlertSeconds(context) * 1000L
        main.post {
            alert = Alert(kind, title, detail, lat, lon, limitKmh, until)
            detach()
            attach()
        }
    }

    fun dismiss() = main.post { alert = null; detach() }

    // ---- drawing --------------------------------------------------------------------------------

    private var titleView: TextView? = null
    private var distView: TextView? = null
    private var box: LinearLayout? = null
    private var edge: View? = null
    private var flash = false

    private val tick = object : Runnable {
        override fun run() {
            val a = alert ?: return
            if (System.currentTimeMillis() >= a.until) { alert = null; detach(); return }
            update(a)
            main.postDelayed(this, if (a.kind == Kind.URGENT) 350L else 500L)
        }
    }

    private fun attach() {
        val a = alert ?: return
        val act = activity?.get() ?: return
        if (act.isFinishing || act.isDestroyed) return
        val root = act.findViewById<FrameLayout>(android.R.id.content) ?: return
        val ctx = act
        val dm = ctx.resources.displayMetrics
        fun dp(v: Float) = (v * dm.density).toInt()
        val scale = Prefs.centerAlertTextPct(ctx) / 100f
        val color = Prefs.centerAlertColor(ctx, a.kind)
        val ink = inkOn(color)
        val layer = FrameLayout(ctx)
        if (a.kind == Kind.URGENT) {
            // Stronger: a red edge round the whole screen, pulsing with the box. Touches pass through it.
            edge = View(ctx).apply {
                background = GradientDrawable().apply { setColor(Color.TRANSPARENT); setStroke(dp(14f), 0xFFE00000.toInt()) }
                isClickable = false; isFocusable = false
            }
            layer.addView(edge, FrameLayout.LayoutParams(-1, -1))
        }
        val b = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            Prefs.centerAlertHeightPct(ctx).takeIf { it > 0 }?.let { minimumHeight = dm.heightPixels * it / 100 }
            setPadding(dp(22f), dp(18f), dp(22f), dp(18f))
            background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(color); setStroke(dp(3f), (ink and 0x00FFFFFF) or 0x66000000) }
            elevation = dp(12f).toFloat()
            isClickable = true
            setOnClickListener { alert = null; detach() }
            contentDescription = a.title
        }
        val t = TextView(ctx).apply {
            text = a.title
            setTextColor(ink); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f * scale)
        }
        b.addView(t)
        val d = TextView(ctx).apply {
            setTextColor(ink); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f * scale)
            visibility = View.GONE
        }
        b.addView(d)
        a.detail?.takeIf { it.isNotBlank() }?.let {
            b.addView(TextView(ctx).apply {
                text = it
                setTextColor(ink); gravity = Gravity.CENTER; alpha = 0.92f
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f * scale)
            })
        }
        val width = dm.widthPixels * Prefs.centerAlertWidthPct(ctx) / 100
        layer.addView(b, FrameLayout.LayoutParams(width, -2, Gravity.CENTER))
        // The layer itself takes no touches: only the box does.
        root.addView(layer, FrameLayout.LayoutParams(-1, -1))
        shown = layer; shownIn = WeakReference(act)
        titleView = t; distView = d; box = b
        layer.alpha = 0f
        layer.animate().alpha(1f).setDuration(180).start()
        update(a)
        main.removeCallbacks(tick)
        main.post(tick)
    }

    private fun update(a: Alert) {
        val me = here
        val d = distView ?: return
        val text = when {
            a.limitKmh != null && me != null && me.hasSpeed() -> "${(me.speed * 3.6f).toInt()} km/h · limit ${a.limitKmh}"
            a.lat != null && a.lon != null && me != null ->
                com.rfsentinel.app.util.Units.distance(com.rfsentinel.app.limits.LimitGeo.distanceMetres(me.latitude, me.longitude, a.lat, a.lon))
            else -> null
        }
        d.visibility = if (text == null) View.GONE else View.VISIBLE
        if (text != null) d.text = text
        if (a.kind == Kind.URGENT) {
            flash = !flash
            (box?.background as? GradientDrawable)?.setColor(if (flash) 0xFF7A0000.toInt() else Prefs.centerAlertColor(d.context, a.kind))
            edge?.alpha = if (flash) 1f else 0.35f
        }
    }

    private fun detach() {
        main.removeCallbacks(tick)
        val v = shown ?: return
        (v.parent as? android.view.ViewGroup)?.removeView(v)
        shown = null; shownIn = null; titleView = null; distView = null; box = null; edge = null
    }

    /** White on dark colours, black on light ones (yellow). */
    fun inkOn(color: Int): Int {
        val l = 0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)
        return if (l > 160) Color.BLACK else Color.WHITE
    }

    // ---- which screen ---------------------------------------------------------------------------

    override fun onActivityResumed(a: Activity) {
        activity = WeakReference(a)
        if (alert != null && shownIn?.get() !== a) { detach(); attach() }
    }
    override fun onActivityPaused(a: Activity) {
        if (activity?.get() === a) activity = null
        if (shownIn?.get() === a) detach() // another app on screen: not shown there
    }
    override fun onActivityCreated(a: Activity, b: Bundle?) {}
    override fun onActivityStarted(a: Activity) {}
    override fun onActivityStopped(a: Activity) {}
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    override fun onActivityDestroyed(a: Activity) { if (shownIn?.get() === a) detach() }
}

/** The colours to choose from, by name. */
val CENTER_ALERT_COLORS: List<Pair<String, Int>> = listOf(
    "Red" to 0xFFD32F2F.toInt(),
    "Orange" to 0xFFF57C00.toInt(),
    "Yellow" to 0xFFFBC02D.toInt(),
    "Green" to 0xFF2E7D32.toInt(),
    "Blue" to 0xFF1565C0.toInt(),
    "Purple" to 0xFF6A1B9A.toInt(),
    "Black" to 0xFF212121.toInt()
)
