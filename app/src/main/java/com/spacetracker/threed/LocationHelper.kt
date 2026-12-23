package com.spacetracker.threed

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat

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

    /** Requests one fresh fix; the callback runs on the main thread. */
    fun requestFix(onFix: (Location?) -> Unit) {
        val lm = manager()
        if (lm == null) {
            onFix(null)
            return
        }
        val provider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (provider == null) {
            onFix(null)
            return
        }
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                try { lm.removeUpdates(this) } catch (_: SecurityException) {}
                onFix(location)
            }

            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Required by LocationListener")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        }
        try {
            lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
        } catch (e: SecurityException) {
            onFix(null)
        }
    }
}
