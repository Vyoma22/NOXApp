// Coordinates seller handover and buyer receipt confirmations through Firestore transactions.

package com.example.noxapp.chat

import com.example.noxapp.chat.SaleTransaction
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.example.noxapp.chat.SaleStatus
import com.google.firebase.firestore.FieldValue

/**
 * Drives the two-step sale handshake: the seller confirms the handover, then the buyer confirms
 * receipt. Every state change runs inside a Firestore transaction so the conversation, the sale
 * document, the per-listing lock and the listing itself can never disagree.
 */
object SaleTransactionRepository {

    private val db by lazy {
        FirebaseFirestore.getInstance()
    }

    // Proposed collection: one transaction per conversation.
    // The document id IS the conversation id, which makes a second sale for the same chat
    // impossible to create by accident.
    private val transactionsRef by lazy {
        db.collection("saleTransactions")
    }

    /**
     * Listen for changes to the transaction of one conversation. A missing document is reported
     * as null, meaning "no sale yet" rather than an error, so the screen can treat it as an
     * ordinary active chat.
     */
    fun listenToTransaction(
        conversationId: String,
        onUpdate: (SaleTransaction?) -> Unit,
        onError: (Exception) -> Unit
    ): ListenerRegistration? {

        val currentUserId =
            FirebaseAuth.getInstance().currentUser?.uid

        if (currentUserId.isNullOrBlank()) {
            onError(Exception("Please sign in first"))
            return null
        }

        if (conversationId.isBlank()) {
            onError(Exception("Conversation ID is missing"))
            return null
        }

        return transactionsRef
            .document(conversationId)
            .addSnapshotListener { snapshot, error ->

                if (error != null) {
                    onError(error)
                    return@addSnapshotListener
                }

                if (snapshot == null || !snapshot.exists()) {
                    onUpdate(null)
                    return@addSnapshotListener
                }

                val transaction =
                    snapshot.toObject(
                        SaleTransaction::class.java
                    )?.copy(id = snapshot.id)

                onUpdate(transaction)
            }
    }

    /**
     * Seller confirms that the exchange has taken place: step one of the handshake. Reserves the
     * listing for this one buyer, creates the sale in PENDING_BUYER and sets the listing's
     * salePending flag so it drops out of public feeds. The listing is not marked sold yet,
     * because only the buyer's confirmation can lead to that.
     */
    fun confirmSale(
        conversationId: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        val currentUserId =
            FirebaseAuth.getInstance().currentUser?.uid

        if (currentUserId.isNullOrBlank()) {
            onError(Exception("Please sign in first"))
            return
        }

        if (conversationId.isBlank()) {
            onError(Exception("Conversation ID is missing"))
            return
        }

        val conversationRef =
            db.collection("conversations")
                .document(conversationId)

        val transactionRef =
            transactionsRef.document(conversationId)

        // A transaction (not a batch) because the decision depends on reads: Firestore re-runs
        // this block if any document it read changes, so two sellers or two buyers racing on the
        // same listing cannot both pass the checks below.
        db.runTransaction { transaction ->

            // Read the real conversation.
            // Roles come from the stored conversation, never from arguments, so a caller cannot
            // claim to be the seller of somebody else's listing.
            val conversation = transaction.get(conversationRef)

            if (!conversation.exists()) {
                throw Exception("Conversation not found")
            }

            val sellerId =
                conversation.getString("sellerId").orEmpty()

            val buyerId =
                conversation.getString("buyerId").orEmpty()

            val listingId =
                conversation.getString("listingId").orEmpty()

            // Only the actual seller can confirm.
            if (sellerId != currentUserId) {
                throw Exception("Only the seller can confirm this sale")
            }

            if (
                buyerId.isBlank() ||
                buyerId == sellerId ||
                listingId.isBlank()
            ) {
                throw Exception("Invalid conversation details")
            }

            // Verify the conversation's participants.
            // Compared as an ordered list to match how the chat was created; a hand-edited
            // document with extra or reordered participants is rejected.
            val participants =
                conversation.get("participantIds") as? List<*>

            if (participants != listOf(buyerId, sellerId)) {
                throw Exception("Invalid conversation participants")
            }

            // Check the original listing.
            val listingRef =
                db.collection("listings").document(listingId)

            val listing = transaction.get(listingRef)

            if (!listing.exists()) {
                throw Exception("Listing no longer exists")
            }

            if (listing.getString("sellerId") != sellerId) {
                throw Exception("Listing seller does not match")
            }

            // getBoolean returns null for a field the listing never stored, so comparing to true
            // treats "absent" as "not sold" instead of crashing on an older listing document.
            if (listing.getBoolean("sold") == true) {
                throw Exception("This listing is already sold")
            }
            // salePending means another handshake is mid-flight. Blocking here keeps a second
            // buyer from being promised the same item while the first buyer has not confirmed.
            if (listing.getBoolean("salePending") == true) {
                throw Exception(
                    "This listing is already awaiting buyer confirmation"
                )
            }

            // Prevent duplicate sale transactions.
            val existingSale =
                transaction.get(transactionRef)
            // Check whether another buyer has already been confirmed.
            // The lock is keyed by listingId, not by conversation, so it also covers the case
            // where a different buyer's chat got there first. Reading it inside the transaction
            // is what makes the reservation atomic across all chats for this listing.
            val saleLockRef =
                db.collection("saleLocks").document(listingId)

            val existingLock =
                transaction.get(saleLockRef)

            if (existingLock.exists()) {
                throw Exception(
                    "This listing already has a confirmed buyer"
                )
            }

            if (existingSale.exists()) {
                throw Exception("This sale has already been confirmed")
            }

            // Reserve this listing for one buyer.
            transaction.set(
                saleLockRef,
                mapOf(
                    "listingId" to listingId,
                    "conversationId" to conversationId,
                    "buyerId" to buyerId,
                    "sellerId" to sellerId,
                    "status" to SaleStatus.PENDING_BUYER,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            )
            // Create a pending transaction.
            transaction.set(
                transactionRef,
                mapOf(
                    "conversationId" to conversationId,
                    "listingId" to listingId,
                    "buyerId" to buyerId,
                    "sellerId" to sellerId,
                    "status" to SaleStatus.PENDING_BUYER,
                    "sellerConfirmedAt" to
                            FieldValue.serverTimestamp()
                )
            )
            // Hide the listing from public feeds when
            // the seller confirms the exchange.
            // salePending, not sold: the item is reserved but the buyer has not confirmed
            // receipt, and the sold flag is only set once the rating completes the sale.
            transaction.update(
                listingRef,
                "salePending",
                true
            )
        }
            .addOnSuccessListener {
                onSuccess()
            }
            .addOnFailureListener { error ->
                onError(error)
            }
    }

    /**
     * Buyer confirms they received the item: step two of the handshake. Moves the sale to
     * AWAITING_RATING only. The listing stays reserved (salePending) until the mandatory rating
     * is submitted, which is what finally marks it sold.
     */
    fun confirmPurchase(
        conversationId: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        val currentUserId =
            FirebaseAuth.getInstance().currentUser?.uid

        if (currentUserId.isNullOrBlank()) {
            onError(Exception("Please sign in first"))
            return
        }

        if (conversationId.isBlank()) {
            onError(Exception("Conversation ID is missing"))
            return
        }

        val transactionRef =
            transactionsRef.document(conversationId)

        val conversationRef =
            db.collection("conversations")
                .document(conversationId)

        db.runTransaction { transaction ->

            // Retrieve the actual conversation.
            val conversation =
                transaction.get(conversationRef)

            if (!conversation.exists()) {
                throw Exception("Conversation not found")
            }

            val buyerId =
                conversation.getString("buyerId").orEmpty()

            val sellerId =
                conversation.getString("sellerId").orEmpty()

            val listingId =
                conversation.getString("listingId").orEmpty()

            // Only the actual buyer can confirm.
            if (buyerId != currentUserId) {
                throw Exception(
                    "Only the buyer can confirm the purchase"
                )
            }

            if (
                sellerId.isBlank() ||
                sellerId == buyerId ||
                listingId.isBlank()
            ) {
                throw Exception("Invalid conversation details")
            }

            // Retrieve the sale transaction.
            val sale = transaction.get(transactionRef)

            if (!sale.exists()) {
                throw Exception(
                    "The seller has not confirmed this sale yet"
                )
            }

            // Verify that this sale belongs to this conversation.
            // All four identifiers must agree, so a sale document written for a different
            // listing or pairing cannot be advanced through this chat.
            if (
                sale.getString("buyerId") != buyerId ||
                sale.getString("sellerId") != sellerId ||
                sale.getString("listingId") != listingId ||
                sale.getString("conversationId") != conversationId
            ) {
                throw Exception(
                    "Sale details do not match this conversation"
                )
            }

            // The seller must confirm before the buyer.
            // Requiring exactly PENDING_BUYER also makes a repeated tap harmless: once the sale
            // has moved on, the second attempt fails instead of resetting the timestamps.
            if (
                sale.getString("status") !=
                SaleStatus.PENDING_BUYER
            ) {
                throw Exception(
                    "This purchase is not awaiting confirmation"
                )
            }

            // Buyer confirmed: rating is now required.
            // The chat is locked from here on, so the exchange cannot be renegotiated after
            // both sides agreed it happened.
            transaction.update(
                transactionRef,
                mapOf(
                    "status" to SaleStatus.AWAITING_RATING,
                    "buyerConfirmedAt" to
                            FieldValue.serverTimestamp()
                )
            )
        }
            .addOnSuccessListener {
                onSuccess()
            }
            .addOnFailureListener { error ->
                onError(error)
            }
    }

}
