package com.example.noxapp.chat

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

/**
 * The buyer's review of one completed exchange, stored at sellerRatings/{conversationId}.
 * Keying it by conversation is what makes a rating one-per-sale. There is no id field because
 * the conversation id is already the document id.
 */
data class SellerRatingRecord(
    val conversationId: String = "",
    val listingId: String = "",
    val buyerId: String = "",
    val sellerId: String = "",
    // 0 means "not rated" and is never written; a stored rating is always 1..5.
    val stars: Int = 0,
    val review: String = ""
)

/**
 * Reads and writes seller ratings, and finishes the sale in the same atomic step.
 *
 * Only the buyer of an AWAITING_RATING sale may rate, and only once. The seller's public average
 * and rating count are NOT updated here: a Cloud Function triggered on the new sellerRatings
 * document recomputes them with admin rights, because clients are not allowed to write another
 * student's reputation fields.
 */
object SellerRatingRepository {

    private val db by lazy { FirebaseFirestore.getInstance() }
    private val ratingsRef by lazy { db.collection("sellerRatings") }
    private val transactionsRef by lazy { db.collection("saleTransactions") }

    /**
     * Streams this conversation's rating so both sides can see the review once it exists.
     * Any error or missing document is reported as null (no rating yet) rather than surfaced,
     * since an absent rating is the normal state for most of the sale.
     */
    fun listenToRating(
        conversationId: String,
        onUpdate: (SellerRatingRecord?) -> Unit
    ): ListenerRegistration? {
        if (conversationId.isBlank() || FirebaseAuth.getInstance().currentUser == null) {
            onUpdate(null)
            return null
        }
        return ratingsRef.document(conversationId).addSnapshotListener { snapshot, error ->
            if (error != null || snapshot == null || !snapshot.exists()) {
                onUpdate(null)
                return@addSnapshotListener
            }
            onUpdate(snapshot.toObject(SellerRatingRecord::class.java))
        }
    }

    /**
     * Saves the buyer's rating and completes the sale: writes the review, flips the sale to
     * COMPLETED and marks the listing sold while clearing salePending. All three writes succeed
     * or fail together, so a listing can never end up sold without a rating behind it.
     */
    fun submitRating(
        conversationId: String,
        stars: Int,
        review: String,
        onSuccess: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        val currentUserId = FirebaseAuth.getInstance().currentUser?.uid
        if (currentUserId.isNullOrBlank()) {
            onError(Exception("Please sign in first"))
            return
        }
        if (conversationId.isBlank()) {
            onError(Exception("Conversation ID is missing"))
            return
        }
        // Cheap local validation first so an obviously bad submission never costs a round trip.
        if (stars !in 1..5) {
            onError(Exception("Please select 1 to 5 stars"))
            return
        }

        // The review is optional, but its length is capped to keep the summary card readable.
        val cleanReview = review.trim()
        if (cleanReview.length > 500) {
            onError(Exception("Review cannot exceed 500 characters"))
            return
        }

        // All three documents share the conversation id, which keeps the lookup trivial and
        // guarantees a sale, its rating and its chat always refer to the same exchange.
        val saleRef = transactionsRef.document(conversationId)
        val ratingRef = ratingsRef.document(conversationId)
        val conversationRef = db.collection("conversations").document(conversationId)

        db.runTransaction { transaction ->
            // Every read happens before any write, as Firestore transactions require. The
            // existing rating is read even when it is expected to be absent, so a retry or a
            // second device cannot slip a duplicate rating past the check below.
            val sale = transaction.get(saleRef)
            val existingRating = transaction.get(ratingRef)
            val conversation = transaction.get(conversationRef)

            if (!sale.exists() || !conversation.exists()) {
                throw Exception("Purchase not found")
            }

            val buyerId = sale.getString("buyerId").orEmpty()
            val sellerId = sale.getString("sellerId").orEmpty()
            val listingId = sale.getString("listingId").orEmpty()

            val listingRef = db.collection("listings").document(listingId)
            val listing = transaction.get(listingRef)

            if (!listing.exists()) throw Exception("Listing no longer exists")
            if (listing.getString("sellerId") != sellerId) throw Exception("Listing seller does not match")
            // sold already true would mean this listing was completed through another sale, and
            // salePending must still be set: it is the proof that this handshake is the live one.
            if (listing.getBoolean("sold") == true) throw Exception("Listing is already sold")
            if (listing.getBoolean("salePending") != true) throw Exception("Listing is not awaiting completion")
            // Only the buyer rates, so a seller cannot inflate their own reputation.
            if (buyerId != currentUserId) throw Exception("Only the buyer can rate this seller")
            if (sellerId.isBlank() || sellerId == buyerId) throw Exception("Invalid seller information")

            // Cross-check the sale against the conversation so a tampered sale document cannot
            // point the rating at a different seller or listing.
            if (
                sale.getString("conversationId") != conversationId ||
                conversation.getString("buyerId") != buyerId ||
                conversation.getString("sellerId") != sellerId ||
                conversation.getString("listingId") != listingId
            ) {
                throw Exception("Purchase details do not match")
            }

            // Rating is the last step, so it is only accepted after the buyer confirmed receipt.
            if (sale.getString("status") != SaleStatus.AWAITING_RATING) {
                throw Exception("This purchase is not awaiting a rating")
            }
            // One rating per sale, enforced on stored data rather than on the button state.
            if (existingRating.exists()) {
                throw Exception("This purchase has already been rated")
            }

            // Creating this document is also the trigger for the backend function that folds
            // the stars into the seller's average rating and rating count.
            transaction.set(
                ratingRef,
                mapOf(
                    "conversationId" to conversationId,
                    "listingId" to listingId,
                    "buyerId" to buyerId,
                    "sellerId" to sellerId,
                    "stars" to stars,
                    "review" to cleanReview,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            )

            transaction.update(
                saleRef,
                mapOf(
                    "status" to SaleStatus.COMPLETED,
                    "completedAt" to FieldValue.serverTimestamp()
                )
            )

            // The sale is finished, so the reservation is released into a permanent sold state.
            // Clearing salePending matters: leaving it set would keep the listing in the
            // "awaiting completion" limbo even though it is now sold.
            transaction.update(
                listingRef,
                mapOf(
                    "sold" to true,
                    "salePending" to false
                )
            )
        }
            .addOnSuccessListener { onSuccess() }
            .addOnFailureListener { onError(it) }
    }
}