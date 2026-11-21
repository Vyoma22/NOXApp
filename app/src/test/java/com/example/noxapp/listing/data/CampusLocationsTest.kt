// Verifies stored listing coordinates take precedence and missing pins use campus fallbacks.

package com.example.noxapp.listing.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Coordinate fallback for listings written before map pins existed: their Firestore documents
 * have no latitude/longitude, so the model defaults them to zero. resolve() turns those zeros
 * into campus coordinates chosen by the pickup label, keeping old listings inside radius
 * searches and on the map. A stored non-zero pin always wins, and a single zero coordinate
 * counts as missing because (0, lng) or (lat, 0) is ocean, not a campus.
 */
class CampusLocationsTest {
    @Test
    fun listingCoordinatesDefaultToZeroForExistingDocuments() {
        val listing = Listing()

        assertEquals(0.0, listing.latitude, 0.0)
        assertEquals(0.0, listing.longitude, 0.0)
    }

    @Test
    fun nonZeroCoordinatesAreReturnedUnchangedInsteadOfCampusFallback() {
        for (pickupLocation in listOf("Durham College", "Ontario Tech")) {
            val listing = Listing(
                pickupLocation = pickupLocation,
                latitude = -33.865143,
                longitude = 151.2099
            )

            assertEquals(-33.865143 to 151.2099, CampusLocations.resolve(listing))
        }
    }

    @Test
    fun zeroCoordinatesResolveDurhamSubstringIgnoringCase() {
        assertEquals(43.9430812 to -78.8967816, CampusLocations.DURHAM_COLLEGE)
        for (pickupLocation in listOf("Durham College", "Meet at DURHAM north campus", "durham")) {
            assertEquals(
                pickupLocation,
                43.9430812 to -78.8967816,
                CampusLocations.resolve(Listing(pickupLocation = pickupLocation))
            )
        }
    }

    @Test
    fun zeroCoordinatesResolveAnyOtherLocationToOntarioTech() {
        assertEquals(43.9483414 to -78.8982025, CampusLocations.ONTARIO_TECH)
        for (pickupLocation in listOf("Ontario Tech (North Campus)", "Library", "", "Unknown campus")) {
            assertEquals(
                pickupLocation,
                43.9483414 to -78.8982025,
                CampusLocations.resolve(Listing(pickupLocation = pickupLocation))
            )
        }
    }

    @Test
    fun singleZeroCoordinateTriggersCompleteCampusFallback() {
        for ((latitude, longitude) in listOf(0.0 to -79.0, 44.0 to 0.0)) {
            assertEquals(
                43.9430812 to -78.8967816,
                CampusLocations.resolve(Listing(
                    pickupLocation = "Durham College",
                    latitude = latitude,
                    longitude = longitude
                ))
            )
            assertEquals(
                43.9483414 to -78.8982025,
                CampusLocations.resolve(Listing(
                    pickupLocation = "Unknown",
                    latitude = latitude,
                    longitude = longitude
                ))
            )
        }
    }
}
