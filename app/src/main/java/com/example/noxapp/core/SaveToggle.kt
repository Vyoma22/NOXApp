// Coordinates optimistic listing saves with failure rollback and undo feedback.

package com.example.noxapp.core

import android.app.Activity
import com.example.noxapp.R
import com.example.noxapp.listing.data.ListingRepo
import com.example.noxapp.listing.data.Listing
import com.google.android.material.snackbar.Snackbar
import com.google.firebase.auth.FirebaseAuth

/**
 * Optimistic save/unsave shared by Home, Browse, Profile and the seller profile.
 *
 * The heart moves before the write lands, a second tap while one is in flight is ignored, and a
 * failed write rolls the heart back. [applyLocally] stays with the screen because each one keeps
 * its own saved-id set and refreshes its own adapters.
 *
 * Parameters: [activity] hosts the Snackbar, [rootId] is its root view, [anchorId] (optional)
 * keeps the bar above the bottom tab bar, [savedMessage]/[unsavedMessage] are the confirmation
 * string resources, and [applyLocally] receives (listingId, isSaved) to update the screen's UI.
 */
class SaveToggle(
    private val activity: Activity,
    private val rootId: Int,
    private val anchorId: Int?,
    private val savedMessage: Int,
    private val unsavedMessage: Int,
    private val applyLocally: (String, Boolean) -> Unit
) {
    // Listings with a write still in flight; guards against rapid double-taps racing the
    // optimistic update and its rollback.
    private val pending = mutableSetOf<String>()

    /** Flips the saved state optimistically; [showUndo] is false for undo-driven re-toggles. */
    fun toggle(listing: Listing, shouldSave: Boolean, showUndo: Boolean = true) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        if (!pending.add(listing.id)) return

        applyLocally(listing.id, shouldSave)
        ListingRepo.toggleSaveItem(uid, listing.id, shouldSave) { success ->
            pending.remove(listing.id)
            // Skip feedback after destruction; the activity lifecycle does not cancel the pending write.
            if (activity.isDestroyed) return@toggleSaveItem
            if (!success) {
                applyLocally(listing.id, !shouldSave)
                snackbar(R.string.save_failed).show()
            } else if (showUndo) {
                // Undo re-toggles with showUndo = false so the two snackbars cannot chain
                // into an endless undo loop.
                snackbar(if (shouldSave) savedMessage else unsavedMessage)
                    .setAction(R.string.undo) { toggle(listing, !shouldSave, showUndo = false) }
                    .show()
            }
        }
    }

    // Anchoring (when an id is given) floats the bar above the tab bar instead of covering it.
    private fun snackbar(message: Int): Snackbar {
        val bar = Snackbar.make(activity.findViewById(rootId), message, Snackbar.LENGTH_LONG)
        anchorId?.let { bar.setAnchorView(it) }
        return bar
    }
}
