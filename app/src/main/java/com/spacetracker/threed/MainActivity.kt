package com.spacetracker.threed

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MainActivity : AppCompatActivity() {

    private lateinit var globeView: android.opengl.GLSurfaceView
    private lateinit var renderer: GlobeRenderer
    private lateinit var repository: SatelliteRepository
    private lateinit var countView: TextView
    private lateinit var hintView: TextView
    private lateinit var progress: ProgressBar
    private lateinit var errorCard: LinearLayout
    private lateinit var errorMessage: TextView
    private lateinit var chipAll: Button
    private lateinit var chipIss: Button
    private lateinit var chipStarlink: Button

    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            renderer.setSnapshot(repository.snapshot)
            val snap = repository.snapshot
            if (snap != null) {
                progress.visibility = View.GONE
                hintView.visibility = View.VISIBLE
                val suffix = if (repository.usingCache) " · " + getString(R.string.status_cached) else ""
                countView.text = getString(R.string.objects_count, snap.count) + suffix
            }
            handler.postDelayed(this, 1000L)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        globeView = findViewById(R.id.globe)
        countView = findViewById(R.id.count)
        hintView = findViewById(R.id.hint)
        progress = findViewById(R.id.progress)
        errorCard = findViewById(R.id.errorCard)
        errorMessage = findViewById(R.id.errorMessage)
        chipAll = findViewById(R.id.chipAll)
        chipIss = findViewById(R.id.chipIss)
        chipStarlink = findViewById(R.id.chipStarlink)

        renderer = GlobeRenderer(this)
        globeView.setEGLContextClientVersion(2)
        globeView.setRenderer(renderer)
        globeView.renderMode = android.opengl.GLSurfaceView.RENDERMODE_CONTINUOUSLY

        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                renderer.distance = (renderer.distance / detector.scaleFactor).coerceIn(1.25f, 14f)
                return true
            }
        })

        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                if (scaleDetector.isInProgress) return false
                renderer.yaw -= dx * 0.006f
                renderer.pitch = (renderer.pitch + dy * 0.006f).coerceIn(-1.45f, 1.45f)
                return true
            }

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val index = renderer.pick(e.x, e.y)
                if (index >= 0) showDetail(index)
                return true
            }
        })

        globeView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            gestureDetector.onTouchEvent(event)
            true
        }

        chipAll.setOnClickListener { applyFilter(GlobeRenderer.FILTER_ALL) }
        chipIss.setOnClickListener { applyFilter(GlobeRenderer.FILTER_ISS) }
        chipStarlink.setOnClickListener { applyFilter(GlobeRenderer.FILTER_STARLINK) }
        applyFilter(GlobeRenderer.FILTER_ALL)

        findViewById<Button>(R.id.btnRetry).setOnClickListener { startLoad() }

        repository = SatelliteRepository(this)
        startLoad()
    }

    private fun startLoad() {
        errorCard.visibility = View.GONE
        progress.visibility = View.VISIBLE
        countView.text = getString(R.string.count_loading)
        repository.load(
            onReady = { size ->
                runOnUiThread {
                    progress.visibility = View.GONE
                    errorCard.visibility = View.GONE
                    renderer.setData(repository.objects, repository.snapshot)
                    countView.text = getString(R.string.objects_count, size)
                }
            },
            onError = { message ->
                runOnUiThread {
                    progress.visibility = View.GONE
                    errorCard.visibility = View.VISIBLE
                    countView.text = getString(R.string.load_failed_title)
                    errorMessage.text = getString(R.string.load_failed_sub, message)
                }
            }
        )
    }

    private fun applyFilter(filter: Int) {
        renderer.filter = filter
        styleChip(chipAll, filter == GlobeRenderer.FILTER_ALL)
        styleChip(chipIss, filter == GlobeRenderer.FILTER_ISS)
        styleChip(chipStarlink, filter == GlobeRenderer.FILTER_STARLINK)
    }

    private fun styleChip(chip: Button, active: Boolean) {
        chip.setBackgroundResource(if (active) R.drawable.chip_on else R.drawable.chip_off)
        chip.setTextColor(if (active) 0xFF04121F.toInt() else 0xFFC5D4F5.toInt())
    }

    override fun onResume() {
        super.onResume()
        globeView.onResume()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        globeView.onPause()
        handler.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        super.onDestroy()
        repository.stop()
        handler.removeCallbacksAndMessages(null)
    }

    private fun showDetail(index: Int) {
        val list = repository.objects
        if (index < 0 || index >= list.size) return
        val o = list[index]
        renderer.selected = index

        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_detail, null)
        view.findViewById<TextView>(R.id.detailName).text = o.name
        view.findViewById<TextView>(R.id.detailSubtitle).text = getString(
            R.string.detail_subtitle,
            o.intlDesignator.ifEmpty { "—" },
            o.type
        )

        val rows = view.findViewById<LinearLayout>(R.id.detailRows)
        rows.removeAllViews()

        val epochFormat = SimpleDateFormat("dd MMM yyyy HH:mm", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        addRow(rows, getString(R.string.d_norad), o.noradId.ifEmpty { "—" })
        addRow(rows, getString(R.string.d_epoch), epochFormat.format(Date(o.epochMs)) + " UTC")
        addRow(rows, getString(R.string.d_apogee), String.format(Locale.US, "%.1f km", o.apogeeKm))
        addRow(rows, getString(R.string.d_perigee), String.format(Locale.US, "%.1f km", o.perigeeKm))
        addRow(rows, getString(R.string.d_inclination), String.format(Locale.US, "%.2f°", o.inclinationDeg))
        addRow(rows, getString(R.string.d_period), String.format(Locale.US, "%.1f min", o.periodMin))

        val snap = repository.snapshot
        if (snap != null && index < snap.count) {
            addRow(rows, getString(R.string.d_altitude), String.format(Locale.US, "%.1f km", snap.geodetic[index * 3 + 2]))
            addRow(rows, getString(R.string.d_velocity), String.format(Locale.US, "%.2f km/s", snap.speedKms[index]))
            addRow(rows, getString(R.string.d_latitude), String.format(Locale.US, "%.3f°", snap.geodetic[index * 3]))
            addRow(rows, getString(R.string.d_longitude), String.format(Locale.US, "%.3f°", snap.geodetic[index * 3 + 1]))
        }

        dialog.setContentView(view)
        dialog.setOnDismissListener { renderer.selected = -1 }
        dialog.show()
    }

    private fun addRow(parent: LinearLayout, label: String, value: String) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7), 0, dp(7))
        }
        val labelView = TextView(this).apply {
            text = label
            setTextColor(0xFF91A0BD.toInt())
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valueView = TextView(this).apply {
            text = value
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 13f
            gravity = Gravity.END
        }
        row.addView(labelView)
        row.addView(valueView)
        parent.addView(row)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
