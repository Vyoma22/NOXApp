// Renders timestamped chat bubbles aligned by the current student's sender identity.

package com.example.noxapp.chat.adapters

import android.text.format.DateUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.noxapp.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * One bubble's worth of chat data, already flattened for display. [timestampMillis] is 0 when
 * the message has no server timestamp yet (just sent, or a preview message), and the bubble then
 * shows the text alone.
 */
data class ChatMessage(
    val senderId: String,
    val text: String,
    val timestampMillis: Long = 0L
)

/**
 * Renders a conversation as left/right bubbles depending on whether the signed-in student sent
 * the message. It holds no Firebase references; the activity feeds it snapshots and the current
 * uid, which can change if the account changes while the screen is alive.
 */
class ChatMessageAdapter(
    private var messages: List<ChatMessage>,
    private var currentUserId: String
) : RecyclerView.Adapter<ChatMessageAdapter.MessageViewHolder>() {

    /**
     * Holds the bubble's FrameLayout root, not just the TextView, because alignment is changed
     * on the bubble's layout params at bind time.
     */
    class MessageViewHolder(val container: FrameLayout) : RecyclerView.ViewHolder(container) {
        val messageText: TextView = container.findViewById(R.id.chatMessageText)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder {
        // Cast to FrameLayout because the holder needs the root type to build layout params for
        // the bubble's gravity; inflating with attachToRoot=false keeps the item's own sizing.
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_chat_message, parent, false) as FrameLayout
        return MessageViewHolder(view)
    }

    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
        val message = messages[position]
        // Side is decided per bind, not by view type, so a recycled holder can switch sides.
        val isSentByMe = message.senderId == currentUserId

        // The timestamp is appended on a second line inside the same bubble, which keeps the
        // layout to a single TextView per message.
        holder.messageText.text = if (message.timestampMillis > 0L) {
            "${message.text}\n${formatDayAndTime(message.timestampMillis)}"
        } else {
            message.text
        }

        // Both the background and the gravity are reassigned on every bind: holders are reused
        // for sent and received messages, so leaving either untouched would show a bubble on the
        // wrong side or in the wrong colour.
        holder.messageText.setBackgroundResource(
            if (isSentByMe) R.drawable.chat_bubble_sent else R.drawable.chat_bubble_received
        )

        // The inflated params should already be FrameLayout ones; the fallback keeps the cast
        // safe if the item layout root ever changes.
        val params = (holder.messageText.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        params.gravity = if (isSentByMe) Gravity.END else Gravity.START
        holder.messageText.layoutParams = params
    }

    override fun getItemCount(): Int = messages.size

    /**
     * Points the adapter at the signed-in uid. Every visible bubble must be rebound when it
     * changes, because which side a message belongs on depends entirely on this value.
     */
    fun setCurrentUserId(uid: String) {
        if (currentUserId != uid) {
            currentUserId = uid
            notifyItemRangeChanged(0, messages.size)
        }
    }

    /**
     * Replaces the list with a full Firestore snapshot. Diffing means a new message animates in
     * as a single insert instead of the whole conversation being redrawn.
     */
    fun updateMessages(newMessages: List<ChatMessage>) {
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = messages.size
            override fun getNewListSize(): Int = newMessages.size

            // Messages carry no Firestore id here, so identity is the visible content:
            // sender + time + text. A just-sent message has no server timestamp yet, so it is
            // diffed as a replacement once that timestamp arrives, which is cheap on a list
            // this short and keeps the bubble showing the correct time.
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                val oldItem = messages[oldPos]
                val newItem = newMessages[newPos]
                return oldItem.senderId == newItem.senderId &&
                        oldItem.timestampMillis == newItem.timestampMillis &&
                        oldItem.text == newItem.text
            }

            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean =
                messages[oldPos] == newMessages[newPos]
        })

        // Swap before dispatching so the rebinds triggered by the diff read the new messages.
        messages = newMessages
        diffResult.dispatchUpdatesTo(this)
    }

    /**
     * Formats a bubble's timestamp relative to today: "Today", "Yesterday", otherwise a date.
     * The year is only shown for messages from another year, to keep recent bubbles narrow.
     */
    private fun formatDayAndTime(millis: Long): String {
        val timePart = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(millis))
        return when {
            DateUtils.isToday(millis) -> "Today · $timePart"
            // Shifting the instant forward one day and asking "is that today?" is the trick for
            // detecting yesterday, since DateUtils has no isYesterday helper.
            DateUtils.isToday(millis + DateUtils.DAY_IN_MILLIS) -> "Yesterday · $timePart"
            else -> {
                val nowYear = Calendar.getInstance().get(Calendar.YEAR)
                val msgYear = Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.YEAR)
                val pattern = if (nowYear == msgYear) "MMM d" else "MMM d, yyyy"
                val datePart = SimpleDateFormat(pattern, Locale.getDefault()).format(Date(millis))
                "$datePart · $timePart"
            }
        }
    }
}