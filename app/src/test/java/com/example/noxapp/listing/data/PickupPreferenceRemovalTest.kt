// Verifies removed pickup-preference writes and profile fields remain absent.

package com.example.noxapp.listing.data

import com.example.noxapp.profile.UserProfile
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Guards the removal of the saved pickup-preference feature: the repo must not regrow write
 * paths for a preference nothing reads anymore, and the profile model must not carry its
 * fields. Reflection is the point here: the assertions are about members being absent, and
 * absent members cannot be referenced at compile time.
 */
class PickupPreferenceRemovalTest {
    @Test
    fun listingRepoDoesNotExposePreferenceWrites() {
        val methods = ListingRepo::class.java.methods.map { it.name }

        assertFalse(methods.contains("saveGeoPreference"))
        assertFalse(methods.contains("clearGeoPreference"))
    }

    @Test
    fun userProfileDoesNotCarryPreferredLocationFields() {
        val fields = UserProfile::class.java.declaredFields.map { it.name }

        assertFalse(fields.contains("preferredLat"))
        assertFalse(fields.contains("preferredLng"))
        assertFalse(fields.contains("preferredRadiusKm"))
    }
}
