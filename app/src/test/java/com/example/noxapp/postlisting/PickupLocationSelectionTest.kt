// Verifies pickup labels select matching buildings or the trailing custom entry.

package com.example.noxapp.postlisting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Edit-mode mapping of a stored pickup label onto the post form's location spinner.
 *
 * The spinner lists the campus buildings plus one trailing custom/pinned entry at index
 * buildings.size. A stored label that is blank or unknown must land on that custom entry,
 * never silently on the first building, or editing a listing would rewrite its pickup spot.
 */
class PickupLocationSelectionTest {

    // Stand-in for the campus building entries the real spinner is built from.
    private val buildings = listOf("Ontario Tech (North Campus)", "ACE", "Library")

    @Test fun matchesBuildingNameIgnoringCaseAndSpaces() {
        assertEquals(1, PickupLocationSelection.selectionFor(" ace ", buildings))
        assertEquals(2, PickupLocationSelection.selectionFor("LIBRARY", buildings))
    }

    @Test fun unknownOrBlankLocationFallsBackToCustomEntry() {
        assertEquals(buildings.size, PickupLocationSelection.selectionFor("Pinned map location", buildings))
        assertEquals(buildings.size, PickupLocationSelection.selectionFor("", buildings))
        assertEquals(buildings.size, PickupLocationSelection.selectionFor(null, buildings))
    }

    @Test fun customEntryFollowsLastBuilding() {
        val customIndex = buildings.size
        assertTrue(PickupLocationSelection.isCustom(customIndex, customIndex))
        assertFalse(PickupLocationSelection.isCustom(customIndex - 1, customIndex))
        assertFalse(PickupLocationSelection.isCustom(-1, customIndex))
    }
}
