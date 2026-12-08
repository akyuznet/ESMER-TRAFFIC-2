package com.rfsentinel.app.car

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.os.SystemClock
import com.rfsentinel.app.alpr.UpcomingAlerts
import com.rfsentinel.app.ui.Ripple
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay

/** The car map's waves around upcoming alerts ([UpcomingAlerts]), like the phone map's; [px] pixels per dp. */
internal class RippleOverlay(private val px: Float) : Overlay() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Ripple.FILL }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Ripple.EDGE }
    private val at = Point()
    /** Whether the last frame drew any: one more redraw clears the last rings away. */
    var drewLast = false
        private set

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val spots = if (com.rfsentinel.app.util.Prefs.mapRipples(mapView.context)) UpcomingAlerts.current() else emptyList()
        drewLast = spots.isNotEmpty()
        if (spots.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        edge.strokeWidth = Ripple.EDGE_DP * px
        val projection = mapView.projection
        for (s in spots) {
            projection.toPixels(GeoPoint(s.lat, s.lon), at)
            for (i in 0 until Ripple.RINGS) {
                val p = Ripple.phase(i, now)
                val r = Ripple.radiusDp(p) * px
                fill.alpha = (Ripple.fillAlpha(p) * 255).toInt()
                edge.alpha = (Ripple.edgeAlpha(p) * 255).toInt()
                canvas.drawCircle(at.x.toFloat(), at.y.toFloat(), r, fill)
                canvas.drawCircle(at.x.toFloat(), at.y.toFloat(), r, edge)
            }
        }
    }
}
