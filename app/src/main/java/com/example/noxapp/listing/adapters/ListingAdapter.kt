// Renders reusable listing cards and favorite state in grids, lists, and carousels.

package com.example.noxapp.listing.adapters

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.noxapp.R
import com.example.noxapp.core.dp
import com.example.noxapp.listing.data.Listing
import com.example.noxapp.listing.data.ListingSignals
import com.example.noxapp.listing.media.MediaHelper
import com.example.noxapp.listing.data.formatPrice
import com.google.android.material.card.MaterialCardView

/**
 * Shared listing-card adapter for every feed (Home carousels, Browse grid, profile lists).
 * Favourite state is pushed in from the screen via [updateSavedIds] rather than read here, so
 * the adapter never talks to Firebase and stays reusable across screens.
 */
class ListingAdapter(
    private var items: List<Listing>,
    savedIds: Set<String> = emptySet(),
    private val onFavoriteClick: (Listing, Boolean) -> Unit,
    private val onItemClick: (Listing) -> Unit
) : RecyclerView.Adapter<ListingAdapter.ViewHolder>() {

    // Defensive copy: the caller's set must not mutate the state this adapter renders.
    private var savedIds: Set<String> = savedIds.toSet()

    /** Cached view references for one card, so binding never repeats findViewById lookups. */
    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val card: MaterialCardView = view.findViewById(R.id.listingCardContainer)
        val image: ImageView = view.findViewById(R.id.itemImageView)
        val title: TextView = view.findViewById(R.id.itemTitleTextView)
        val price: TextView = view.findViewById(R.id.itemPriceTextView)
        val favoriteBtn: View = view.findViewById(R.id.favoriteButton)
        val favoriteIcon: ImageView = view.findViewById(R.id.favoriteIcon)
        val badgeRow: View = view.findViewById(R.id.cardBadgeRow)
        val popularBadge: TextView = view.findViewById(R.id.cardPopularBadge)
        val priceDropBadge: TextView = view.findViewById(R.id.cardPriceDropBadge)

        // Non-zero only for horizontal carousels; doubles as the flag that tells onBind to
        // manage the trailing gap between cards.
        var carouselGapPx: Int = 0
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_listing_card, parent, false)
        val holder = ViewHolder(view)

        // In a horizontal LinearLayoutManager a card with match_parent width would fill the
        // whole viewport, so carousel cards get an explicit 150dp width and a 12dp end gap.
        // Vertical lists keep the width defined in the card layout itself.
        if (parent is RecyclerView && (parent.layoutManager as? LinearLayoutManager)?.orientation == LinearLayoutManager.HORIZONTAL) {
            val widthInPx = parent.context.dp(150)
            holder.carouselGapPx = parent.context.dp(12)
            view.layoutParams = RecyclerView.LayoutParams(widthInPx, RecyclerView.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = holder.carouselGapPx
            }
        }

        return holder
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val context = holder.itemView.context
        holder.title.text = item.title
        holder.price.text = "$${formatPrice(item.price)}"
        bindBadges(holder, item)

        if (holder.carouselGapPx > 0) {
            // The last card drops its trailing margin so the carousel has no dead space after
            // the final item. Reassigning layoutParams triggers a layout pass, so only do it
            // when the margin actually differs (holders are recycled across positions).
            val lp = holder.itemView.layoutParams as RecyclerView.LayoutParams
            val endGap = if (position == items.lastIndex) 0 else holder.carouselGapPx
            if (lp.marginEnd != endGap) {
                lp.marginEnd = endGap
                holder.itemView.layoutParams = lp
            }
        }

        // Loads both image URLs and video thumbnails
        MediaHelper.loadThumbnail(holder.image, item.imageUrls.firstOrNull())

        // Alternating pink/green cards are part of the app's visual identity; position parity
        // keeps the pattern stable while scrolling because holders rebind by position.
        val bgColor = if (position % 2 == 0) R.color.nox_card_pink else R.color.nox_card_green
        holder.card.setCardBackgroundColor(ContextCompat.getColor(context, bgColor))

        val isSaved = savedIds.contains(item.id)
        if (isSaved) {
            holder.favoriteIcon.setImageResource(R.drawable.ic_heart_filled)
            holder.favoriteIcon.setColorFilter(ContextCompat.getColor(context, R.color.nox_accent_text))
        } else {
            holder.favoriteIcon.setImageResource(R.drawable.ic_heart_outline)
            holder.favoriteIcon.setColorFilter(ContextCompat.getColor(context, R.color.nox_dark_green))
        }
        holder.favoriteBtn.contentDescription =
            context.getString(if (isSaved) R.string.saved_item else R.string.save_item)

        holder.favoriteBtn.setOnClickListener {
            // Read savedIds at click time, not at bind time, so rapid taps toggle against the
            // latest state instead of a stale captured boolean.
            onFavoriteClick(item, !savedIds.contains(item.id))
        }

        holder.itemView.setOnClickListener {
            onItemClick(item)
        }
    }

    private fun bindBadges(holder: ViewHolder, item: Listing) {
        val context = holder.itemView.context
        val popular = ListingSignals.isPopular(item)
        val priceDrop = ListingSignals.priceDropAmount(item)
        // Hide the whole row when neither signal applies so ordinary cards do not reserve
        // empty vertical space; every visibility is set explicitly because holders recycle.
        holder.badgeRow.isVisible = popular || priceDrop != null
        holder.popularBadge.isVisible = popular
        holder.priceDropBadge.isVisible = priceDrop != null
        if (popular) {
            holder.popularBadge.contentDescription =
                context.getString(R.string.listing_badge_popular_description)
        }
        if (priceDrop != null) {
            holder.priceDropBadge.text =
                context.getString(R.string.listing_badge_price_drop, priceDrop)
            holder.priceDropBadge.contentDescription =
                context.getString(R.string.listing_badge_price_drop_description, priceDrop)
        }
    }

    override fun getItemCount(): Int = items.size

    /** Replaces the whole feed. A full rebind is fine here: filter results swap the entire list. */
    @SuppressLint("NotifyDataSetChanged")
    fun updateList(newList: List<Listing>) {
        items = newList
        notifyDataSetChanged()
    }

    /** Applies new favourite state, rebinding only the cards whose heart actually changed. */
    fun updateSavedIds(newSavedIds: Set<String>) {
        val old = savedIds
        val updated = newSavedIds.toSet()
        savedIds = updated
        // Per-item change notifications avoid a full notifyDataSetChanged, which would reload
        // every thumbnail and could interrupt scrolling just because one heart was tapped.
        items.forEachIndexed { index, item ->
            if (old.contains(item.id) != updated.contains(item.id)) {
                notifyItemChanged(index)
            }
        }
    }
}