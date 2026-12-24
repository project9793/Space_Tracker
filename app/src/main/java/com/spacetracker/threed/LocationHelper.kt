package com.spacetracker.threed

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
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

    /** True when GPS or network location is switched on in the system settings. */
    fun locationServicesEnabled(): Boolean {
        val lm = manager() ?: return false
        return try {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (e: Exception) {
            false
        }
    }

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
     * Listens to every enabled provider until the first fix arrives or [timeoutMs]
     * passes. [onFix] is called exactly once, on the main thread, with null on timeout.
     * Returns a function that cancels the request.
     */
    fun requestFix(timeoutMs: Long = 30000L, onFix: (Location?) -> Unit): () -> Unit {
        val lm = manager()
        if (lm == null) {
            onFix(null)
            return {}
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
            return {}
        }

        val handler = Handler(Looper.getMainLooper())
        val delivered = AtomicBoolean(false)
        val listeners = ArrayList<Pair<String, LocationListener>>()
        var best: Location? = null

        fun stopListening() {
            for ((provider, listener) in listeners) {
                try { lm.removeUpdates(listener) } catch (_: Exception) {}
            }
            listeners.clear()
            handler.removeCallbacksAndMessages(null)
        }

        fun deliver(location: Location?) {
            if (delivered.compareAndSet(false, true)) {
                stopListening()
                onFix(location)
            }
        }

        fun consider(location: Location) {
            val current = best
            if (current == null || location.accuracy < current.accuracy) best = location
            // Good enough to stop: a GPS-quality fix.
            if (location.hasAccuracy() && location.accuracy <= 30f) deliver(best)
        }

        for (provider in providers) {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    consider(location)
                }

                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
                @Deprecated("Required by LocationListener")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            }
            try {
                lm.requestLocationUpdates(provider, 1000L, 0f, listener, Looper.getMainLooper())
                listeners.add(provider to listener)
            } catch (e: SecurityException) {
                // keep trying the other providers
            }
        }

        // On timeout hand back the best fix collected so far (or null).
        handler.postDelayed({ deliver(best) }, timeoutMs)
        return { stopListening() }
    }
}
