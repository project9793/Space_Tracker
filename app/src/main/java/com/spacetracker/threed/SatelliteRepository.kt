package com.spacetracker.threed

import android.content.Context
import android.util.JsonReader
import android.util.Log
import sgp4.SGP4
import sgp4.TLE
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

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
    val render: FloatArray,   // 3 floats per object, Earth radii
    val geodetic: DoubleArray, // lat, lon (deg), alt (km) per object
    val speedKms: FloatArray   // 1 float per object
)

/**
 * Downloads the CelesTrak GP catalogue, keeps it cached, and propagates every
 * object with SGP4 on a background thread.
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

    private val cacheFile: File by lazy { File(context.cacheDir, "catalog.json") }

    /** Fetches the catalogue (or the cache) and starts propagation. */
    fun load(onReady: (Int) -> Unit, onError: (String) -> Unit) {
        Thread {
            var stream: InputStream? = null
            try {
                stream = fetch()
                val parsed = parse(stream)
                if (parsed.isEmpty()) throw IOException("empty catalogue")
                objects = parsed
                usingCache = false
                lastError = null
                onReady(parsed.size)
            } catch (e: Exception) {
                Log.w(TAG, "catalogue fetch failed: ${e.message}")
                lastError = e.message
                val cached = readCache()
                if (cached.isEmpty()) {
                    onError(e.message ?: "network error")
                    return@Thread
                }
                objects = cached
                usingCache = true
                onReady(cached.size)
            } finally {
                try { stream?.close() } catch (_: IOException) {}
            }
            startPropagation()
        }.start()
    }

    /** Cached copy is written as raw JSON so a cold start can still show the globe. */
    private fun fetch(): InputStream {
        val url = URL(FEED)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 40000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "SpaceTracker3D/2.0 (Android)")
        }
        val code = conn.responseCode
        if (code != 200) {
            conn.disconnect()
            throw IOException("HTTP $code")
        }
        val raw = conn.inputStream.readBytes()
        cacheFile.writeBytes(raw)
        return raw.inputStream()
    }

    private fun readCache(): List<SatObject> = try {
        if (!cacheFile.exists()) emptyList() else parse(FileInputStream(cacheFile))
    } catch (e: Exception) {
        Log.w(TAG, "cache read failed: ${e.message}")
        emptyList()
    }

    /** Streams the GP JSON so a 10 MB catalogue does not blow up the heap. */
    private fun parse(input: InputStream): List<SatObject> {
        val out = ArrayList<SatObject>(9000)
        JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { reader ->
            reader.beginArray()
            while (reader.hasNext()) {
                var name = "Unknown object"
                var intl = ""
                var type = "OBJECT"
                var norad = ""
                var incl = 0.0
                var meanMotion = 0.0
                var ecc = 0.0
                var line1: String? = null
                var line2: String? = null
                var epochMs = 0L
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "OBJECT_NAME" -> name = reader.nextString()
                        "OBJECT_ID" -> intl = reader.nextString()
                        "OBJECT_TYPE" -> type = reader.nextString()
                        "NORAD_CAT_ID" -> norad = reader.nextString()
                        "INCLINATION" -> incl = reader.nextDouble()
                        "MEAN_MOTION" -> meanMotion = reader.nextDouble()
                        "ECCENTRICITY" -> ecc = reader.nextDouble()
                        "TLE_LINE1" -> line1 = reader.nextString()
                        "TLE_LINE2" -> line2 = reader.nextString()
                        "EPOCH" -> epochMs = parseEpoch(reader.nextString())
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                if (line1 == null || line2 == null || meanMotion <= 0.0) continue
                val tle = try { TLE(line1, line2) } catch (e: Exception) { null } ?: continue
                val epoch = if (epochMs > 0L) epochMs else (tle.epoch?.time ?: System.currentTimeMillis())
                val a = OrbitMath.semiMajorAxisKm(meanMotion)
                out.add(
                    SatObject(
                        name = name.trim(),
                        intlDesignator = intl.trim(),
                        type = type.trim().ifEmpty { "OBJECT" },
                        noradId = norad,
                        inclinationDeg = incl,
                        periodMin = if (meanMotion > 0) 1440.0 / meanMotion else 0.0,
                        apogeeKm = a * (1.0 + ecc) - OrbitMath.EARTH_RADIUS_KM,
                        perigeeKm = a * (1.0 - ecc) - OrbitMath.EARTH_RADIUS_KM,
                        epochMs = epoch,
                        tle = tle
                    )
                )
            }
            reader.endArray()
        }
        return out
    }

    private fun parseEpoch(value: String): Long = try {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSSSS", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        fmt.parse(value)?.time ?: 0L
    } catch (e: Exception) {
        try {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            fmt.parse(value)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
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
                                // Mark invalid by placing far below the surface.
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
        private const val FEED = "https://celestrak.org/NORAD/elements/gp.php?GROUP=active&FORMAT=json"
        private const val PROPAGATION_PERIOD_MS = 1000L
    }
}
