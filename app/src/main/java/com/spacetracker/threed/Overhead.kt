package com.spacetracker.threed

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One satellite currently above the observer's horizon. */
class OverheadItem(
    val index: Int,
    val elevationDeg: Double,
    val azimuthDeg: Double,
    val rangeKm: Double,
    val altitudeKm: Double,
    val speedKms: Float
)

/**
 * Works out which objects are above the horizon for a ground observer.
 *
 * Both the observer and the satellites are expressed in the renderer frame
 * (Earth-fixed, Y-up, one unit = one Earth radius), so the geometry is a plain
 * elevation/azimuth/range calculation.
 */
object Overhead {

    fun compute(
        objects: List<SatObject>,
        snap: SatSnapshot,
        latDeg: Double,
        lonDeg: Double,
        altKm: Double
    ): List<OverheadItem> {
        val lat = Math.toRadians(latDeg)
        val lon = Math.toRadians(lonDeg)
        val cl = cos(lat)
        val sl = sin(lat)
        val ux = cl * sin(lon)
        val uy = sl
        val uz = cl * cos(lon)

        val scale = 1.0 + altKm / OrbitMath.EARTH_RADIUS_KM
        val ox = ux * scale
        val oy = uy * scale
        val oz = uz * scale

        // east = normalize(cross(pole, up)); north = cross(up, east)
        var ex = uz
        var ey = 0.0
        var ez = -ux
        val eastLen = sqrt(ex * ex + ey * ey + ez * ez)
        if (eastLen < 1e-9) {
            ex = 1.0
            ey = 0.0
            ez = 0.0
        } else {
            ex /= eastLen
            ey /= eastLen
            ez /= eastLen
        }
        val nx = uy * ez - uz * ey
        val ny = uz * ex - ux * ez
        val nz = ux * ey - uy * ex

        val out = ArrayList<OverheadItem>(64)
        val n = minOf(snap.count, objects.size, snap.speedKms.size)
        for (i in 0 until n) {
            if (snap.speedKms[i] < 0f) continue
            val vx = snap.render[i * 3] - ox
            val vy = snap.render[i * 3 + 1] - oy
            val vz = snap.render[i * 3 + 2] - oz
            val range = sqrt(vx * vx + vy * vy + vz * vz)
            if (range < 1e-6) continue
            val dx = vx / range
            val dy = vy / range
            val dz = vz / range
            val sinEl = dx * ux + dy * uy + dz * uz
            if (sinEl <= 0.0) continue
            val elevation = Math.toDegrees(asin(sinEl.coerceIn(-1.0, 1.0)))
            val azimuth = (Math.toDegrees(atan2(dx * ex + dy * ey + dz * ez, dx * nx + dy * ny + dz * nz)) + 360.0) % 360.0
            out.add(
                OverheadItem(
                    index = i,
                    elevationDeg = elevation,
                    azimuthDeg = azimuth,
                    rangeKm = range * OrbitMath.EARTH_RADIUS_KM,
                    altitudeKm = snap.geodetic[i * 3 + 2],
                    speedKms = snap.speedKms[i]
                )
            )
        }
        out.sortByDescending { it.elevationDeg }
        return out
    }
}
