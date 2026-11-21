// Supplies campus coordinates and fallback locations for listing pins.

package com.example.noxapp.listing.data

/**
 * Fixed campus coordinates shared by the map, the distance filter and the detail sheet.
 * Having one source means a listing without stored coordinates still lands on the right
 * campus everywhere it appears.
 */
object CampusLocations {
    val ONTARIO_TECH: Pair<Double, Double> = 43.9483414 to -78.8982025
    val DURHAM_COLLEGE: Pair<Double, Double> = 43.9430812 to -78.8967816

    /** Coordinates a listing should be shown at: its own pin, or its campus as a fallback. */
    fun resolve(listing: Listing): Pair<Double, Double> =
        // (0, 0) is the model's "unset" default, not a real pickup spot (it is ocean off
        // Africa), so treat it as missing and fall back to the school named in the text.
        if (listing.latitude != 0.0 && listing.longitude != 0.0) {
            listing.latitude to listing.longitude
        } else {
            forSchool(listing.pickupLocation)
        }

    /** Default map centre for a student's school, so Durham users do not land across the street. */
    fun forSchool(school: String?): Pair<Double, Double> =
        if (school?.contains("durham", ignoreCase = true) == true) DURHAM_COLLEGE else ONTARIO_TECH
}
