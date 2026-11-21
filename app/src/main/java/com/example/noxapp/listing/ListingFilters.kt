// Defines Browse filter options and applies in-memory listing matching, distance, and sorting.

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
    // MAX_VALUE makes the top band unbounded without needing a special case in contains().
    OVER_100("$100+", 100.0, Double.MAX_VALUE);

    fun contains(price: Double): Boolean =
        if (minInclusive == maxExclusive) {
            // A zero-width band means "exactly free"; negative prices are treated as no cost too.
            price <= 0.0
        } else {
            // Half-open [min, max): each band owns its lower bound, so a $25 item lands in
            // exactly one bracket instead of matching both neighbours.
            minInclusive <= price && price < maxExclusive
        }
}

/** Orderings offered by the Browse sort control. NEAREST needs a centre point to measure from. */
enum class SortOption { NEWEST, PRICE_LOW, PRICE_HIGH, NEAREST }

/**
 * One immutable snapshot of the Browse filter panel. A null facet means "no constraint", so an
 * untouched panel filters nothing. Centre and radius travel together: a radius without a centre
 * point cannot be applied.
 */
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

/**
 * Pure filter and sort logic for the Browse screen, kept out of the Activity so it can be unit
 * tested on the JVM. Matching runs in memory because Firestore cannot do case-insensitive
 * substring search or combine all these facets in one query without bespoke composite indexes.
 */
object ListingFilters {
    /** Uses the same WGS84 distance the map's radius circle is drawn with. */
    fun distanceKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        // Location.distanceBetween measures along the WGS84 ellipsoid rather than a flat-plane
        // approximation, so results agree with the radius circle on the map. The Android API
        // answers metres through an out-parameter array; one element is all we need.
        val meters = FloatArray(1)
        Location.distanceBetween(lat1, lng1, lat2, lng2, meters)
        return meters[0] / 1000.0
    }

    fun matches(listing: Listing, filters: BrowseFilters): Boolean {
        // Substring search over title and description happens here because Firestore has no
        // "contains" query; the feed is already loaded, so an in-memory scan is cheap.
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
        // Distance filtering only applies when all three values are present and the radius is
        // positive; otherwise the user never enabled it. This is the last check, so a listing
        // inside the radius can return true immediately. CampusLocations supplies coordinates
        // for legacy listings that never stored their own.
        if (centerLat != null && centerLng != null && radiusKm != null && radiusKm > 0.0) {
            val (latitude, longitude) = CampusLocations.resolve(listing)
            return distanceKm(centerLat, centerLng, latitude, longitude) <= radiusKm
        }

        return true
    }

    fun apply(listings: List<Listing>, filters: BrowseFilters): List<Listing> {
        val filtered = listings.filter { matches(it, filters) }
        // Price sorts break ties by newest first so equal-priced listings keep a stable,
        // sensible order instead of whatever order the feed happened to arrive in.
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
                    // No centre means no distance to measure; fall back to the default ordering
                    // rather than sorting by a meaningless value.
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
