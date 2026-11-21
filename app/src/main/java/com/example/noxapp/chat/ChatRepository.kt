// Manages Firestore conversations, messages, and read state for chat.

package com.example.noxapp.chat

import com.example.noxapp.listing.data.ListingRepo
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source

/**
 * Handles Firebase Firestore operations for NOX Chat.
 *
 * Owns the conversations collection and its messages subcollection. Reads are exposed as
 * snapshot listeners so the UI stays live, and the caller is responsible for removing the
 * returned ListenerRegistration when its screen stops.
 */
object ChatRepository {

    // Lazily resolved so merely loading this object does not touch Firebase before it is initialized.
    private val db: FirebaseFirestore by lazy { FirebaseFirestore.getInstance() }
    private val conversationsRef by lazy { db.collection("conversations") }

    // ---------------------------------------------
    // 1. LISTEN TO A STUDENT'S CONVERSATIONS
    // ---------------------------------------------

    /**
     * Streams every thread the student takes part in, newest activity first.
     * Returns null (after reporting the error) when there is no uid to query with.
     */
    fun listenToMyConversations(
        userId: String,
        onUpdate: (List<ChatThread>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration? {
        if (userId.isBlank()) {
            onError(IllegalArgumentException("User ID cannot be empty"))
            return null
        }

        // participantIds holds both sides of the chat, so one array-contains query covers
        // threads where this student is the buyer and threads where they are the seller.
        return conversationsRef
            .whereArrayContains("participantIds", userId)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                // Sorting is done here rather than with orderBy because combining orderBy with
                // array-contains on a different field would demand a composite index. Threads
                // with no timestamp yet (null) sort as 0 and land at the bottom.
                val conversations = snapshot
                    ?.documents
                    ?.mapNotNull { doc ->
                        doc.toObject(ChatThread::class.java)?.copy(id = doc.id)
                    }
                    ?.sortedByDescending { it.lastMessageAt?.toDate()?.time ?: 0L }
                    .orEmpty()

                onUpdate(conversations)
            }
    }

    // ---------------------------------------------
    // 2. LISTEN TO MESSAGES IN ONE CONVERSATION
    // ---------------------------------------------

    /**
     * Streams one thread's messages oldest first, so the list reads top to bottom like a chat.
     * Each snapshot is the full message list, which lets the adapter diff instead of appending.
     */
    fun listenToMessages(
        conversationId: String,
        onUpdate: (List<ChatMessageRecord>) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration? {
        if (conversationId.isBlank()) {
            onError(IllegalArgumentException("Conversation ID cannot be empty"))
            return null
        }

        return conversationsRef
            .document(conversationId)
            .collection("messages")
            // Ascending createdAt keeps the newest message last, which is what the conversation
            // screen scrolls to. Messages are never edited, so this order is stable.
            .orderBy("createdAt", Query.Direction.ASCENDING)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                val messages = snapshot
                    ?.documents
                    ?.mapNotNull { doc ->
                        doc.toObject(ChatMessageRecord::class.java)?.copy(id = doc.id)
                    }
                    .orEmpty()

                onUpdate(messages)
            }
    }

    // ---------------------------------------------
    // 3. SEND MESSAGE & MARK CONVERSATION READ
    // ---------------------------------------------

    /**
     * Appends one message and refreshes the thread's inbox preview in a single atomic write.
     * The sender is always the signed-in user, never a value passed in by the caller.
     */
    fun sendMessage(
        conversationId: String,
        messageText: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        val senderId = FirebaseAuth.getInstance().currentUser?.uid
        val text = messageText.trim()

        if (senderId.isNullOrBlank()) {
            onError(Exception("Please sign in to send messages"))
            return
        }
        if (conversationId.isBlank()) {
            onError(Exception("Conversation ID is missing"))
            return
        }
        // 2000 matches the maximum message length the Firestore rules accept, so an over-long
        // message fails here with a readable message instead of as a permission-denied error.
        if (text.isEmpty() || text.length > 2000) {
            onError(Exception("Message must be 1–2000 characters"))
            return
        }

        val conversationRef = conversationsRef.document(conversationId)
        // document() with no argument reserves a Firestore-generated id locally, so the preview
        // can point at the message before either write has reached the server.
        val messageRef = conversationRef.collection("messages").document()
        // Time comes from the server, not the phone, so a wrong device clock cannot reorder the
        // thread. The same value is reused for the message and the preview so they agree.
        val now = FieldValue.serverTimestamp()

        // Both writes go in one batch: the rules only accept a new message if the parent preview
        // is updated to match it in the same commit, and it stops a preview pointing at a
        // message that failed to save.
        db.batch().apply {
            set(
                messageRef,
                mapOf(
                    "senderId" to senderId,
                    "text" to text,
                    "createdAt" to now
                )
            )
            update(
                conversationRef,
                mapOf(
                    "lastMessage" to text,
                    "lastMessageAt" to now,
                    "lastMessageId" to messageRef.id,
                    "lastSenderId" to senderId,
                    // Sending counts as reading your own message, otherwise the sender would see
                    // an unread dot for the message they just wrote. The dotted path updates one
                    // key inside the map without touching the other participant's watermark.
                    "lastReadAt.$senderId" to now
                )
            )
        }
            .commit()
            .addOnSuccessListener { onSuccess() }
            .addOnFailureListener { onError(it) }
    }

    /** Requests a read-watermark update without surfacing failures to the conversation UI. */
    fun markConversationRead(conversationId: String) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        if (conversationId.isBlank() || uid.isBlank()) return

        // The checked-in conversation rules reject lastReadAt updates, so this write may be denied.
        conversationsRef.document(conversationId)
            .update("lastReadAt.$uid", FieldValue.serverTimestamp())
    }

    // ---------------------------------------------
    // 4. CREATE OR REOPEN A BUYER-SELLER CONVERSATION
    // ---------------------------------------------

    /**
     * Starts (or reopens) the caller's chat about a listing and returns its conversation id.
     * The caller is always the buyer, so messaging your own listing is rejected, and the listing
     * must still exist and have a registered seller.
     */
    fun createOrOpenConversation(
        listingId: String,
        onSuccess: (String) -> Unit,
        onError: (Exception) -> Unit
    ) {
        val buyerId = FirebaseAuth.getInstance().currentUser?.uid
        if (buyerId.isNullOrBlank()) {
            onError(Exception("Please sign in first"))
            return
        }
        if (listingId.isBlank()) {
            onError(Exception("Listing ID is missing"))
            return
        }

        ListingRepo.getListing(listingId) { listing ->
            if (listing == null) {
                onError(Exception("Listing not found or unavailable"))
                return@getListing
            }

            val sellerId = listing.sellerId
            if (sellerId.isBlank()) {
                onError(Exception("This listing has no registered seller"))
                return@getListing
            }
            if (sellerId == buyerId) {
                onError(Exception("You cannot message yourself"))
                return@getListing
            }

            // Deterministic id: the same buyer tapping "message seller" on the same listing
            // always targets the same document, so history is reused instead of duplicated.
            val conversationId = "${listingId}_${buyerId}"
            val conversationRef = conversationsRef.document(conversationId)
            val now = FieldValue.serverTimestamp()

            // participantIds order matters: the rules compare it to [buyer, seller] literally.
            val conversationData = hashMapOf<String, Any>(
                "listingId" to listingId,
                "buyerId" to buyerId,
                "sellerId" to sellerId,
                "participantIds" to listOf(buyerId, sellerId),
                "lastMessage" to "",
                "lastMessageId" to "",
                "lastSenderId" to "",
                // A brand new thread still gets a timestamp so it sorts to the top of the inbox
                // instead of falling to the bottom with the null-timestamp threads.
                "lastMessageAt" to now,
                "createdAt" to now
            )

            // Rules allow create but never overwrite, so set() is deliberately used as
            // "create if absent". A rejection is the expected outcome when the chat already
            // exists, which is why failure is not immediately reported to the user.
            conversationRef.set(conversationData)
                .addOnSuccessListener { onSuccess(conversationId) }
                .addOnFailureListener { creationError ->
                    // Source.SERVER, not the default cache: the decision to reuse a chat must be
                    // based on what is actually stored, and a stale cached copy could hide a
                    // document that belongs to a different pairing.
                    conversationRef.get(Source.SERVER)
                        .addOnSuccessListener { existing ->
                            // Only reuse the document if every identifying field matches, so a
                            // write blocked for some other reason cannot be mistaken for
                            // "already open" and silently swallow a real error.
                            val validExistingChat =
                                existing.exists() &&
                                        existing.getString("listingId") == listingId &&
                                        existing.getString("buyerId") == buyerId &&
                                        existing.getString("sellerId") == sellerId &&
                                        existing.get("participantIds") == listOf(buyerId, sellerId)

                            if (validExistingChat) {
                                onSuccess(conversationId)
                            } else {
                                onError(creationError)
                            }
                        }
                        // If the verification read itself fails, report the original write error
                        // rather than the read error, since that is what the user attempted.
                        .addOnFailureListener { onError(creationError) }
                }
        }
    }
}