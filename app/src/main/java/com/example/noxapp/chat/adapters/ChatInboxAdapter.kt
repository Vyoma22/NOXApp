// Binds formatted conversation summaries and unread indicators to inbox rows.

package com.example.noxapp.chat.adapters

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.noxapp.R

/**
 * One already-formatted inbox row. Everything the row shows is prepared by the activity
 * (name, price line, timestamp text, unread flag) so the adapter never touches Firestore.
 */
data class ChatInboxItem(
    val conversationId: String,
    val studentName: String,
    val listingTitle: String,
    val lastMessage: String,
    val time: String,
    val hasUnread: Boolean = false,
    // Defaults to empty because preview rows have no real listing; it is passed to the
    // conversation screen so that screen can load the listing header.
    val listingId: String = ""
)

/**
 * Shows the student's conversations, newest activity first (the repository supplies the order).
 * Updates are diffed by conversation id so a live snapshot only redraws the rows that changed.
 */
class ChatInboxAdapter(
    private var conversations: List<ChatInboxItem>,
    private val onConversationClick: (ChatInboxItem) -> Unit
) : RecyclerView.Adapter<ChatInboxAdapter.ConversationViewHolder>() {

    init {
        // Stable ids let RecyclerView keep row identity across snapshot updates, which avoids
        // flicker and keeps scroll position when a thread jumps to the top.
        setHasStableIds(true)
    }

    /** Caches the row's views once, since inbox rows are rebound on every Firestore snapshot. */
    class ConversationViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val avatar: TextView = view.findViewById(R.id.chatInboxAvatar)
        val name: TextView = view.findViewById(R.id.chatInboxName)
        val listing: TextView = view.findViewById(R.id.chatInboxListing)
        val lastMessage: TextView = view.findViewById(R.id.chatInboxLastMessage)
        val time: TextView = view.findViewById(R.id.chatInboxTime)
        val unreadDot: View = view.findViewById(R.id.chatUnreadDot)
    }

    // Conversation ids are strings, but RecyclerView ids must be longs, so the hash is used.
    // A hash collision would only cost a redraw, never wrong data, because binding uses position.
    override fun getItemId(position: Int): Long =
        conversations[position].conversationId.hashCode().toLong()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ConversationViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_chat_inbox, parent, false)
        return ConversationViewHolder(view)
    }

    override fun onBindViewHolder(holder: ConversationViewHolder, position: Int) {
        val conversation = conversations[position]

        holder.name.text = conversation.studentName
        holder.listing.text = conversation.listingTitle
        holder.lastMessage.text = conversation.lastMessage
        holder.time.text = conversation.time

        // Initials stand in for a profile photo: at most two words, so "Amazon Cat" becomes "AC".
        holder.avatar.text = conversation.studentName
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.first().uppercaseChar().toString() }

        // Unread is signalled twice (dot plus bold preview) so it survives the dot being missed.
        // The typeface must be reset for read rows too, because holders are recycled.
        holder.unreadDot.isVisible = conversation.hasUnread
        holder.lastMessage.setTypeface(
            null,
            if (conversation.hasUnread) Typeface.BOLD else Typeface.NORMAL
        )

        holder.itemView.setOnClickListener { onConversationClick(conversation) }
    }

    override fun getItemCount(): Int = conversations.size

    /**
     * Replaces the rows with a fresh snapshot. Identity is the conversation id, so a thread that
     * only got a new message is rebound in place instead of being removed and re-inserted.
     */
    fun updateConversations(newConversations: List<ChatInboxItem>) {
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = conversations.size
            override fun getNewListSize(): Int = newConversations.size

            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                conversations[oldPos].conversationId == newConversations[newPos].conversationId

            // Data class equality compares every displayed field, so any visible change
            // (preview text, time, unread dot) counts as a content change.
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                conversations[oldPos] == newConversations[newPos]
        })

        // Swap the list before dispatching: the diff has already been computed, and the rebinds
        // it triggers must read the new rows rather than the old ones.
        conversations = newConversations
        diffResult.dispatchUpdatesTo(this)
    }
}