/**
 * Email Validator
 * Decides whether student is from Ontech or Durham college.
 *
 * This gives feedback in the app
 * */

package com.example.noxapp.auth

/**
 * Single source of truth for the school-email restriction: only the two campus domains may
 * register, which keeps the marketplace limited to students. Login, sign-up and AuthRepo all
 * call in here so the rule cannot drift between screens.
 */
object EmailValidator {

    // Maps each allowed domain to the school name saved on the user's Firestore profile.
    private val ALLOWED_DOMAINS = mapOf(
        "ontariotechu.net" to "Ontario Tech University",
        "dcmail.ca" to "Durham College"
    )

    // Returns the school, or null if the domain isn't allowed
    fun schoolFor(email: String): String? {
        // Normalise first so stray spaces or capitals cannot slip past the domain check.
        val normalized = email.trim().lowercase()
        val at = normalized.indexOf('@')
        // One @ and must have something before it
        if (at <= 0 || at != normalized.lastIndexOf('@')) return null
        // Exact map lookup on everything after the @: look-alike domains such as
        // "ontariotechu.net.example.com" fail because they are not keys in the map.
        return ALLOWED_DOMAINS[normalized.substring(at + 1)]
    }

    /** Convenience check for form validation when the school name itself is not needed. */
    fun isAllowed(email: String): Boolean = schoolFor(email) != null

}