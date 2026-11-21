package com.example.noxapp.listing

import android.location.Location
import com.example.noxapp.listing.data.CampusLocations
import com.example.noxapp.listing.data.Listing

/**
 * Price brackets offered by the Browse filter.
 *
 * The Free entry is a zero-width band ([minInclusive] == [maxExclusive]); [contains] treats it as
 * "no cost", so free listings match regardless of the normal half-open range rule.
 */
enum class PriceRange(val label: String, val minInclusive: Double, val maxExclusive: Double) {
    FREE("Free", 0.0, 0.0),
    UNDER_25("Under $25", 0.0, 25.0),
    FROM_25_TO_50("$25 - $50", 25.0, 50.0),
    FROM_50_TO_100("$50 - $100", 50.0, 100.0),
    OVER_100("$100+", 100.0, Double.MAX_VALUE);

    fun contains(price: Double): Boolean =
        if (minInclusive == maxExclusive) {
            // A zero-width band means "exactly free"; negative prices are treated as no cost too.
            price <= 0.0
        } else {
            minInclusive <= price && price < maxExclusive
        }
}

enum class SortOption { NEWEST, PRICE_LOW, PRICE_HIGH, NEAREST }

data class BrowseFilters(
    val query: String = "",
    val category: String? = null,
    val priceRange: PriceRange? = null,
    val condition: String? = null,
    val centerLat: Double? = null,
    val centerLng: Double? = null,
    val radiusKm: Double? = null,
    val sort: SortOption = SortOption.NEWEST
)

object ListingFilters {
    /** Uses the same WGS84 distance the map's radius circle is drawn with. */
    fun distanceKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val meters = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, meters)
        return meters[0] / 1000.0
    }

    fun matches(listing: Listing, filters: BrowseFilters): Boolean {
        val query = filters.query.trim()
        if (query.isNotEmpty() &&
            !listing.title.contains(query, ignoreCase = true) &&
            !listing.description.contains(query, ignoreCase = true)
        ) {
            return false
        }

        val category = filters.category
        if (category != null && !listing.category.equals(category, ignoreCase = true)) {
            return false
        }

        val priceRange = filters.priceRange
        if (priceRange != null && !priceRange.contains(listing.price)) {
            return false
        }

        val condition = filters.condition
        if (condition != null && !listing.condition.equals(condition, ignoreCase = true)) {
            return false
        }

        val centerLat = filters.centerLat
        val centerLng = filters.centerLng
        val radiusKm = filters.radiusKm
        if (centerLat != null && centerLng != null && radiusKm != null && radiusKm > 0.0) {
            val (latitude, longitude) = CampusLocations.resolve(listing)
            return distanceKm(centerLat, centerLng, latitude, longitude) <= radiusKm
        }

        return true
    }

    fun apply(listings: List<Listing>, filters: BrowseFilters): List<Listing> {
        val filtered = listings.filter { matches(it, filters) }
        return when (filters.sort) {
            SortOption.NEWEST -> filtered.sortedByDescending { it.createdAt }
            SortOption.PRICE_LOW -> filtered.sortedWith(
                compareBy<Listing> { it.price }.thenByDescending { it.createdAt }
            )
            SortOption.PRICE_HIGH -> filtered.sortedWith(
                compareByDescending<Listing> { it.price }.thenByDescending { it.createdAt }
            )
            SortOption.NEAREST -> {
                val lat = filters.centerLat
                val lng = filters.centerLng
                if (lat == null || lng == null) {
                    filtered.sortedByDescending { it.createdAt }
                } else {
                    filtered.sortedBy {
                        val (listingLat, listingLng) = CampusLocations.resolve(it)
                        distanceKm(lat, lng, listingLat, listingLng)
                    }
                }
            }
        }
    }
}
