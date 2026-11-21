// Displays the student's live conversation inbox with previews and unread markers.

package com.example.noxapp.chat

import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.noxapp.R
import com.example.noxapp.chat.adapters.ChatInboxAdapter
import com.example.noxapp.chat.adapters.ChatInboxItem
import com.example.noxapp.core.NavTab
import com.example.noxapp.core.applyEdgeToEdgeInsets
import com.example.noxapp.core.checkAccessOnStart
import com.example.noxapp.core.wireTabBar
import com.example.noxapp.listing.data.Listing
import com.example.noxapp.listing.data.ListingRepo
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.Job
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The Chat tab: lists every conversation the signed-in student takes part in, newest first,
 * with an unread marker per row. It listens to Firestore while started and formats each row
 * itself, so the adapter stays free of Firebase and of date logic.
 */
class ChatInboxActivity : AppCompatActivity() {

    // Switch for the hardcoded demo row below. Left on so the tab shows real conversations;
    // turning it off is only useful for layout work without a signed-in account.
    private val enableRealInbox = true

    private lateinit var chatAdapter: ChatInboxAdapter
    private lateinit var emptyStateView: View
    private lateinit var recyclerView: RecyclerView

    private var inboxListener: ListenerRegistration? = null
    // Bumped on every snapshot and on stop. In-flight listing lookups compare against it so a
    // late callback from an older snapshot cannot overwrite newer rows.
    private var inboxVersion = 0
    private var inboxRows: List<ChatInboxItem> = emptyList()
    private var accessJob: Job? = null

    // listingId -> listing, where a stored null means "looked up and missing". containsKey is
    // therefore the "already fetched" test, not a null check, so deleted listings are not
    // re-requested on every snapshot.
    private val listingCache = mutableMapOf<String, Listing?>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_chat_inbox)

        applyEdgeToEdgeInsets(R.id.main, R.id.chatBottomNav)

        emptyStateView = findViewById(R.id.chatInboxEmptyState)
        recyclerView = findViewById(R.id.chatInboxRecyclerView)

        setupBottomNavigation()
        setupConversationList()
    }

    /** Builds the list and wires row taps; real rows arrive later from [listenForConversations]. */
    private fun setupConversationList() {
        val previewConversations = if (!enableRealInbox) {
            listOf(
                ChatInboxItem(
                    conversationId = "preview-amazon-cat",
                    studentName = "Amazon Cat",
                    listingTitle = "MacBook Air · $550",
                    lastMessage = "Perfect, see you then!",
                    time = "Today · 2:15 PM",
                    hasUnread = true
                )
            )
        } else {
            emptyList()
        }

        recyclerView.layoutManager = LinearLayoutManager(this)
        // Rows are replaced on every snapshot; item animations would flicker as the list reorders.
        recyclerView.itemAnimator = null

        chatAdapter = ChatInboxAdapter(previewConversations) { selected ->
            val intent = Intent(this, ChatConversationActivity::class.java).apply {
                // Both ids are needed: conversationId to read messages, listingId to show the
                // item header. Preview mode passes neither, which is how the conversation
                // screen detects that it should run in demo mode.
                if (enableRealInbox) {
                    putExtra("conversationId", selected.conversationId)
                    putExtra("listingId", selected.listingId)
                }
            }
            startActivity(intent)
        }

        recyclerView.adapter = chatAdapter
        inboxRows = previewConversations
        // With the real inbox on, the empty state waits for the first snapshot; showing it now
        // would flash "no conversations" before Firestore has answered.
        emptyStateView.isVisible = !enableRealInbox && inboxRows.isEmpty()
    }

    /**
     * Subscribes to the student's threads and keeps the rows live. Each thread only stores
     * listing ids, so listing titles and seller names are fetched separately and cached.
     */
    private fun listenForConversations() {
        if (!enableRealInbox) return

        val userId = FirebaseAuth.getInstance().currentUser?.uid
        if (userId.isNullOrBlank()) {
            Toast.makeText(this, "Please sign in to view conversations", Toast.LENGTH_SHORT).show()
            return
        }

        // Removing the previous registration first stops two listeners stacking up when the
        // screen is restarted, which would double every callback and every listing fetch.
        inboxListener?.remove()
        inboxListener = ChatRepository.listenToMyConversations(
            userId = userId,
            onUpdate = { conversations ->
                if (isActivityGone()) return@listenToMyConversations

                // Claim a version for this snapshot before any async listing lookup starts.
                val version = ++inboxVersion

                // Render immediately with whatever is cached so the list is never blank while
                // listing details are still loading.
                inboxRows = conversations.map { thread ->
                    buildInboxItem(
                        thread = thread,
                        userId = userId,
                        listing = listingCache[thread.listingId],
                        isLoaded = listingCache.containsKey(thread.listingId)
                    )
                }

                chatAdapter.updateConversations(inboxRows)
                emptyStateView.isVisible = inboxRows.isEmpty()

                // One fetch per distinct listing, and only for listings not already tried.
                // Several threads can share a listing, so distinctBy avoids duplicate reads.
                conversations
                    .distinctBy { it.listingId }
                    .filter { it.listingId.isNotBlank() && !listingCache.containsKey(it.listingId) }
                    .forEach { thread ->
                        ListingRepo.getListing(thread.listingId) { listing ->
                            // Drop the result if the screen went away or a newer snapshot
                            // arrived, otherwise stale rows would replace the current ones.
                            if (isActivityGone() || version != inboxVersion) return@getListing

                            listingCache[thread.listingId] = listing
                            // Rebuild every row, not just this listing's, because the cached
                            // listing may be shared and the row order must stay as delivered.
                            inboxRows = conversations.map { item ->
                                buildInboxItem(
                                    thread = item,
                                    userId = userId,
                                    listing = listingCache[item.listingId],
                                    isLoaded = listingCache.containsKey(item.listingId)
                                )
                            }
                            chatAdapter.updateConversations(inboxRows)
                        }
                    }
            },
            onError = { error ->
                if (!isActivityGone()) {
                    Toast.makeText(this, "Unable to load chats: ${error.message}", Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    /**
     * Turns a thread plus its (possibly still unknown) listing into a display row. [isLoaded]
     * distinguishes "listing not fetched yet" from "listing fetched and gone", so the row can
     * show a placeholder in the first case and an explicit message in the second.
     */
    private fun buildInboxItem(
        thread: ChatThread,
        userId: String,
        listing: Listing?,
        isLoaded: Boolean
    ): ChatInboxItem {
        // The other participant is labelled by role. A seller sees "Buyer" because the buyer's
        // name is not stored on the thread, and reading another student's profile is not needed
        // just to render a row.
        val isSeller = thread.sellerId == userId
        val name = when {
            isSeller -> "Buyer"
            !isLoaded -> "Seller"
            else -> listing?.sellerName?.ifBlank { "Seller" } ?: "Seller"
        }

        // Price is truncated to whole dollars to keep the row on one line.
        val productDetails = when {
            !isLoaded -> ""
            listing != null -> "${listing.title} · \$${listing.price.toInt()}"
            else -> "Listing unavailable"
        }

        val formattedTimestamp = thread.lastMessageAt
            ?.toDate()
            ?.let { formatInboxDateTime(it) }
            .orEmpty()

        // Unread is computed, never stored as a counter: the thread holds a read watermark per
        // participant, so a message is unread only if it is newer than this student's watermark
        // and was written by the other side. Missing values become 0, which makes the first
        // message from the other participant unread by default.
        val lastMessageMillis = thread.lastMessageAt?.toDate()?.time ?: 0L
        val lastReadMillis = thread.lastReadAt[userId]?.toDate()?.time ?: 0L
        val isUnread = thread.lastMessage.isNotBlank() &&
                thread.lastSenderId.isNotBlank() &&
                thread.lastSenderId != userId &&
                lastMessageMillis > lastReadMillis

        return ChatInboxItem(
            conversationId = thread.id,
            listingId = thread.listingId,
            studentName = name,
            listingTitle = productDetails,
            lastMessage = thread.lastMessage.ifBlank { "No messages yet" },
            time = formattedTimestamp,
            hasUnread = isUnread
        )
    }

    /**
     * Formats a row's timestamp as Today / Yesterday / a date, always with the clock time.
     * Locale.getDefault() is used so the hour format follows the device's settings.
     */
    private fun formatInboxDateTime(date: Date): String {
        val millis = date.time
        val timePart = SimpleDateFormat("h:mm a", Locale.getDefault()).format(date)

        return when {
            DateUtils.isToday(millis) -> "Today · $timePart"
            // DateUtils has no isYesterday helper, so the instant is shifted forward one day
            // and tested against today instead.
            DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS) -> "Yesterday · $timePart"
            else -> {
                // The year is only worth showing for messages from another year.
                val nowYear = Calendar.getInstance().get(Calendar.YEAR)
                val msgYear = Calendar.getInstance().apply { time = date }.get(Calendar.YEAR)
                val datePattern = if (nowYear == msgYear) "MMM d" else "MMM d, yyyy"
                val datePart = SimpleDateFormat(datePattern, Locale.getDefault()).format(date)
                "$datePart · $timePart"
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Listeners start only after the access gate confirms the account may still read
        // Firestore; otherwise the query would just fail with permission-denied.
        accessJob?.cancel()
        accessJob = checkAccessOnStart { listenForConversations() }
    }

    override fun onStop() {
        accessJob?.cancel()
        // Detaching in onStop keeps a backgrounded screen from paying for reads it cannot show.
        inboxListener?.remove()
        inboxListener = null
        // Invalidate any listing lookup still in flight so it cannot touch views after stop.
        inboxVersion++
        super.onStop()
    }

    /** Wires the shared tab bar; re-tapping Chat scrolls the inbox back to the newest thread. */
    private fun setupBottomNavigation() {
        wireTabBar(R.id.chatBottomNav, NavTab.CHAT, onReselect = {
            recyclerView.smoothScrollToPosition(0)
        })
    }

    /** True once the screen is finishing or destroyed; async callbacks must not touch views then. */
    private fun isActivityGone(): Boolean = isFinishing || isDestroyed
}