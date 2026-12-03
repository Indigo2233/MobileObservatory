package com.indigo.mobileobservatory.astro

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.geoVector
import java.time.Instant

/** Named moving targets supported in manual night-time guidance. Fixed sky positions have no body id. */
enum class PushSolarBody {
    Moon, Mercury, Venus, Mars, Jupiter, Saturn, Uranus, Neptune, Pluto;

    fun position(at: Instant, site: ObserverSite?): EquatorialCoordinates {
        val time = Time.fromMillisecondsSince1970(at.toEpochMilli())
        val body = Body.valueOf(name)
        // The catalog chart can open without a site. Actual guidance includes observer parallax,
        // especially important for the Moon. CoordinateTransform applies aberration downstream.
        val eq = if (site == null) geoVector(body, time, Aberration.None).toEquatorial()
        else equator(body, time, Observer(site.latitudeDeg, site.longitudeDeg, site.elevationMeters),
            EquatorEpoch.J2000, Aberration.None)
        return EquatorialCoordinates(eq.ra * 15.0, eq.dec)
    }

    companion object {
        // Astronomy Engine's nominal accuracy. Reserve it when confirming a field optically.
        const val MARGIN_DEG = 1.0 / 60.0
        fun fromId(value: String?): PushSolarBody? = entries.firstOrNull { it.name == value }
    }
}
