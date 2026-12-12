package com.rfsentinel.app.ui

/**
 * DEBUG BUILDS ONLY: made-up alerts, match history and aircraft so screenshots show what real
 * warnings look like. Positions are placed relative to your own at runtime; none are stored in the code.
 * Started with: am start -n com.rfsentinel.app/.MainActivity --ez demo true
 */
object DemoData {

    /**
     * A made-up position passed when the demo starts (`--ef lat .. --ef lon ..`): the car
     * screens use it instead of the phone's, so screenshots never show where the phone is.
     */
    @Volatile var fakeLocation: android.location.Location? = null

    private var sampleAlertNo = 0

    /** DEBUG: one made-up alert for the full screen map's alert card, in turn: a camera ahead, a Waze report. */
    fun publishSampleAlert(anchor: Pair<Double, Double>?) {
        val card = if (sampleAlertNo++ % 2 == 0)
            com.rfsentinel.app.ui.AlertCards.Card("demo:1", null, "Speed camera (50 km/h) ahead", "Mapped · OSM · limit 50 km/h",
                com.rfsentinel.app.detect.Category.ALPR, 70, false, null,
                anchor?.let { it.first + 0.0043 }, anchor?.second, System.currentTimeMillis())
        else com.rfsentinel.app.ui.AlertCards.Card("demo:2", null, "Police reported on Waze", "Reported 4 min ago",
                com.rfsentinel.app.detect.Category.POLICE_REPORT, 70, false, null,
                anchor?.let { it.first + 0.0061 }, anchor?.second, System.currentTimeMillis())
        com.rfsentinel.app.ui.AlertCards.publish(card)
    }

    /**
     * Two weeks of made-up Waze reports around [anchor] (only if the log is
     * empty), so the history map and timeline have something to show. Weighted
     * toward weekday rush hours like a real commute would be.
     */
    suspend fun seedHistory(context: android.content.Context, anchor: Pair<Double, Double>) {
        val dao = com.rfsentinel.app.data.AppDatabase.getInstance(context).detectionDao()
        if (dao.count() > 0) return
        val rnd = kotlin.random.Random(42)
        // A few "hot spots" (e.g. a speed trap on a commute route) plus scattered reports.
        val spots = List(4) { anchor.first + rnd.nextDouble(-0.02, 0.02) to anchor.second + rnd.nextDouble(-0.03, 0.03) }
        val now = System.currentTimeMillis()
        repeat(90) { i ->
            val day = rnd.nextInt(14)
            val hour = if (rnd.nextFloat() < 0.6f) listOf(7, 8, 16, 17).random(rnd) else rnd.nextInt(6, 23)
            val cal = java.util.Calendar.getInstance().apply {
                timeInMillis = now - day * 86_400_000L
                set(java.util.Calendar.HOUR_OF_DAY, hour); set(java.util.Calendar.MINUTE, rnd.nextInt(60))
            }
            val base = if (rnd.nextFloat() < 0.7f) spots.random(rnd) else
                anchor.first + rnd.nextDouble(-0.04, 0.04) to anchor.second + rnd.nextDouble(-0.06, 0.06)
            dao.insert(com.rfsentinel.app.data.DetectionEntity(
                mac = "WAZE demo$i", label = "Police reported on Waze", source = "ONLINE", rssi = 0,
                timestamp = cal.timeInMillis,
                latitude = base.first + rnd.nextDouble(-0.0015, 0.0015),
                longitude = base.second + rnd.nextDouble(-0.002, 0.002),
                category = com.rfsentinel.app.detect.Category.POLICE_REPORT.name, confidence = 70, evidence = "Demo data"
            ))
        }
    }

    /**
     * A made-up recent alert (a camera), so the Android Auto "Recent alerts" screen has
     * something to show. Its position is placed relative to [anchor] at runtime.
     */
    fun seedAlerts(context: android.content.Context, anchor: Pair<Double, Double>?) {
        com.rfsentinel.app.data.AlertLog.add(context, "alpr:demo", null,
            com.rfsentinel.app.detect.Hit(com.rfsentinel.app.detect.Category.ALPR, "Known plate camera ahead", 80,
                "Plate reader, ~300 m away. Mapped in OpenStreetMap.", "Demo data"),
            null, following = false, lat = anchor?.first?.plus(0.0027), lon = anchor?.second,
            now = System.currentTimeMillis() - 9 * 60_000L)
    }

    /** Debug builds' demo: a few made-up aircraft around [me], drifting along their headings. */
    fun aircraft(me: Pair<Double, Double>): List<com.rfsentinel.app.online.PoliceAircraft.Seen> {
        val t = (System.currentTimeMillis() / 1000 % 600) / 3600.0
        fun plane(hex: String, call: String, km: Double, brg: Double, trk: Double, ft: Int, kt: Double, police: Boolean): com.rfsentinel.app.online.PoliceAircraft.Seen {
            val moved = km + kt * 1.852 * t * kotlin.math.cos(Math.toRadians(trk - brg))
            val lat = me.first + moved / 111.0 * kotlin.math.cos(Math.toRadians(brg))
            val lon = me.second + moved / (111.0 * kotlin.math.cos(Math.toRadians(me.first)).coerceAtLeast(0.1)) * kotlin.math.sin(Math.toRadians(brg))
            val p = com.rfsentinel.app.online.PoliceAircraft.Plane(hex, call, null, if (police) "Helicopter" else "Airliner", if (police) "Demo police air unit" else null,
                lat, lon, ft, kt, trk, false)
            val hit = if (police) com.rfsentinel.app.detect.Hit(com.rfsentinel.app.detect.Category.AIRCRAFT, "Police helicopter", 85,
                "Demo data", "Demo") else null
            return com.rfsentinel.app.online.PoliceAircraft.Seen(p, hit)
        }
        return listOf(
            plane("demo01", "POLICE1", 6.0, 40.0, 120.0, 1500, 90.0, true),
            plane("demo02", "DEMO123", 28.0, 200.0, 20.0, 31000, 450.0, false),
            plane("demo03", "DEMO456", 15.0, 300.0, 250.0, 12000, 280.0, false),
            plane("demo04", "DEMO789", 40.0, 110.0, 300.0, 36000, 470.0, false)
        )
    }
}
