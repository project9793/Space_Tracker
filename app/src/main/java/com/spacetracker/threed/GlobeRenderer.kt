package com.spacetracker.threed

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Renders the Earth, a star field and every propagated object as a point cloud.
 * Camera is an orbit camera driven by touch; picking maps a tap back to an object.
 */
class GlobeRenderer(private val context: Context) : GLSurfaceView.Renderer {

    // ---- camera (touched from the UI thread) ----
    @Volatile var distance = 3.5f

    /** Free trackball rotation of the whole scene (identity = lon 0, lat 0 facing us). */
    @Volatile private var rot: FloatArray = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    @Volatile var filter: Int = FILTER_ALL
    @Volatile var selected: Int = -1

    // ---- theme (set from the UI thread) ----
    @Volatile private var spaceColor = floatArrayOf(0.016f, 0.027f, 0.059f)
    @Volatile private var glowColor = floatArrayOf(0.18f, 0.55f, 1.0f)
    @Volatile private var starColor = floatArrayOf(0.85f, 0.90f, 1.0f)
    @Volatile private var lightTheme = false
    @Volatile private var accentColor = floatArrayOf(0.0f, 0.83f, 1.0f)

    // ground track + observer marker, uploaded on the GL thread
    @Volatile private var pendingTrack: FloatArray? = null
    @Volatile private var pendingObserver: FloatArray? = null
    private var trackVbo = 0
    private var trackCount = 0
    private var bordersVbo = 0
    private var bordersCount = 0
    private var markerVbo = 0
    private var markerCount = 0

    fun applyPalette(palette: Palette) {
        spaceColor = floatArrayOf(
            ((palette.space shr 16) and 0xFF) / 255f,
            ((palette.space shr 8) and 0xFF) / 255f,
            (palette.space and 0xFF) / 255f
        )
        glowColor = palette.glow
        starColor = palette.star
        accentColor = floatArrayOf(
            ((palette.accent shr 16) and 0xFF) / 255f,
            ((palette.accent shr 8) and 0xFF) / 255f,
            (palette.accent and 0xFF) / 255f
        )
        lightTheme = palette.light
        appliedSelected = -2 // force the point colours to be rebuilt
    }

    /** Ground track points in render units (3 floats per point). */
    fun setTrack(points: FloatArray) {
        pendingTrack = points
    }

    /** Puts a marker where the observer stands. */
    fun setObserver(latDeg: Double, lonDeg: Double, altKm: Double) {
        val lat = Math.toRadians(latDeg)
        val lon = Math.toRadians(lonDeg)
        // marker sits just above the surface so it never z-fights the globe
        val r = 1.002f
        val cl = kotlin.math.cos(lat).toFloat()
        pendingObserver = floatArrayOf(
            (cl * kotlin.math.sin(lon).toFloat()) * r,
            (kotlin.math.sin(lat).toFloat()) * r,
            (cl * kotlin.math.cos(lon).toFloat()) * r
        )
    }

    /** Spins the globe freely: horizontal drag turns around Y, vertical drag around X. */
    fun rotateBy(dx: Float, dy: Float) {
        val degrees = 180f / Math.PI.toFloat()
        val ry = FloatArray(16)
        val rx = FloatArray(16)
        val combined = FloatArray(16)
        val out = FloatArray(16)
        Matrix.setRotateM(ry, 0, dx * ROTATE_RADIANS_PER_PIXEL * degrees, 0f, 1f, 0f)
        Matrix.setRotateM(rx, 0, dy * ROTATE_RADIANS_PER_PIXEL * degrees, 1f, 0f, 0f)
        Matrix.multiplyMM(combined, 0, rx, 0, ry, 0)
        Matrix.multiplyMM(out, 0, combined, 0, rot, 0)
        rot = out
    }

    /** Turns the globe so the given ground point faces the viewer. */
    fun flyTo(latDeg: Double, lonDeg: Double, newDistance: Float = 3.2f) {
        val degrees = 180f / Math.PI.toFloat()
        val ry = FloatArray(16)
        val rx = FloatArray(16)
        val out = FloatArray(16)
        Matrix.setRotateM(ry, 0, -lonDeg.toFloat() * degrees, 0f, 1f, 0f)
        Matrix.setRotateM(rx, 0, latDeg.toFloat() * degrees, 1f, 0f, 0f)
        Matrix.multiplyMM(out, 0, rx, 0, ry, 0)
        rot = out
        distance = newDistance
    }

    private val proj = FloatArray(16)
    private val viewM = FloatArray(16)
    private val mvp = FloatArray(16)
    private val mvpNoModel = FloatArray(16)
    private val eye = FloatArray(3)

    private var earthProgram = 0
    private var glowProgram = 0
    private var pointProgram = 0

    private var uEarthMvp = 0
    private var uEarthTex = 0
    private var uEarthLight = 0
    private var uEarthCam = 0
    private var uEarthModel = 0
    private var aEarthPos = 0
    private var aEarthNormal = 0
    private var aEarthUv = 0

    private var uGlowMvp = 0
    private var uGlowCam = 0
    private var uGlowColor = 0
    private var aGlowPos = 0
    private var aGlowNormal = 0

    private var uPointMvp = 0
    private var uPointSize = 0
    private var uPointAlpha = 0
    private var aPointPos = 0
    private var aPointColor = 0

    private var sphereVbo = 0
    private var sphereIbo = 0
    private var sphereIndexCount = 0
    private var starVbo = 0
    private var starCount = 0
    private var satVbo = 0
    private var satColorVbo = 0
    private var satCount = 0
    private var earthTexture = 0

    private var width = 1
    private var height = 1

    @Volatile private var snapshot: SatSnapshot? = null
    @Volatile private var objects: List<SatObject> = emptyList()
    private var appliedSnapshot: SatSnapshot? = null
    private var appliedFilter = -1
    private var appliedSelected = -2

    private var visibleIndices = IntArray(0)
    private var satPositions = FloatArray(0)
    private var satColors = FloatArray(0)

    fun setData(objects: List<SatObject>, snapshot: SatSnapshot?) {
        this.objects = objects
        this.snapshot = snapshot
    }

    fun setSnapshot(snapshot: SatSnapshot?) {
        this.snapshot = snapshot
    }

    /** Object index under the tap, or -1. */
    fun pick(touchX: Float, touchY: Float): Int {
        val clip = FloatArray(4)
        var best = -1
        var bestDistance = 64f * densityScale
        for (k in visibleIndices.indices) {
            val i = visibleIndices[k]
            clip[0] = satPositions[k * 3]
            clip[1] = satPositions[k * 3 + 1]
            clip[2] = satPositions[k * 3 + 2]
            clip[3] = 1f
            val x = mvp[0] * clip[0] + mvp[4] * clip[1] + mvp[8] * clip[2] + mvp[12]
            val y = mvp[1] * clip[0] + mvp[5] * clip[1] + mvp[9] * clip[2] + mvp[13]
            val w = mvp[3] * clip[0] + mvp[7] * clip[1] + mvp[11] * clip[2] + mvp[15]
            if (w <= 0.0001f) continue
            val sx = (x / w + 1f) * 0.5f * width
            val sy = (1f - y / w) * 0.5f * height
            val d = hypot(sx - touchX, sy - touchY)
            if (d < bestDistance) {
                bestDistance = d
                best = i
            }
        }
        return best
    }

    private val densityScale: Float
        get() = context.resources.displayMetrics.density

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.016f, 0.027f, 0.059f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        earthProgram = buildProgram(EARTH_VS, EARTH_FS)
        uEarthMvp = GLES20.glGetUniformLocation(earthProgram, "uMVP")
        uEarthTex = GLES20.glGetUniformLocation(earthProgram, "uTex")
        uEarthLight = GLES20.glGetUniformLocation(earthProgram, "uLightDir")
        uEarthCam = GLES20.glGetUniformLocation(earthProgram, "uCamPos")
        uEarthModel = GLES20.glGetUniformLocation(earthProgram, "uModel")
        aEarthPos = GLES20.glGetAttribLocation(earthProgram, "aPos")
        aEarthNormal = GLES20.glGetAttribLocation(earthProgram, "aNormal")
        aEarthUv = GLES20.glGetAttribLocation(earthProgram, "aUv")

        glowProgram = buildProgram(GLOW_VS, GLOW_FS)
        uGlowMvp = GLES20.glGetUniformLocation(glowProgram, "uMVP")
        uGlowCam = GLES20.glGetUniformLocation(glowProgram, "uCamPos")
        uGlowColor = GLES20.glGetUniformLocation(glowProgram, "uColor")
        aGlowPos = GLES20.glGetAttribLocation(glowProgram, "aPos")
        aGlowNormal = GLES20.glGetAttribLocation(glowProgram, "aNormal")

        pointProgram = buildProgram(POINT_VS, POINT_FS)
        uPointMvp = GLES20.glGetUniformLocation(pointProgram, "uMVP")
        uPointSize = GLES20.glGetUniformLocation(pointProgram, "uSize")
        uPointAlpha = GLES20.glGetUniformLocation(pointProgram, "uAlpha")
        aPointPos = GLES20.glGetAttribLocation(pointProgram, "aPos")
        aPointColor = GLES20.glGetAttribLocation(pointProgram, "aColor")

        buildSphere(1f, 64, 48)
        buildStars(1400)
        buildBorders()
        earthTexture = loadTexture("earth.jpg")
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = if (w <= 0) 1 else w
        height = if (h <= 0) 1 else h
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        updateCamera()
        refreshSatelliteBuffers()

        val bg = spaceColor
        GLES20.glClearColor(bg[0], bg[1], bg[2], 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

        applyPendingGeometry()
        drawStars()
        drawEarth()
        drawGlow()
        drawBorders()
        drawTrack()
        drawObserverMarker()
        drawSatellites()
    }

    // ---------------------------------------------------------------- camera

    private fun updateCamera() {
        val aspect = width.toFloat() / height.toFloat()
        Matrix.perspectiveM(proj, 0, 45f, aspect, 0.05f, 200f)
        eye[0] = 0f
        eye[1] = 0f
        eye[2] = distance
        Matrix.setLookAtM(viewM, 0, 0f, 0f, distance, 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.multiplyMM(mvpNoModel, 0, proj, 0, viewM, 0)
        Matrix.multiplyMM(mvp, 0, mvpNoModel, 0, rot, 0)
    }

    // ------------------------------------------------------- satellite points

    private fun matches(index: Int): Boolean {
        val list = objects
        if (index >= list.size) return false
        val o = list[index]
        return when (filter) {
            FILTER_ISS -> o.isIss
            FILTER_STARLINK -> o.isStarlink
            else -> true
        }
    }

    private fun refreshSatelliteBuffers() {
        val snap = snapshot ?: return
        if (snap === appliedSnapshot && filter == appliedFilter && selected == appliedSelected) return
        appliedSnapshot = snap
        appliedFilter = filter
        appliedSelected = selected

        val list = objects
        val n = minOf(snap.count, list.size, snap.speedKms.size)
        var visible = 0
        for (i in 0 until n) if (matches(i) && snap.speedKms[i] >= 0f) visible++

        val indices = IntArray(visible)
        val positions = FloatArray(visible * 3)
        val colors = FloatArray(visible * 3)
        var k = 0
        for (i in 0 until n) {
            if (!matches(i) || snap.speedKms[i] < 0f) continue
            indices[k] = i
            positions[k * 3] = snap.render[i * 3]
            positions[k * 3 + 1] = snap.render[i * 3 + 1]
            positions[k * 3 + 2] = snap.render[i * 3 + 2]
            val c = colorFor(list[i], i == selected)
            colors[k * 3] = c[0]
            colors[k * 3 + 1] = c[1]
            colors[k * 3 + 2] = c[2]
            k++
        }

        // Publish positions before indices so a concurrent pick() never reads
        // an index list longer than the position array.
        satPositions = positions
        satColors = colors
        visibleIndices = indices
        satCount = visible

        satVbo = upload(satVbo, positions)
        satColorVbo = upload(satColorVbo, colors)
    }

    private fun colorFor(o: SatObject, isSelected: Boolean): FloatArray {
        if (lightTheme) {
            return when {
                isSelected -> floatArrayOf(0.00f, 0.55f, 0.35f)
                o.isIss -> floatArrayOf(0.72f, 0.42f, 0.00f)
                o.type.contains("PAYLOAD", true) -> floatArrayOf(0.05f, 0.28f, 0.60f)
                o.type.contains("ROCKET", true) -> floatArrayOf(0.60f, 0.25f, 0.05f)
                o.type.contains("DEBRIS", true) -> floatArrayOf(0.28f, 0.32f, 0.40f)
                else -> floatArrayOf(0.15f, 0.35f, 0.62f)
            }
        }
        return when {
            isSelected -> floatArrayOf(0.10f, 0.95f, 0.62f)
            o.isIss -> floatArrayOf(1.00f, 0.86f, 0.35f)
            o.type.contains("PAYLOAD", true) -> floatArrayOf(0.45f, 0.80f, 1.00f)
            o.type.contains("ROCKET", true) -> floatArrayOf(1.00f, 0.62f, 0.36f)
            o.type.contains("DEBRIS", true) -> floatArrayOf(0.58f, 0.62f, 0.74f)
            else -> floatArrayOf(0.80f, 0.87f, 1.00f)
        }
    }

    private fun applyPendingGeometry() {
        pendingTrack?.let {
            trackVbo = upload(trackVbo, it)
            trackCount = it.size / 3
            pendingTrack = null
        }
        pendingObserver?.let {
            markerVbo = upload(markerVbo, it)
            markerCount = 1
            pendingObserver = null
        }
    }

    private fun buildBorders() {
        val points = ArrayList<Float>(12000)
        try {
            context.assets.open("borders.txt").bufferedReader().useLines { lines ->
                for (line in lines) {
                    val tokens = line.trim().split(' ')
                    var prevLat = Double.NaN
                    var prevLon = Double.NaN
                    for (token in tokens) {
                        val comma = token.indexOf(',')
                        if (comma <= 0) continue
                        val lon = token.substring(0, comma).toDoubleOrNull() ?: continue
                        val lat = token.substring(comma + 1).toDoubleOrNull() ?: continue
                        if (!prevLat.isNaN()) {
                            appendRenderPoint(points, prevLat, prevLon)
                            appendRenderPoint(points, lat, lon)
                        }
                        prevLat = lat
                        prevLon = lon
                    }
                }
            }
        } catch (e: Exception) {
            // no borders asset - the globe still works
        }
        if (points.isNotEmpty()) {
            val data = points.toFloatArray()
            bordersCount = data.size / 3
            bordersVbo = upload(bordersVbo, data)
        }
    }

    private fun appendRenderPoint(out: ArrayList<Float>, latDeg: Double, lonDeg: Double) {
        val lat = Math.toRadians(latDeg)
        val lon = Math.toRadians(lonDeg)
        val r = 1.0015f
        out.add((cos(lat) * sin(lon)).toFloat() * r)
        out.add(sin(lat).toFloat() * r)
        out.add((cos(lat) * cos(lon)).toFloat() * r)
    }

    private fun drawBorders() {
        if (bordersCount == 0) return
        GLES20.glUseProgram(pointProgram)
        GLES20.glUniformMatrix4fv(uPointMvp, 1, false, mvp, 0)
        GLES20.glUniform1f(uPointSize, 1f)
        GLES20.glUniform1f(uPointAlpha, 0.55f)
        GLES20.glDisableVertexAttribArray(aPointColor)
        val c = if (lightTheme) 0.25f else 0.82f
        GLES20.glVertexAttrib3f(aPointColor, c, c, c)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, bordersVbo)
        GLES20.glEnableVertexAttribArray(aPointPos)
        GLES20.glVertexAttribPointer(aPointPos, 3, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glLineWidth(1.2f)
        GLES20.glDrawArrays(GLES20.GL_LINES, 0, bordersCount)
        GLES20.glDisableVertexAttribArray(aPointPos)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun drawTrack() {
        if (trackCount < 2) return
        GLES20.glUseProgram(pointProgram)
        GLES20.glUniformMatrix4fv(uPointMvp, 1, false, mvp, 0)
        GLES20.glUniform1f(uPointSize, 1f)
        GLES20.glUniform1f(uPointAlpha, 1f)
        GLES20.glDisableVertexAttribArray(aPointColor)
        GLES20.glVertexAttrib3f(aPointColor, accentColor[0], accentColor[1], accentColor[2])
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, trackVbo)
        GLES20.glEnableVertexAttribArray(aPointPos)
        GLES20.glVertexAttribPointer(aPointPos, 3, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glLineWidth(2f)
        GLES20.glDrawArrays(GLES20.GL_LINE_STRIP, 0, trackCount)
        GLES20.glDisableVertexAttribArray(aPointPos)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun drawObserverMarker() {
        if (markerCount == 0) return
        GLES20.glUseProgram(pointProgram)
        GLES20.glUniformMatrix4fv(uPointMvp, 1, false, mvp, 0)
        GLES20.glUniform1f(uPointSize, 14f * densityScale)
        GLES20.glUniform1f(uPointAlpha, 1f)
        GLES20.glDisableVertexAttribArray(aPointColor)
        GLES20.glVertexAttrib3f(aPointColor, accentColor[0], accentColor[1], accentColor[2])
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, markerVbo)
        GLES20.glEnableVertexAttribArray(aPointPos)
        GLES20.glVertexAttribPointer(aPointPos, 3, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, 1)
        GLES20.glDisableVertexAttribArray(aPointPos)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun drawSatellites() {
        if (satCount == 0) return
        GLES20.glUseProgram(pointProgram)
        GLES20.glUniformMatrix4fv(uPointMvp, 1, false, mvp, 0)
        GLES20.glUniform1f(uPointSize, (if (lightTheme) 3.6f else 3.2f) * densityScale)
        GLES20.glUniform1f(uPointAlpha, 1f)

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, satVbo)
        GLES20.glEnableVertexAttribArray(aPointPos)
        GLES20.glVertexAttribPointer(aPointPos, 3, GLES20.GL_FLOAT, false, 0, 0)

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, satColorVbo)
        GLES20.glEnableVertexAttribArray(aPointColor)
        GLES20.glVertexAttribPointer(aPointColor, 3, GLES20.GL_FLOAT, false, 0, 0)

        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, satCount)

        GLES20.glDisableVertexAttribArray(aPointPos)
        GLES20.glDisableVertexAttribArray(aPointColor)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    // ------------------------------------------------------------------ earth

    private fun drawEarth() {
        GLES20.glUseProgram(earthProgram)
        GLES20.glUniformMatrix4fv(uEarthMvp, 1, false, mvp, 0)
        GLES20.glUniform3f(uEarthLight, 0.72f, 0.38f, 0.58f)
        GLES20.glUniform3f(uEarthCam, eye[0], eye[1], eye[2])
        GLES20.glUniformMatrix4fv(uEarthModel, 1, false, rot, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, earthTexture)
        GLES20.glUniform1i(uEarthTex, 0)

        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_BACK)
        bindSphere()
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, sphereIndexCount, GLES20.GL_UNSIGNED_SHORT, 0)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
    }

    private fun drawGlow() {
        GLES20.glUseProgram(glowProgram)
        GLES20.glUniformMatrix4fv(uGlowMvp, 1, false, mvp, 0)
        GLES20.glUniform3f(uGlowCam, eye[0], eye[1], eye[2])
        GLES20.glUniform3f(uGlowColor, glowColor[0], glowColor[1], glowColor[2])
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE)
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glCullFace(GLES20.GL_FRONT)

        bindSphere()
        Matrix.scaleM(mvp, 0, 1.035f, 1.035f, 1.035f)
        GLES20.glUniformMatrix4fv(uGlowMvp, 1, false, mvp, 0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, sphereIndexCount, GLES20.GL_UNSIGNED_SHORT, 0)

        Matrix.scaleM(mvp, 0, 1f / 1.035f, 1f / 1.035f, 1f / 1.035f)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
    }

    private fun drawStars() {
        if (starCount == 0) return
        GLES20.glUseProgram(pointProgram)
        GLES20.glUniformMatrix4fv(uPointMvp, 1, false, mvpNoModel, 0)
        GLES20.glUniform1f(uPointSize, 1.6f * densityScale)
        GLES20.glUniform1f(uPointAlpha, 1f)
        GLES20.glDepthMask(false)

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, starVbo)
        GLES20.glEnableVertexAttribArray(aPointPos)
        GLES20.glVertexAttribPointer(aPointPos, 3, GLES20.GL_FLOAT, false, 0, 0)
        GLES20.glDisableVertexAttribArray(aPointColor)
        GLES20.glVertexAttrib3f(aPointColor, starColor[0], starColor[1], starColor[2])

        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, starCount)

        GLES20.glDisableVertexAttribArray(aPointPos)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glDepthMask(true)
    }

    // ---------------------------------------------------------------- buffers

    private fun bindSphere() {
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, sphereVbo)
        GLES20.glEnableVertexAttribArray(aEarthPos)
        GLES20.glVertexAttribPointer(aEarthPos, 3, GLES20.GL_FLOAT, false, 32, 0)
        GLES20.glEnableVertexAttribArray(aEarthNormal)
        GLES20.glVertexAttribPointer(aEarthNormal, 3, GLES20.GL_FLOAT, false, 32, 12)
        GLES20.glEnableVertexAttribArray(aEarthUv)
        GLES20.glVertexAttribPointer(aEarthUv, 2, GLES20.GL_FLOAT, false, 32, 24)

        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, sphereIbo)

        if (aGlowPos >= 0) {
            GLES20.glEnableVertexAttribArray(aGlowPos)
            GLES20.glVertexAttribPointer(aGlowPos, 3, GLES20.GL_FLOAT, false, 32, 0)
            GLES20.glEnableVertexAttribArray(aGlowNormal)
            GLES20.glVertexAttribPointer(aGlowNormal, 3, GLES20.GL_FLOAT, false, 32, 12)
        }
    }

    private fun buildSphere(radius: Float, rings: Int, segments: Int) {
        val vertexCount = (rings + 1) * (segments + 1)
        val data = FloatArray(vertexCount * 8)
        var p = 0
        for (i in 0..rings) {
            val lat = Math.toRadians(90.0 - 180.0 * i / rings)
            val cosLat = cos(lat)
            val sinLat = sin(lat)
            for (j in 0..segments) {
                val lon = Math.toRadians(-180.0 + 360.0 * j / segments)
                val x = (cosLat * sin(lon)).toFloat()
                val y = sinLat.toFloat()
                val z = (cosLat * cos(lon)).toFloat()
                data[p++] = x * radius
                data[p++] = y * radius
                data[p++] = z * radius
                data[p++] = x
                data[p++] = y
                data[p++] = z
                data[p++] = j.toFloat() / segments
                data[p++] = i.toFloat() / rings
            }
        }

        val indices = ShortArray(rings * segments * 6)
        var q = 0
        for (i in 0 until rings) {
            for (j in 0 until segments) {
                val a = (i * (segments + 1) + j).toShort()
                val b = (a + 1).toShort()
                val c = (a + segments + 1).toShort()
                val d = (c + 1).toShort()
                indices[q++] = a; indices[q++] = c; indices[q++] = b
                indices[q++] = b; indices[q++] = c; indices[q++] = d
            }
        }
        sphereIndexCount = indices.size
        sphereVbo = upload(sphereVbo, data)
        sphereIbo = uploadIndices(sphereIbo, indices)
    }

    private fun buildStars(count: Int) {
        val rnd = java.util.Random(7)
        val data = FloatArray(count * 3)
        for (i in 0 until count) {
            val u = rnd.nextDouble() * 2.0 - 1.0
            val theta = rnd.nextDouble() * Math.PI * 2.0
            val s = Math.sqrt(1.0 - u * u)
            val radius = 90.0
            data[i * 3] = (s * Math.cos(theta) * radius).toFloat()
            data[i * 3 + 1] = (u * radius).toFloat()
            data[i * 3 + 2] = (s * Math.sin(theta) * radius).toFloat()
        }
        starCount = count
        starVbo = upload(starVbo, data)
    }

    private fun upload(existing: Int, data: FloatArray): Int {
        val buffer = ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(data).position(0)
        var id = existing
        if (id == 0) {
            val ids = IntArray(1)
            GLES20.glGenBuffers(1, ids, 0)
            id = ids[0]
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, id)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.size * 4, buffer, GLES20.GL_DYNAMIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        return id
    }

    private fun uploadIndices(existing: Int, data: ShortArray): Int {
        val buffer = ByteBuffer.allocateDirect(data.size * 2)
            .order(ByteOrder.nativeOrder()).asShortBuffer()
        buffer.put(data).position(0)
        var id = existing
        if (id == 0) {
            val ids = IntArray(1)
            GLES20.glGenBuffers(1, ids, 0)
            id = ids[0]
        }
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, id)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, data.size * 2, buffer, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        return id
    }

    private fun loadTexture(asset: String): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        val id = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        try {
            val bitmap: Bitmap = context.assets.open(asset).use { BitmapFactory.decodeStream(it) }
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bitmap, 0)
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            bitmap.recycle()
        } catch (e: Exception) {
            val fallback = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            fallback.eraseColor(0xFF1B3D6B.toInt())
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, fallback, 0)
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            fallback.recycle()
        }
        return id
    }

    private fun buildProgram(vs: String, fs: String): Int {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, v)
        GLES20.glAttachShader(program, f)
        GLES20.glLinkProgram(program)
        val status = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            throw IllegalStateException("program link failed: $log")
        }
        return program
    }

    private fun compile(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            throw IllegalStateException("shader compile failed: $log")
        }
        return shader
    }

    companion object {
        private const val ROTATE_RADIANS_PER_PIXEL = 0.004f

        const val FILTER_ALL = 0
        const val FILTER_ISS = 1
        const val FILTER_STARLINK = 2

        private const val EARTH_VS = """
            uniform mat4 uMVP;
            uniform mat4 uModel;
            attribute vec3 aPos;
            attribute vec3 aNormal;
            attribute vec2 aUv;
            varying vec2 vUv;
            varying vec3 vNormal;
            varying vec3 vWorld;
            void main() {
                vUv = aUv;
                vNormal = mat3(uModel) * aNormal;
                vWorld = (uModel * vec4(aPos, 1.0)).xyz;
                gl_Position = uMVP * vec4(aPos, 1.0);
            }
        """

        private const val EARTH_FS = """
            precision mediump float;
            uniform sampler2D uTex;
            uniform vec3 uLightDir;
            uniform vec3 uCamPos;
            varying vec2 vUv;
            varying vec3 vNormal;
            varying vec3 vWorld;
            void main() {
                vec3 n = normalize(vNormal);
                vec3 l = normalize(uLightDir);
                float diffuse = max(dot(n, l), 0.0);
                vec3 base = texture2D(uTex, vUv).rgb;
                // Gentle light so deserts and ice do not clip to white.
                vec3 color = base * (0.38 + 0.62 * diffuse);
                vec3 viewDir = normalize(uCamPos - vWorld);
                float rim = pow(1.0 - max(dot(n, viewDir), 0.0), 3.5);
                color += vec3(0.08, 0.26, 0.55) * rim * 0.55;
                gl_FragColor = vec4(color, 1.0);
            }
        """

        private const val GLOW_VS = """
            uniform mat4 uMVP;
            attribute vec3 aPos;
            attribute vec3 aNormal;
            varying vec3 vNormal;
            varying vec3 vWorld;
            void main() {
                vNormal = aNormal;
                vWorld = aPos;
                gl_Position = uMVP * vec4(aPos, 1.0);
            }
        """

        private const val GLOW_FS = """
            precision mediump float;
            uniform vec3 uCamPos;
            uniform vec3 uColor;
            varying vec3 vNormal;
            varying vec3 vWorld;
            void main() {
                vec3 n = normalize(vNormal);
                vec3 viewDir = normalize(uCamPos - vWorld);
                float rim = pow(1.0 - max(dot(n, viewDir), 0.0), 2.2);
                gl_FragColor = vec4(uColor, rim * 0.55);
            }
        """

        private const val POINT_VS = """
            uniform mat4 uMVP;
            uniform float uSize;
            attribute vec3 aPos;
            attribute vec3 aColor;
            varying vec3 vColor;
            void main() {
                vColor = aColor;
                gl_Position = uMVP * vec4(aPos, 1.0);
                gl_PointSize = uSize;
            }
        """

        private const val POINT_FS = """
            precision mediump float;
            uniform float uAlpha;
            varying vec3 vColor;
            void main() {
                gl_FragColor = vec4(vColor, uAlpha);
            }
        """
    }
}
