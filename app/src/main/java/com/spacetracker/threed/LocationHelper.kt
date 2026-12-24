package com.spacetracker.threed

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

/** Small wrapper around LocationManager — no Play Services needed. */
class LocationHelper(private val context: Context) {

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun manager(): LocationManager? =
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    /** Newest cached fix across providers, or null when the device has none yet. */
    fun lastKnown(): Location? {
        val lm = manager() ?: return null
        var best: Location? = null
        val providers = try { lm.getProviders(true) } catch (e: SecurityException) { emptyList() }
        for (provider in providers) {
            val location = try { lm.getLastKnownLocation(provider) } catch (e: SecurityException) { null } ?: continue
            if (best == null || location.time > best.time) best = location
        }
        return best
    }

    /**
     * Requests one fresh fix from every enabled provider and answers exactly once,
     * on the main thread. [onFix] gets null when no fix arrived within [timeoutMs].
     */
    fun requestFix(timeoutMs: Long = 15000L, onFix: (Location?) -> Unit) {
        val lm = manager()
        if (lm == null) {
            onFix(null)
            return
        }
        val providers = try {
            lm.getProviders(true).filter {
                it == LocationManager.GPS_PROVIDER ||
                    it == LocationManager.NETWORK_PROVIDER ||
                    it == LocationManager.PASSIVE_PROVIDER
            }
        } catch (e: SecurityException) {
            emptyList()
        }
        if (providers.isEmpty()) {
            onFix(null)
            return
        }

        val handler = Handler(Looper.getMainLooper())
        val delivered = AtomicBoolean(false)

        fun deliver(location: Location?) {
            if (delivered.compareAndSet(false, true)) {
                handler.removeCallbacksAndMessages(null)
                onFix(location)
            }
        }

        handler.postDelayed({ deliver(null) }, timeoutMs)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val signal = CancellationSignal()
            handler.postDelayed({ signal.cancel() }, timeoutMs)
            for (provider in providers) {
                try {
                    lm.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(context)) { location ->
                        if (location != null) deliver(location)
                    }
                } catch (e: SecurityException) {
                    // keep trying the other providers
                }
            }
        } else {
            for (provider in providers) {
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        try { lm.removeUpdates(this) } catch (_: SecurityException) {}
                        deliver(location)
                    }

                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                    @Deprecated("Required by LocationListener")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                }
                try {
                    lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                } catch (e: SecurityException) {
                    // keep trying the other providers
                }
            }
        }
    }
}
