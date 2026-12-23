package com.spacetracker.threed

import android.content.Context
import android.util.Log
import sgp4.SGP4
import sgp4.TLE
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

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

/**
 * Downloads the CelesTrak three-line element sets (name + TLE line 1 + TLE line 2),
 * keeps them cached, and propagates every object with SGP4 on a background thread.
 *
 * The GP JSON format only carries OMM mean elements and no TLE lines, so the TLE
 * text format is used here — that is what the SGP4 record is built from.
 */
class SatelliteRepository(private val context: Context) {

    @Volatile
    var objects: List<SatObject> = emptyList()
        private set

    @Volatile
    var snapshot: SatSnapshot? = null
        private set

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    var usingCache = false
        private set

    private var worker: Thread? = null
    @Volatile private var running = false
    @Volatile private var loading = false

    private val cacheFile: File by lazy { File(context.cacheDir, "catalog.tle") }

    /** Downloads the catalogue (falling back to the cache) and starts propagation. */
    fun load(onReady: (Int) -> Unit, onError: (String) -> Unit) {
        if (loading) return
        loading = true
        Thread {
            try {
                val text = fetch()
                val parsed = parseTle(text)
                if (parsed.isEmpty()) throw IOException("no element sets in feed")
                cacheFile.writeText(text)
                objects = parsed
                usingCache = false
                lastError = null
                onReady(parsed.size)
            } catch (e: Exception) {
                Log.w(TAG, "catalogue fetch failed: ${e.message}")
                lastError = e.message ?: "network error"
                val cached = readCache()
                if (cached.isEmpty()) {
                    onError(lastError ?: "network error")
                    loading = false
                    return@Thread
                }
                objects = cached
                usingCache = true
                onReady(cached.size)
            } finally {
                loading = false
            }
            startPropagation()
        }.start()
    }

    private fun fetch(): String {
        val conn = (URL(FEED).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 45000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "SpaceTracker3D/2.0 (Android)")
        }
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun readCache(): List<SatObject> = try {
        if (!cacheFile.exists()) emptyList() else parseTle(cacheFile.readText())
    } catch (e: Exception) {
        Log.w(TAG, "cache read failed: ${e.message}")
        emptyList()
    }

    /** Parses CelesTrak 3LE text: a name line followed by TLE line 1 and line 2. */
    private fun parseTle(text: String): List<SatObject> {
        val out = ArrayList<SatObject>(12000)
        val lines = text.split('\n').map { it.trimEnd('\r') }
        var i = 0
        while (i < lines.size) {
            val current = lines[i].trim()
            if (current.startsWith("1 ") && i + 1 < lines.size && lines[i + 1].trim().startsWith("2 ")) {
                val line1 = current
                val line2 = lines[i + 1].trim()
                val name = if (i > 0 && !lines[i - 1].trim().startsWith("1 ") && !lines[i - 1].trim().startsWith("2 ")) {
                    lines[i - 1].trim()
                } else {
                    "Object " + line1.substring(2, 7).trim()
                }
                build(name, line1, line2)?.let { out.add(it) }
                i += 2
            } else {
                i++
            }
        }
        return out
    }

    private fun build(name: String, line1: String, line2: String): SatObject? {
        if (line1.length < 63 || line2.length < 63) return null
        val tle = try { TLE(line1, line2) } catch (e: Exception) { return null }
        val meanMotion = tle.n
        if (meanMotion <= 0.0) return null
        val ecc = tle.ecc
        val inc = tle.incDeg
        val a = OrbitMath.semiMajorAxisKm(meanMotion)
        val norad = line1.substring(2, 7).trim()
        val intl = line1.substring(9, 17).trim()
        val type = when {
            name.contains("DEB", true) -> "DEBRIS"
            name.contains("R/B", true) -> "ROCKET BODY"
            else -> "PAYLOAD"
        }
        return SatObject(
            name = name.ifEmpty { "Object $norad" },
            intlDesignator = intl,
            type = type,
            noradId = norad,
            inclinationDeg = inc,
            periodMin = 1440.0 / meanMotion,
            apogeeKm = a * (1.0 + ecc) - OrbitMath.EARTH_RADIUS_KM,
            perigeeKm = a * (1.0 - ecc) - OrbitMath.EARTH_RADIUS_KM,
            epochMs = tle.epoch?.time ?: System.currentTimeMillis(),
            tle = tle
        )
    }

    private fun startPropagation() {
        if (running) return
        running = true
        worker = Thread {
            val r = DoubleArray(3)
            val v = DoubleArray(3)
            while (running) {
                val started = System.currentTimeMillis()
                val list = objects
                if (list.isNotEmpty()) {
                    val n = list.size
                    val render = FloatArray(n * 3)
                    val geo = DoubleArray(n * 3)
                    val speed = FloatArray(n)
                    val g = OrbitMath.gmst(started)
                    for (i in 0 until n) {
                        val o = list[i]
                        val tsince = (started - o.epochMs) / 60000.0
                        try {
                            o.rec.error = 0
                            SGP4.sgp4(o.rec, tsince, r, v)
                            if (o.rec.error != 0) {
                                render[i * 3] = 0f
                                render[i * 3 + 1] = 0f
                                render[i * 3 + 2] = 0f
                                speed[i] = -1f
                                continue
                            }
                            OrbitMath.temeToRender(r, g, render, i * 3)
                            OrbitMath.temeToGeodetic(r, g, geo, i * 3)
                            speed[i] = Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).toFloat()
                        } catch (e: Exception) {
                            render[i * 3 + 1] = -1f
                            speed[i] = -1f
                        }
                    }
                    snapshot = SatSnapshot(n, render, geo, speed)
                }
                val spent = System.currentTimeMillis() - started
                val sleep = (PROPAGATION_PERIOD_MS - spent).coerceAtLeast(80L)
                try { Thread.sleep(sleep) } catch (_: InterruptedException) { running = false }
            }
        }.apply { isDaemon = true; name = "sgp4-propagation"; start() }
    }

    fun stop() {
        running = false
        worker?.interrupt()
        worker = null
    }

    companion object {
        private const val TAG = "SatelliteRepository"
        private const val FEED = "https://celestrak.org/NORAD/elements/gp.php?GROUP=active&FORMAT=TLE"
        private const val PROPAGATION_PERIOD_MS = 1000L
    }
}
