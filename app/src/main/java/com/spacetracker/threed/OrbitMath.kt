package com.spacetracker.threed

import sgp4.SGP4
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Conversions between the SGP4 output frame (TEME, km) and the renderer frame.
 *
 * Renderer frame is Earth-fixed and Y-up:
 *   X -> ECEF y (lon 90E on the equator), Y -> ECEF z (north pole), Z -> ECEF x (lon 0).
 * One render unit = one Earth radius (6371 km).
 */
object OrbitMath {

    const val EARTH_RADIUS_KM = 6371.0
    private const val WGS84_A = 6378.137
    private const val WGS84_E2 = 6.69437999014e-3

    fun julianDate(epochMs: Long): Double = epochMs / 86400000.0 + 2440587.5

    /** Greenwich mean sidereal time in radians. */
    fun gmst(epochMs: Long): Double = SGP4.gstime(julianDate(epochMs))

    /** TEME position (km) -> render units, written into [out] at [offset]. */
    fun temeToRender(r: DoubleArray, gmstRad: Double, out: FloatArray, offset: Int) {
        val c = cos(gmstRad)
        val s = sin(gmstRad)
        val xe = c * r[0] + s * r[1]
        val ye = -s * r[0] + c * r[1]
        val ze = r[2]
        // The globe mesh uses lon 0 -> +Z and lon 90E -> +X, which is the ECEF
        // frame with x and y swapped: render = (y_ecef, z_ecef, x_ecef).
        out[offset] = (ye / EARTH_RADIUS_KM).toFloat()
        out[offset + 1] = (ze / EARTH_RADIUS_KM).toFloat()
        out[offset + 2] = (xe / EARTH_RADIUS_KM).toFloat()
    }

    /**
     * TEME position (km) -> geodetic latitude/longitude (degrees) and altitude (km).
     * Writes lat, lon, alt into [out] at [offset].
     */
    fun temeToGeodetic(r: DoubleArray, gmstRad: Double, out: DoubleArray, offset: Int) {
        val c = cos(gmstRad)
        val s = sin(gmstRad)
        val x = c * r[0] + s * r[1]
        val y = -s * r[0] + c * r[1]
        val z = r[2]

        val p = sqrt(x * x + y * y)
        val lon = atan2(y, x)
        var lat = atan2(z, p * (1.0 - WGS84_E2))
        repeat(6) {
            val sinLat = sin(lat)
            val n = WGS84_A / sqrt(1.0 - WGS84_E2 * sinLat * sinLat)
            lat = atan2(z + WGS84_E2 * n * sinLat, p)
        }
        val sinLat = sin(lat)
        val n = WGS84_A / sqrt(1.0 - WGS84_E2 * sinLat * sinLat)
        val alt = if (cos(lat) > 1e-9) p / cos(lat) - n else z - n * (1.0 - WGS84_E2)

        out[offset] = Math.toDegrees(lat)
        out[offset + 1] = Math.toDegrees(lon)
        out[offset + 2] = alt
    }

    /** Mean semi-major axis (km) from mean motion in revolutions/day. */
    fun semiMajorAxisKm(meanMotionRevPerDay: Double): Double {
        val n = meanMotionRevPerDay * 2.0 * Math.PI / 86400.0
        return Math.cbrt(398600.4418 / (n * n))
    }
}
