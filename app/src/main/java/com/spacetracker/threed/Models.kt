package com.spacetracker.threed

import sgp4.TLE

/** One tracked object, with the SGP4 record needed to propagate it. */
class SatObject(
    val name: String,
    val intlDesignator: String,
    val type: String,
    val noradId: String,
    val inclinationDeg: Double,
    val periodMin: Double,
    val apogeeKm: Double,
    val perigeeKm: Double,
    val epochMs: Long,
    val tle: TLE
) {
    val rec = tle.elsetRec
    val isIss: Boolean = name.contains("ISS", true) || noradId == "25544"
    val isStarlink: Boolean = name.contains("STARLINK", true)
}

/** Immutable set of positions produced by one propagation pass. */
class SatSnapshot(
    val count: Int,
    val render: FloatArray,    // 3 floats per object, Earth radii
    val geodetic: DoubleArray, // lat, lon (deg), alt (km) per object
    val speedKms: FloatArray   // 1 float per object
)
