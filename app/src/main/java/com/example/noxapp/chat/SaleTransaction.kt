// Defines sale stages and transaction records for buyer-seller exchanges.

package com.example.noxapp.chat

import com.google.firebase.Timestamp

// The possible stages of a buyer-seller exchange.
// Plain string constants rather than an enum because the value is stored in Firestore as text
// and read back with getString(); an enum would need extra mapping and would break on old data.
object SaleStatus {
    // Still negotiating: messaging is open and no sale document exists yet.
    const val ACTIVE = "active"
    // Seller says the item was handed over; the listing is hidden and only the buyer may act.
    const val PENDING_BUYER = "pending_buyer"
    // Buyer says they received it; the mandatory seller rating is the last remaining step.
    const val AWAITING_RATING = "awaiting_rating"
    // Rating stored, listing marked sold. Terminal state.
    const val COMPLETED = "completed"
}

/**
 * Represents one purchase transaction, stored at saleTransactions/{conversationId} so one
 * conversation can only ever produce one sale. Defaults exist for Firestore's toObject()
 * mapping; [id] is filled in from the document id after the read.
 */
data class SaleTransaction(
    val id: String = "",
    val conversationId: String = "",
    val listingId: String = "",
    val buyerId: String = "",
    val sellerId: String = "",

    // Defaults to ACTIVE because a conversation with no sale document is still an open chat.
    val status: String = SaleStatus.ACTIVE,

    // Server timestamps recording who acted and when. They stay null until that step happens,
    // which is how the UI can tell an unstarted step from a finished one.
    val sellerConfirmedAt: Timestamp? = null,
    val buyerConfirmedAt: Timestamp? = null,
    val completedAt: Timestamp? = null
) {

    /**
     * Only the buyer can confirm receiving the item, and only while the sale waits on them.
     * This is a UI gate; the Firestore transaction in SaleTransactionRepository re-checks it
     * against stored data, because a client-side check alone could be bypassed.
     */
    fun canBuyerConfirm(userId: String): Boolean {
        return userId == buyerId &&
                status == SaleStatus.PENDING_BUYER
    }
}
