package com.spacetracker.threed

import android.os.Bundle
import android.view.Gravity
import android.widget.*
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import androidx.appcompat.app.AppCompatActivity
import okhttp3.*
import org.json.JSONArray
import java.io.IOException

class MainActivity : AppCompatActivity() {
    private val client = OkHttpClient()
    private lateinit var list: LinearLayout
    private lateinit var progress: ProgressBar
    private lateinit var count: TextView
    private var selected = "stations"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        list = findViewById(R.id.list); progress = findViewById(R.id.progress); count = findViewById(R.id.count)
        findViewById<Button>(R.id.btnAll).setOnClickListener { load("stations") }
        findViewById<Button>(R.id.btnIss).setOnClickListener { load("stations", "ISS (ZARYA)") }
        findViewById<Button>(R.id.btnStarlink).setOnClickListener { load("starlink") }
        load("stations")
    }

    private fun load(group: String, filter: String? = null) {
        selected = group; progress.visibility = android.view.View.VISIBLE; list.removeAllViews()
        count.text = getString(R.string.fetching)
        val url = if (group == "starlink") "https://celestrak.org/NORAD/elements/gp.php?GROUP=starlink&FORMAT=json"
                  else "https://celestrak.org/NORAD/elements/gp.php?GROUP=stations&FORMAT=json"
        val request = Request.Builder().url(url).build()
        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = runOnUiThread {
                progress.visibility = android.view.View.GONE; count.text = getString(R.string.offline)
                addRow(getString(R.string.load_failed_title), getString(R.string.load_failed_sub))
            }
            override fun onResponse(call: Call, response: Response) {
                val body = response.body?.string().orEmpty()
                runOnUiThread {
                    progress.visibility = android.view.View.GONE
                    if (!response.isSuccessful) {
                        count.text = getString(R.string.data_unavailable)
                        addRow(getString(R.string.service_unavailable), getString(R.string.retry_later))
                        return@runOnUiThread
                    }
                    try {
                        val arr = JSONArray(body); count.text = getString(R.string.objects_count, arr.length())
                        var shown = 0
                        for (i in 0 until arr.length()) {
                            val o = arr.getJSONObject(i)
                            val name = o.optString("OBJECT_NAME", getString(R.string.unknown_object))
                            if (filter == null || name.contains(filter, true)) {
                                addRow(
                                    name,
                                    getString(
                                        R.string.row_subtitle,
                                        o.optString("NORAD_CAT_ID", "—"),
                                        o.optString("OBJECT_TYPE", getString(R.string.default_object_type))
                                    )
                                )
                                shown++; if (shown >= 35) break
                            }
                        }
                        if (shown == 0) addRow(getString(R.string.no_match_title), getString(R.string.no_match_sub))
                    } catch (_: Exception) {
                        count.text = getString(R.string.data_error)
                        addRow(getString(R.string.read_failed_title), getString(R.string.read_failed_sub))
                    }
                }
            }
        })
    }

    private fun addRow(title: String, subtitle: String) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(16, 14, 16, 14)
            background = GradientDrawable().apply { setColor(Color.rgb(18,27,48)); cornerRadius = 42f; setStroke(1, Color.rgb(38,55,84)) }
        }
        val icon = TextView(this).apply { text = "✦"; textSize = 22f; setTextColor(Color.rgb(0,212,255)); gravity = Gravity.CENTER; layoutParams = LinearLayout.LayoutParams(42,42) }
        val textBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(12,0,0,0) }
        val t = TextView(this).apply { text = title; textSize = 14f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.WHITE) }
        val s = TextView(this).apply { text = subtitle; textSize = 11f; setTextColor(Color.rgb(145,160,189)); setPadding(0,5,0,0) }
        textBox.addView(t); textBox.addView(s); card.addView(icon); card.addView(textBox)
        val lp = LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = 9; list.addView(card, lp)
    }
}
