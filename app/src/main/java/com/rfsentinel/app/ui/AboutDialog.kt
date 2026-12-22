package com.rfsentinel.app.ui

import android.text.method.LinkMovementMethod
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.HtmlCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.rfsentinel.app.BuildConfig

/** Version, scope, and where the map, camera and other data come from. */
object AboutDialog {
    fun show(activity: AppCompatActivity) {
        val html = """
            <b>ESMER TRAFFIC ${BuildConfig.VERSION_NAME}</b><br/>
            A modified version of RF Sentinel, Copyright &copy; 2026 CIS-C0. Free software under the GNU
            General Public License v3.0: you may share and modify it under its terms. It comes with
            ABSOLUTELY NO WARRANTY. Source code: github.com/akyuznet/ESMER-TRAFFIC-2<br/><br/>
            Warns you about speed and red-light cameras, plate readers, school zones, the speed limit and
            Waze reports. Alerts and the passed alerts log stay on this phone. Internet is used only for map data: the map (OpenFreeMap${if (MapEngine.mapboxAvailable(activity)) ", or Mapbox if you choose it in Settings" else ""}),
            the road tiles of your area while the Waze "only ahead"
            option is on, and the list of known plate, speed and red-light cameras for the area you look at on
            screen; and, when you search for a destination or start a route (on the phone or in Android
            Auto), the place search (Photon, and Nominatim for a search you submit), places of one kind near you or ahead on your route (the same
            OpenStreetMap servers as the cameras) and the route (Valhalla, on the OpenStreetMap Germany server).
            Those servers see your IP and that area or trip, never your alerts or the passed alerts log.
            Map data &copy; OpenStreetMap contributors (ODbL), &copy; OpenMapTiles; map engine
            MapLibre Native (BSD-2-Clause), OpenFreeMap${if (MapEngine.mapboxAvailable(activity)) "; Mapbox Maps SDK (Mapbox terms) when selected" else ""}.<br/><br/>

            <b>What an alert means</b><br/>
            Camera positions come from OpenStreetMap volunteers and can be missing or out of date. Waze
            reports are unverified crowd reports.<br/><br/>

            <b>Other sources</b><br/>
            &bull; P25 voice (experimental): voice frame layout and IMBE vocoder ported from DSD (Copyright (C) 2010 DSD Author) and mbelib (Copyright (C) 2010 mbelib Author), ISC License (assets/licenses)<br/><br/>

            DedSec, fsociety and Night Vision theme font: Share Tech Mono &copy; Carrois Type Design, SIL Open Font
            License 1.1 (assets/licenses). "DedSec" is a name from Ubisoft's Watch Dogs and "fsociety"
            from Mr. Robot (Universal Content Productions); these themes are unofficial fan homages,
            not affiliated with or endorsed by Ubisoft, USA Network or NBCUniversal.<br/><br/>

            <b>Limits</b><br/>
            Only cameras on the map can be warned about: cameras missing from OpenStreetMap and mobile
            speed cameras give no warning.<br/><br/>

            Check your local laws before use. This is not legal advice.
        """.trimIndent()
        val view = TextView(activity).apply {
            text = HtmlCompat.fromHtml(html, HtmlCompat.FROM_HTML_MODE_COMPACT)
            movementMethod = LinkMovementMethod.getInstance()
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            textSize = 14f
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("About & sources")
            .setView(android.widget.ScrollView(activity).apply { addView(view) })
            .setPositiveButton("Close", null)
            .show()
    }
}
