// Synchronizes the listing detail gallery's pager, thumbnails, arrows, and counter.

package com.example.noxapp.listing.media

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.noxapp.R
import com.example.noxapp.core.onPageSnapped
import com.example.noxapp.listing.media.adapters.MediaPagerAdapter
import com.example.noxapp.listing.media.adapters.MediaThumbAdapter

/**
 * Wires the detail sheet's media widgets (pager, thumbnail strip, arrows, counter) and keeps
 * them all in sync on one current position, no matter which control the user touches.
 */
class MediaGallery(
    private val activity: Activity,
    private val dialog: Dialog,
    imageUrls: List<String>
) {
    // Blank URLs from legacy documents are dropped up front so they can never become a dead
    // page or a broken thumbnail.
    private val imageUrls: List<String> = imageUrls.filter { it.isNotBlank() }
    private val pager: RecyclerView = dialog.findViewById(R.id.detailMediaPager)
    private val previousButton: ImageButton = dialog.findViewById(R.id.detailMediaPrev)
    private val nextButton: ImageButton = dialog.findViewById(R.id.detailMediaNext)
    private val counter: TextView = dialog.findViewById(R.id.detailMediaCounter)
    private val thumbnails: RecyclerView = dialog.findViewById(R.id.detailMediaThumbnails)
    private val emptyState: View = dialog.findViewById(R.id.detailMediaEmpty)

    private val pagerLayoutManager =
        LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
    private val thumbAdapter = MediaThumbAdapter(this.imageUrls) { position -> goTo(position) }
    private val pagerAdapter = MediaPagerAdapter(this.imageUrls) { position -> openViewer(position) }

    private var currentPosition = 0

    fun bind() {
        if (imageUrls.isEmpty()) {
            showEmptyState()
            return
        }
        pager.isVisible = true
        emptyState.isVisible = false
        pager.layoutManager = pagerLayoutManager
        pager.adapter = pagerAdapter
        // Default change animations crossfade recycled pages mid-swipe and flicker; a pager
        // wants instant binds, so the animator is disabled on both lists.
        pager.itemAnimator = null
        pager.onPageSnapped(pagerLayoutManager) { position ->
            // Arrows and thumbnails already called showPosition before scrolling; reacting
            // to the snap again for the same position would be redundant work.
            if (position != currentPosition) showPosition(position)
        }
        thumbnails.layoutManager =
            LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
        thumbnails.adapter = thumbAdapter
        thumbnails.itemAnimator = null

        previousButton.setOnClickListener { goTo(currentPosition - 1) }
        nextButton.setOnClickListener { goTo(currentPosition + 1) }

        // A single-photo listing needs no navigation chrome at all.
        val multiple = imageUrls.size > 1
        previousButton.isVisible = multiple
        nextButton.isVisible = multiple
        counter.isVisible = multiple
        thumbnails.isVisible = multiple
        showPosition(0)
    }

    private fun goTo(position: Int) {
        if (imageUrls.isEmpty()) return
        // Clamp instead of wrapping: the ends are hard stops, matching the disabled arrows.
        val target = position.coerceIn(0, imageUrls.lastIndex)
        showPosition(target)
        pager.smoothScrollToPosition(target)
    }

    private fun showPosition(position: Int) {
        if (imageUrls.isEmpty()) return
        currentPosition = position.coerceIn(0, imageUrls.lastIndex)
        counter.text =
            activity.getString(R.string.detail_media_counter, currentPosition + 1, imageUrls.size)
        counter.contentDescription = activity.getString(
            R.string.detail_media_counter_description,
            currentPosition + 1,
            imageUrls.size
        )

        previousButton.isEnabled = currentPosition > 0
        nextButton.isEnabled = currentPosition < imageUrls.lastIndex
        // Disabled arrows stay visible but dimmed (0.35 alpha) so the row's layout does not
        // jump when the user reaches an end.
        previousButton.alpha = if (previousButton.isEnabled) 1f else 0.35f
        nextButton.alpha = if (nextButton.isEnabled) 1f else 0.35f

        thumbAdapter.setSelected(currentPosition)
        thumbnails.scrollToPosition(currentPosition)
    }

    private fun showEmptyState() {
        emptyState.isVisible = true
        pager.isVisible = false
        previousButton.isVisible = false
        nextButton.isVisible = false
        counter.isVisible = false
        thumbnails.isVisible = false
    }

    private fun openViewer(position: Int) {
        val url = imageUrls.getOrNull(position) ?: return
        // Videos play in MediaHelper's fullscreen dialog; only photos go to the viewer
        // Activity, which receives the whole roll so swiping continues from the tapped page.
        if (MediaHelper.isVideoUrl(url)) {
            MediaHelper.playVideo(activity, url)
            return
        }

        activity.startActivity(
            Intent(activity, MediaViewerActivity::class.java)
                .putStringArrayListExtra(
                    MediaViewerActivity.EXTRA_IMAGE_URLS,
                    ArrayList(imageUrls)
                )
                .putExtra(MediaViewerActivity.EXTRA_START_INDEX, position)
        )
    }
}