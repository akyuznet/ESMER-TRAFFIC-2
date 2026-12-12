package com.rfsentinel.app.detect

/**
 * What an alert is about: a camera, a Waze report, an aircraft, a radio, or a cell or GPS warning. Each category can
 * be switched on/off in Settings. Matches logged by older versions under removed categories parse as null.
 */
enum class Category(
    val title: String,
    val shortTag: String,
    val colorArgb: Int,
    val defaultEnabled: Boolean
) {
    ALPR("License-plate / traffic enforcement camera", "ALPR", 0xFFB3261E.toInt(), true),
    CELL_ANOMALY("Fake cell tower signs (IMSI catcher)", "CELL", 0xFF7B1FA2.toInt(), true),
    GNSS("GPS / satellite jamming or spoofing signs", "GNSS", 0xFF00838F.toInt(), true),
    RADIO("Two-way radio transmitting nearby (needs an RTL-SDR)", "RADIO", 0xFF0277BD.toInt(), true),
    /** Online (ADS-B feeds): off by default, it sends a rounded position to adsb.fi / adsb.lol. */
    AIRCRAFT("Police / government aircraft overhead (online: adsb.fi, adsb.lol)", "AIRCRAFT", 0xFF5E35B1.toInt(), false),
    /** Online (the user's OpenWeb Ninja key): off by default, third-party service used at the user's own risk. */
    POLICE_REPORT("Waze reports (online: OpenWeb Ninja key or Waze direct)", "WAZE", 0xFF1E88E5.toInt(), false);

    companion object {
        fun parse(name: String?): Category? = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

/** Coarse confidence bands shown in the UI and used for the alert threshold. */
enum class Tier(val label: String, val min: Int) {
    WEAK("weak - verify", 0),
    MEDIUM("probable", 50),
    STRONG("strong", 80);

    companion object {
        fun of(confidence: Int): Tier = when {
            confidence >= STRONG.min -> STRONG
            confidence >= MEDIUM.min -> MEDIUM
            else -> WEAK
        }
    }
}

/**
 * One signature that matched an observation.
 * @param evidence what in the radio data matched, in plain words
 * @param source where the signature comes from (registry / research citation)
 */
data class Hit(
    val category: Category,
    val label: String,
    val confidence: Int,
    val evidence: String,
    val source: String
) {
    val tier: Tier get() = Tier.of(confidence)
}
