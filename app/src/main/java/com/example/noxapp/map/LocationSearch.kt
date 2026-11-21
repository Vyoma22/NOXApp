// Resolves place searches and pickup labels through Android's geocoder off the main thread.

package com.example.noxapp.map

import android.content.Context
import android.location.Address
import android.location.Geocoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/**
 * Thin wrapper around Android's Geocoder for the map's place search and pickup-address lookup.
 * The synchronous geocoder APIs are deprecated but still the simplest option; the deprecation
 * is suppressed and the blocking work is moved to Dispatchers.IO so the main thread never waits.
 */
object LocationSearch {
    /** The geocoder blocks, so a caller's timeout bounds the wait, not the lookup itself. */
    @Suppress("DEPRECATION")
    suspend fun find(context: Context, query: String): List<Address> {
        if (!Geocoder.isPresent()) throw IOException("Geocoder unavailable")
        // The Geocoder needs only the application context during its blocking lookup.
        val geocoder = Geocoder(context.applicationContext, Locale.getDefault())
        val addresses = withContext(Dispatchers.IO) {
            geocoder.getFromLocationName(query, 5).orEmpty()
        }
        // Drop results the map cannot place, and dedupe: the geocoder sometimes returns the
        // same coordinates under several address spellings.
        return addresses.filter { it.hasLatitude() && it.hasLongitude() }
            .distinctBy { it.latitude to it.longitude }
    }

    /** Turns the pin's coordinates into a human-readable pickup label. */
    @Suppress("DEPRECATION")
    suspend fun reverse(context: Context, latitude: Double, longitude: Double): String? {
        // No geocoder service yields no label; lookup failures can still throw from the IO block.
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context.applicationContext, Locale.getDefault())
        val addresses = withContext(Dispatchers.IO) {
            geocoder.getFromLocation(latitude, longitude, 1).orEmpty()
        }
        return addresses.firstOrNull()?.getAddressLine(0)
    }
}
