// Renders gallery thumbnails and highlights the externally selected media page.

package com.example.noxapp.listing.media.adapters

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.example.noxapp.R
import com.example.noxapp.listing.media.MediaHelper

/**
 * The thumbnail strip under the detail sheet's pager. Selection is driven from outside via
 * [setSelected] (the gallery owns the current page); taps only report the position upward.
 */
class MediaThumbAdapter(
    private val imageUrls: List<String>,
    private val onThumbClick: (position: Int) -> Unit
) : RecyclerView.Adapter<MediaThumbAdapter.ThumbViewHolder>() {

    /** Holds one small preview image in the strip. */
    class ThumbViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val image: ImageView = view.findViewById(R.id.mediaThumbImage)
    }

    private var selectedPosition = 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ThumbViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_media_thumb, parent, false)
        return ThumbViewHolder(view)
    }

    override fun onBindViewHolder(holder: ThumbViewHolder, position: Int) {
        val context = holder.itemView.context
        val selected = position == selectedPosition

        MediaHelper.loadThumbnail(holder.image, imageUrls[position])
        // The current page is marked twice: a border drawable plus full opacity, while other
        // thumbs dim to 0.55, so the selection reads at a glance even on small images.
        holder.itemView.setBackgroundResource(
            if (selected) R.drawable.bg_media_thumb_selected else R.drawable.bg_media_thumb_normal
        )
        holder.image.alpha = if (selected) 1f else 0.55f
        holder.itemView.isSelected = selected
        holder.itemView.contentDescription =
            context.getString(R.string.detail_media_show_photo, position + 1)
        holder.itemView.setOnClickListener { onThumbClick(position) }
    }

    override fun getItemCount(): Int = imageUrls.size

    /** Moves the highlight; only the two affected thumbs rebind, so the strip never flickers. */
    @SuppressLint("NotifyDataSetChanged")
    fun setSelected(position: Int) {
        // Snapping to the already-selected page is a no-op, avoiding pointless rebinds.
        if (position == selectedPosition) return
        val previous = selectedPosition
        selectedPosition = position
        notifyItemChanged(previous)
        notifyItemChanged(position)
    }
}