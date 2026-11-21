// Defines separate private account and public seller profile models.

package com.example.noxapp.profile

import com.google.firebase.Timestamp

/**
 * The signed-in student's private account document, `users/{uid}`, readable only by its owner.
 * Every field has a default so Firestore deserialization gets the no-argument constructor it
 * requires; [uid] is a var because it is filled from the document id after reading, not stored
 * as a field. See [SellerProfile] for the public projection other students may read.
 */
data class UserProfile(
    var uid: String = "",
    val displayName: String? = null,
    val email: String? = null,
    val school: String? = null,
    val gradMonth: Long? = null,
    val gradYear: Long? = null,
    // Set at sign-up to the first day of the month after graduation (see GradDate); the shared
    // access gate re-checks it when the Firestore-backed screens start.
    val accessExpiresAt: Timestamp? = null,
    val createdAt: Timestamp? = null,
    // Private to the owner: the ids this student hearted. Never copied into SellerProfile.
    val savedItemIds: List<String> = emptyList(),
    // A missing count means the seller has no ratings yet.
    val rating: Double = 0.0,
    val ratingCount: Long = 0L
)

/**
 * The part of a student's profile that other students may read.
 *
 * `users/{uid}` is owner-only account data; `sellerProfiles/{uid}` is the public projection.
 * They are separate documents because Firestore rules hide whole documents, never individual
 * fields: a single readable profile would expose savedItemIds and the account email too.
 *
 * This type deliberately has no email, savedItemIds or accessExpiresAt, so a screen that shows
 * a seller cannot reach them by accident.
 */
data class SellerProfile(
    val uid: String = "",
    val displayName: String? = null,
    val school: String? = null,
    val gradYear: Long? = null,
    val rating: Double = 0.0,
    val ratingCount: Long = 0L
)
