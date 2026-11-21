// Defines the listing model and shared price-label formatting.

package com.example.noxapp.listing.data

/**
 * In-memory model of one document in the Firestore "listings" collection.
 *
 * The defaults double as the fallbacks for missing or malformed fields (see [ListingFields]),
 * which is what keeps listings written by older app versions readable. Only [id] is a var: it
 * is assigned from the document id when a snapshot is converted, not stored by the form.
 */
data class Listing(
    var id: String = "",
    val title: String = "",
    val price: Double = 0.0,
    val category: String = "All",
    val condition: String = "Used",
    val description: String = "",
    val pickupLocation: String = "Ontario Tech (North Campus)",
    val imageUrls: List<String> = emptyList(),
    val sellerId: String = "",
    val sellerName: String = "",
    val featured: Boolean = false,
    // Set by the mark-as-sold flow; a missing Firestore field reads as false, so every
    // listing written before that flow existed stays on the Listings tab.
    val sold: Boolean = false,
    val salePending: Boolean = false,
    // The server writes the real creation time (see ListingRepo.createListing); this device
    // clock default only stands in for listings that have not been persisted yet.
    val createdAt: Long = System.currentTimeMillis(),
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    // Listing signals. Listings written before these fields existed have no viewCount or
    // previousPrice in Firestore, and a missing field reads as the default: 0 views, no drop.
    val viewCount: Long = 0L,
    val previousPrice: Double? = null
)

/**
 * Price label shared by the listing cards, the detail sheet, the report email and the post form.
 *
 * Whole dollars print without a decimal part. Cents are kept when the seller entered them, so a
 * listing priced at 12.50 is not advertised as 12 on the card while the edit form still shows 12.5.
 * Returns the number only; callers add their own currency sign.
 */
fun formatPrice(price: Double): String =
    if (price % 1.0 == 0.0) price.toInt().toString() else price.toString()