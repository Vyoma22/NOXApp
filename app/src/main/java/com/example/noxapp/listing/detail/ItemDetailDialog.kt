// Presents the shared listing detail sheet with owner and buyer actions.

package com.example.noxapp.listing.detail

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Paint
import android.net.Uri
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.example.noxapp.R
import com.example.noxapp.chat.ChatConversationActivity
import com.example.noxapp.chat.ChatRepository
import com.example.noxapp.listing.data.CampusLocations
import com.example.noxapp.listing.data.Listing
import com.example.noxapp.listing.data.ListingRepo
import com.example.noxapp.listing.data.ListingSignals
import com.example.noxapp.listing.data.formatPrice
import com.example.noxapp.listing.media.MediaGallery
import com.example.noxapp.map.MapActivity
import com.example.noxapp.postlisting.PostListingActivity
import com.example.noxapp.profile.ProfileActivity
import com.example.noxapp.profile.SellerProfileActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth

/**
 * Builds and shows the bottom sheet for one listing from any screen (Home, Browse, Map,
 * profile). It decides which controls the viewer gets: owners see edit/delete, buyers see
 * message/report. Stateless on purpose, so every feed opens the exact same sheet.
 */
object ItemDetailDialog {
    /** Shows the sheet and returns it; [onListingChanged] lets the host refresh its feed after a delete. */
    fun show(
        activity: Activity,
        listing: Listing,
        onListingChanged: (() -> Unit)? = null
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(R.layout.dialog_item_details)
        dialog.setCanceledOnTouchOutside(true)

        val scrollView = dialog.findViewById<ScrollView>(R.id.detailScroll)
        if (scrollView != null) {
            // The sheet draws edge-to-edge behind the navigation bar, so its inset is added
            // to the scroll view's bottom padding or the last buttons hide under the gesture
            // bar. The base padding is captured once because insets can be dispatched more
            // than once; adding to the current padding each time would grow it repeatedly.
            val baseBottomPadding = scrollView.paddingBottom
            ViewCompat.setOnApplyWindowInsetsListener(scrollView) { view, insets ->
                val navBarBottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
                view.updatePadding(bottom = baseBottomPadding + navBarBottom)
                insets
            }
        }

        dialog.setOnShowListener {
            // The behavior only exists once the sheet is shown. skipCollapsed makes a downward
            // swipe dismiss the sheet instead of stopping at a half-height collapsed state.
            dialog.behavior.apply {
                skipCollapsed = true
                state = BottomSheetBehavior.STATE_EXPANDED
            }
        }

        dialog.findViewById<TextView>(R.id.detailTitle)?.text = listing.title
        bindPrice(activity, dialog, listing)
        dialog.findViewById<TextView>(R.id.detailCondition)?.text = listing.condition
        dialog.findViewById<TextView>(R.id.detailCategory)?.text = listing.category
        dialog.findViewById<TextView>(R.id.detailDescription)?.text = listing.description
        dialog.findViewById<TextView>(R.id.detailLocation)?.text = "Pickup: ${listing.pickupLocation}"
        bindPickupLocation(activity, dialog, listing)

        MediaGallery(activity, dialog, listing.imageUrls).bind()

        dialog.findViewById<ImageButton>(R.id.detailClose)?.setOnClickListener { dialog.dismiss() }

        // A blank sellerId (legacy listing) must never count as the owner, even when signed
        // out, or a stranger would get the edit and delete buttons.
        val isOwner = listing.sellerId.isNotBlank() &&
                listing.sellerId == FirebaseAuth.getInstance().currentUser?.uid
        // Once a sale is agreed or completed the listing is locked: editing could change the
        // price or photos out from under the buyer.
        val isLockedForSale = listing.sold || listing.salePending
        dialog.findViewById<ViewGroup>(R.id.ownerActions)?.isVisible = isOwner
        bindViewCount(activity, dialog, listing, isOwner)

        val reportButton = dialog.findViewById<Button>(R.id.reportListingButton)
        reportButton?.isVisible = !isOwner
        reportButton?.setOnClickListener {
            dialog.dismiss()
            sendListingReport(activity, listing)
        }

        val editButton = dialog.findViewById<Button>(R.id.editListingButton)
        editButton?.isVisible = isOwner && !isLockedForSale
        editButton?.setOnClickListener {
            dialog.dismiss()
            activity.startActivity(
                Intent(activity, PostListingActivity::class.java)
                    .putExtra(PostListingActivity.EXTRA_LISTING_ID, listing.id)
            )
        }

        dialog.findViewById<Button>(R.id.deleteListingButton)?.setOnClickListener {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.listing_delete_title)
                .setMessage(R.string.listing_delete_message)
                .setPositiveButton(R.string.listing_delete_confirm) { _, _ ->
                    ListingRepo.deleteListing(listing) { success ->
                        if (success) {
                            dialog.dismiss()
                            Toast.makeText(activity, R.string.listing_deleted, Toast.LENGTH_SHORT).show()
                            onListingChanged?.invoke()
                        } else {
                            Toast.makeText(activity, R.string.listing_delete_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        val messageSellerButton = dialog.findViewById<Button>(R.id.messageSellerButton)
        messageSellerButton?.isVisible = !isOwner
        messageSellerButton?.setOnClickListener {
            if (listing.id.isBlank()) {
                Toast.makeText(
                    activity,
                    "This listing cannot open a chat",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }

            // Disabled while the conversation is created so a double tap cannot launch two
            // chat screens or race two create calls.
            messageSellerButton.isEnabled = false

            ChatRepository.createOrOpenConversation(
                listingId = listing.id,
                onSuccess = { conversationId ->
                    messageSellerButton.isEnabled = true
                    // The Firestore callback can land after the user left the screen;
                    // starting an Activity from a finishing/destroyed one is not safe.
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        val intent = Intent(
                            activity,
                            ChatConversationActivity::class.java
                        ).apply {
                            putExtra("listingId", listing.id)
                            putExtra("conversationId", conversationId)
                        }
                        activity.startActivity(intent)
                        dialog.dismiss()
                    }
                },
                onError = { error ->
                    messageSellerButton.isEnabled = true
                    Toast.makeText(
                        activity,
                        "Unable to open chat: ${error.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            )
        }

        bindSeller(activity, dialog, listing)
        dialog.show()
        return dialog
    }

    private fun sendListingReport(activity: Activity, listing: Listing) {
        val report = ListingReport(
            subjectFormat = activity.getString(R.string.listing_report_subject_format),
            bodyFormat = activity.getString(R.string.listing_report_body_format)
        )
        val inbox = activity.getString(R.string.settings_report_email)
        // ACTION_SENDTO with a mailto: URI limits the chooser to actual email apps, so the
        // report cannot end up in a generic share target.
        val emailIntent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:$inbox")
            putExtra(Intent.EXTRA_SUBJECT, report.subject(listing))
            putExtra(Intent.EXTRA_TEXT, report.body(listing))
        }
        // Devices with no email client throw ActivityNotFoundException; explain instead of crash.
        runCatching {
            activity.startActivity(
                Intent.createChooser(emailIntent, activity.getString(R.string.listing_report_chooser))
            )
        }.onFailure {
            Toast.makeText(activity, R.string.listing_report_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    private fun bindPrice(activity: Activity, dialog: Dialog, listing: Listing) {
        val newPrice = "$${formatPrice(listing.price)}"
        dialog.findViewById<TextView>(R.id.detailPrice).text = newPrice

        val previousPriceView = dialog.findViewById<TextView>(R.id.detailPreviousPrice)
        val previousPrice = listing.previousPrice
        // Only a strictly higher previous price is a real drop; a price raise shows nothing.
        if (previousPrice == null || previousPrice <= listing.price) {
            previousPriceView.isVisible = false
            return
        }
        val oldPrice = "$${formatPrice(previousPrice)}"
        previousPriceView.text = oldPrice
        previousPriceView.paintFlags =
            previousPriceView.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
        // TalkBack cannot convey a strikethrough, so the description spells out both prices.
        previousPriceView.contentDescription =
            activity.getString(R.string.detail_previous_price, oldPrice, newPrice)
        previousPriceView.isVisible = true
    }

    private fun bindViewCount(activity: Activity, dialog: Dialog, listing: Listing, isOwner: Boolean) {
        val views = ListingSignals.displayedViewCount(listing, isOwner)
        dialog.findViewById<TextView>(R.id.detailViewCount).text = if (views == 0L) {
            activity.getString(R.string.detail_views_none)
        } else {
            // The count is passed twice: once to select the plural form, once as the format
            // argument that fills the placeholder in that form.
            activity.resources.getQuantityString(
                R.plurals.detail_views,
                views.toInt(),
                views.toInt()
            )
        }
        // Owners are not counted (their visits are not social proof); the write is
        // fire-and-forget because the number above already includes this open.
        if (!isOwner) {
            ListingRepo.incrementViewCount(listing.id)
        }
    }

    private fun bindPickupLocation(activity: Activity, dialog: Dialog, listing: Listing) {
        // resolve() falls back to campus coordinates for listings without a stored pin, so
        // the map always has somewhere sensible to centre.
        val (latitude, longitude) = CampusLocations.resolve(listing)
        dialog.findViewById<View>(R.id.detailLocationRow).apply {
            contentDescription = activity.getString(R.string.detail_location_view_map)
            setOnClickListener {
                dialog.dismiss()
                activity.startActivity(
                    Intent(activity, MapActivity::class.java)
                        .putExtra(MapActivity.EXTRA_VIEW_LOCATION, true)
                        .putExtra(MapActivity.EXTRA_CENTER_LAT, latitude)
                        .putExtra(MapActivity.EXTRA_CENTER_LNG, longitude)
                        .putExtra(MapActivity.EXTRA_LOCATION_LABEL, listing.pickupLocation)
                        .putExtra(MapActivity.EXTRA_LOCATION_TITLE, listing.title)
                )
            }
        }
    }

    private fun bindSeller(activity: Activity, dialog: Dialog, listing: Listing) {
        val row = dialog.findViewById<View>(R.id.detailSeller)
        val nameView = dialog.findViewById<TextView>(R.id.detailSellerName)
        val initialView = dialog.findViewById<TextView>(R.id.detailSellerInitial)
        val schoolView = dialog.findViewById<TextView>(R.id.detailSellerSchool)
        val ratingView = dialog.findViewById<TextView>(R.id.detailSellerRating)

        // Show the name denormalised on the listing immediately; the public profile read
        // below only upgrades the card when it lands, so the sheet never waits on Firestore.
        val listingName = listing.sellerName.ifBlank {
            activity.getString(R.string.detail_seller_fallback)
        }
        showSellerName(activity, nameView, initialView, listingName)
        schoolView.isVisible = false
        ratingView.text = activity.getString(R.string.detail_seller_new)

        if (listing.sellerId.isBlank()) {
            // No seller on record means no profile to open: strip the row of its click
            // affordances so it does not look tappable.
            row.isClickable = false
            row.isFocusable = false
            row.contentDescription = null
            dialog.findViewById<View>(R.id.detailSellerChevron).isVisible = false
            return
        }
        openSellerProfileOnTap(activity, dialog, row, listing, listingName)

        ListingRepo.getSellerProfile(listing.sellerId) { profile ->
            // Ignore late results once the seller card is no longer visible.
            if (!dialog.isShowing) return@getSellerProfile
            profile?.displayName?.takeIf { it.isNotBlank() }
                ?.let {
                    showSellerName(activity, nameView, initialView, it)
                    row.contentDescription =
                        activity.getString(R.string.detail_view_seller_profile, it)
                }

            val school = profile?.school.orEmpty()
            schoolView.isVisible = school.isNotBlank()
            schoolView.text = school

            val ratings = profile?.ratingCount ?: 0L
            ratingView.text = if (ratings > 0) {
                val stars = "%.1f".format(profile?.rating ?: 0.0)
                activity.getString(R.string.detail_seller_rating, stars, ratings)
            } else {
                activity.getString(R.string.detail_seller_new)
            }
        }
    }

    private fun openSellerProfileOnTap(
        activity: Activity,
        dialog: Dialog,
        row: View,
        listing: Listing,
        sellerName: String
    ) {
        row.isClickable = true
        row.isFocusable = true
        row.contentDescription = activity.getString(R.string.detail_view_seller_profile, sellerName)
        row.setOnClickListener {
            dialog.dismiss()
            val isSelf = listing.sellerId == FirebaseAuth.getInstance().currentUser?.uid
            // Tapping your own seller card opens the full profile; other students get the
            // read-only public profile screen.
            if (isSelf) {
                activity.startActivity(Intent(activity, ProfileActivity::class.java))
            } else {
                activity.startActivity(
                    SellerProfileActivity.intent(activity, sellerId = listing.sellerId, sellerName = sellerName)
                )
            }
        }
    }

    private fun showSellerName(
        activity: Activity,
        nameView: TextView,
        initialView: TextView,
        name: String
    ) {
        val label = "$name ✓"
        // The span colours only the final check character, leaving the name in the default
        // text colour. EXCLUSIVE_EXCLUSIVE keeps the span from stretching if text is ever
        // appended at its boundaries.
        nameView.text = SpannableString(label).apply {
            setSpan(
                ForegroundColorSpan(
                    ContextCompat.getColor(activity, R.color.nox_accent_text)
                ),
                label.length - 1,
                label.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        // TalkBack hears "verified" rather than trying to interpret the check glyph.
        nameView.contentDescription =
            activity.getString(R.string.detail_seller_verified_name, name)
        initialView.text = name.take(1).uppercase()
    }
}