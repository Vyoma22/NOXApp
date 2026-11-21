// Maps stored pickup labels to campus building or custom-location spinner entries.

package com.example.noxapp.postlisting

/**
 * Maps a stored pickup location onto the post form's location spinner.
 *
 * The spinner lists every campus building followed by one trailing custom/pinned entry. Anything
 * that does not match a building exactly (case-insensitive) is treated as a custom location.
 * Pure Kotlin on purpose: no Android imports, so the edit-mode mapping is unit tested on the JVM.
 *
 * Only the text label is mapped here. The pin's coordinates are held separately by the form
 * activity, which sets label and coordinates together from the map picker result.
 */
object PickupLocationSelection {

    /**
     * Spinner position for [storedLocation]: the matching building index, or the trailing custom
     * entry when the label is blank or is not one of the [buildings].
     */
    fun selectionFor(storedLocation: String?, buildings: List<String>): Int {
        // Stored labels are free text (a building name or a pinned address), so trim and compare
        // case-insensitively against the fixed building list from resources.
        val stored = storedLocation?.trim().orEmpty()
        val index = buildings.indexOfFirst { it.equals(stored, ignoreCase = true) }
        // The custom entry is always appended right after the buildings, so its index equals
        // buildings.size. Blank or unrecognized labels land there rather than silently selecting
        // the wrong building in edit mode.
        return if (stored.isNotEmpty() && index >= 0) index else buildings.size
    }

    /** True when [position] is the trailing custom/pinned entry rather than a building. */
    fun isCustom(position: Int, customIndex: Int): Boolean = position >= customIndex
}
