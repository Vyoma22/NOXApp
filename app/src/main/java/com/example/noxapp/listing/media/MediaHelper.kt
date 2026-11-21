package com.example.noxapp.listing.media

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.load
import com.example.noxapp.R
import com.example.noxapp.core.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Shared media utilities: video detection by URL, thumbnail loading with a fallback chain,
 * and fullscreen ExoPlayer playback. Used by the listing cards, the detail gallery and the
 * post form's preview strip so every screen treats media the same way.
 */
object MediaHelper {

    private val videoExtensions = listOf(".mp4", ".mov", ".webm", ".mkv", ".avi", ".3gp")
    // Decoding a video frame costs disk or network IO plus a demux, far too slow to repeat on
    // every rebind while scrolling. 40 entries bound the memory use; LruCache evicts the
    // least recently used bitmap when full.
    private val frameCache = LruCache<String, Bitmap>(40)

    /** True when the URL's path ends in a known video extension. */
    fun isVideoUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        // Firebase Storage download URLs carry a token query string, so the extension check
        // must run on the path only, before the '?'.
        val path = url.substringBefore('?').lowercase(Locale.getDefault())
        return videoExtensions.any { path.endsWith(it) }
    }

    private fun isLocalVideoUri(context: Context, uri: Uri): Boolean {
        // The ContentResolver's MIME type is authoritative for a picked Uri; the extension
        // sniff is a fallback because some providers answer null.
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        if (mime?.startsWith("video/") == true) return true
        val lower = uri.toString().lowercase(Locale.getDefault())
        return videoExtensions.any { lower.contains(it) }
    }

    /** Loads images via Coil, extracts local video frames immediately, and loads/falls back for remote videos. */
    fun loadThumbnail(imageView: ImageView, source: Any?) {
        // The tag records what this view is supposed to show. RecyclerView recycles views and
        // async loads can finish after a rebind, so every async path below re-checks the tag
        // before touching the view; a stale result must never overwrite a newer binding.
        imageView.tag = source
        if (source == null || (source is String && source.isBlank())) {
            // Neutral placeholder colour instead of a broken-image icon for listings with
            // no media.
            imageView.setImageResource(R.color.nox_field_bg)
            return
        }

        // 1. Local Uri (PostListingActivity preview strip before upload)
        if (source is Uri) {
            if (isLocalVideoUri(imageView.context, source)) {
                imageView.setImageResource(R.color.nox_field_bg)
                extractFrameAsync(imageView, source)
            } else {
                imageView.load(source) {
                    crossfade(true)
                    placeholder(R.color.nox_field_bg)
                    error(R.color.nox_field_bg)
                }
            }
            return
        }

        // 2. Remote URL
        val url = source.toString()
        if (!isVideoUrl(url)) {
            imageView.load(url) {
                crossfade(true)
                placeholder(R.color.nox_field_bg)
                error(R.color.nox_field_bg)
            }
            return
        }

        // Try companion "_thumb.jpg" first; if missing (older videos), fall back to extracting frame from video URL
        // The upload flow stores "<name>_thumb.jpg" beside each video. The regex swaps only
        // the extension before the query string, so the Firebase download token survives and
        // the thumbnail URL stays authorised.
        val thumbUrl = url.replaceFirst(
            Regex("\\.(mp4|mov|webm|mkv|avi|3gp)(?=\\?|$)", RegexOption.IGNORE_CASE),
            "_thumb.jpg"
        )
        imageView.load(thumbUrl) {
            crossfade(true)
            placeholder(R.color.nox_field_bg)
            listener(onError = { _, _ ->
                // Only fall back if this view still wants this video; a recycled holder
                // must not be overwritten with a frame from its previous binding.
                if (imageView.tag == source) {
                    extractFrameAsync(imageView, url)
                }
            })
        }
    }

    /** Grabs one video frame off the main thread, caching it so scrolling stays smooth. */
    private fun extractFrameAsync(imageView: ImageView, source: Any) {
        val key = source.toString()
        frameCache.get(key)?.let { cached ->
            imageView.setImageBitmap(cached)
            return
        }

        // applicationContext, not the view's Activity: the coroutine may outlive the screen,
        // and holding an Activity here would leak it.
        val appContext = imageView.context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            // MediaMetadataRetriever does disk/network IO and throws on unreachable or corrupt
            // sources, so it runs on IO inside runCatching; failure just keeps the placeholder.
            val bitmap = runCatching {
                val retriever = MediaMetadataRetriever()
                // Different overloads: a local Uri needs the ContentResolver via context,
                // an http URL takes a headers map (empty here).
                when (source) {
                    is Uri -> retriever.setDataSource(appContext, source)
                    is String -> retriever.setDataSource(source, emptyMap())
                }
                // CLOSEST_SYNC decodes the nearest keyframe instead of every frame up to the
                // requested time, which is much cheaper for a thumbnail.
                val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                retriever.release()
                frame
            }.getOrNull()

            if (bitmap != null) {
                frameCache.put(key, bitmap)
                withContext(Dispatchers.Main) {
                    // Re-check the tag on the main thread: the holder may have been rebound
                    // to a different listing while the frame was being decoded.
                    if (imageView.tag == source) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            }
        }
    }

    /** Streams local Uris and remote Firebase URLs immediately using Media3 ExoPlayer. */
    @OptIn(UnstableApi::class)
    fun playVideo(context: Context, source: Any) {
        val uri = when (source) {
            is Uri -> source
            is String -> Uri.parse(source)
            else -> return
        }

        // The player UI is built in code inside one fullscreen dialog so any screen can play
        // a video without a dedicated layout or Activity.
        val dialog = Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val container = FrameLayout(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.BLACK)
        }

        val spinner = ProgressBar(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val player = ExoPlayer.Builder(context).build().apply {
            // Short campus clips loop instead of ending on a frozen last frame.
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaItem(MediaItem.fromUri(uri))
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    // The spinner tracks buffering only, so it reappears if the network
                    // stalls mid-playback, not just on the first load.
                    spinner.isVisible = (state == Player.STATE_BUFFERING)
                }

                override fun onPlayerError(error: PlaybackException) {
                    // A dead link or unsupported codec closes the dialog with a message
                    // rather than leaving a black screen the user cannot explain.
                    spinner.isVisible = false
                    Toast.makeText(context, "Unable to play video", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            })
            prepare()
            playWhenReady = true
        }

        val playerView = PlayerView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            this.player = player
            useController = true
        }

        val closeBtn = ImageButton(context).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setBackgroundColor(Color.TRANSPARENT)
            setColorFilter(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(context.dp(48), context.dp(48), Gravity.TOP or Gravity.END).apply {
                topMargin = context.dp(16)
                marginEnd = context.dp(16)
            }
            setOnClickListener { dialog.dismiss() }
        }

        dialog.setOnDismissListener {
            // Detach then release: ExoPlayer holds hardware codecs and network streams, and
            // skipping release() would leak them (audio can even keep playing after close).
            playerView.player = null
            player.release()
        }

        container.addView(playerView)
        container.addView(spinner)
        container.addView(closeBtn)
        dialog.setContentView(container)
        dialog.show()
    }
}