// Manages Firebase authentication, student profiles, and account access eligibility.

package com.example.noxapp.auth

import com.google.firebase.Timestamp
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import java.util.Date

/**
 * The possible outcomes of [AuthRepo.checkAccess]. Auth screens and the shared access gate
 * route on this: only [Allowed] may enter the app, every other state maps to a specific screen
 * or dialog. [Expired] carries the end date so the login screen can tell the student when
 * their access ran out.
 */
sealed interface AccessState {
    /** No Firebase session (never signed in, signed out, or account deleted/expired). */
    data object SignedOut : AccessState
    /** Signed in but the verification link has not been clicked yet. */
    data object NeedsVerification : AccessState
    /** The graduation month has passed, so the student is no longer eligible for NOX. */
    data class Expired(val endedOn: Date) : AccessState
    /** Signed in, email verified, and still inside the access window. */
    data object Allowed : AccessState
}

/**
 * The single gateway between the app and Firebase Auth plus the "users" profile collection.
 * All network calls are suspend functions (Task.await) so Activities can run them from
 * lifecycleScope without blocking the main thread. It owns the two eligibility rules:
 * a school email domain at sign-up and a graduation-based expiry checked on every access check.
 */
object AuthRepo {
    private val auth get() = FirebaseAuth.getInstance()
    private val users get() = FirebaseFirestore.getInstance().collection("users")

    // Re-checking the account on every screen start is slow and fails on flaky networks.
    // A short allowance keeps tab switches instant after one successful check.
    private const val ACCESS_CACHE_MS = 60_000L
    // Volatile because checkAccess runs on coroutine dispatchers, not only the main thread.
    @Volatile private var allowedAt = 0L

    fun isSignedIn(): Boolean = auth.currentUser != null
    fun currentEmail(): String? = auth.currentUser?.email
    fun signOut() {
        // Drop the cache first so the next account is never trusted by this one's allowance.
        allowedAt = 0L
        auth.signOut()
    }

    /**
     * Registers a student in three steps: create the Firebase Auth user, write the Firestore
     * profile, then send the verification email. Non-school domains are rejected before any
     * account exists, and a failure part-way through rolls the auth user back so the email
     * is not left stuck as "already registered".
     */
    suspend fun signUp(name: String, email: String, password: String, gradMonth: Int, gradYear: Int) {
        val school = requireNotNull(EmailValidator.schoolFor(email)) {
            // Only Ontario Tech and Durham College domains may join; this keeps NOX student-only.
            "Entered Email Domain not allowed"
        }
        // valid email? --> create account
        val user = requireNotNull(auth.createUserWithEmailAndPassword(email, password).await().user)

        try {
            // The profile document is keyed by the auth uid, so Security Rules can tie every
            // later read/write to the signed-in user. The expiry is derived from the graduation
            // date once, here, and stored as an absolute timestamp for checkAccess to compare.
            val profile = hashMapOf(
                "displayName" to name,
                "email" to user.email,  // Firebase's copy, so it exactly matches the auth token
                "school" to school,
                "gradMonth" to gradMonth,
                "gradYear" to gradYear,
                "accessExpiresAt" to Timestamp(GradDate.accessExpiresAt(gradMonth, gradYear)),
                "createdAt" to FieldValue.serverTimestamp(),
            )
            users.document(user.uid).set(profile).await()

            // this is where we call the verification email link!
            user.sendEmailVerification().await()
        } catch (e: Exception) {
            // Roll back the half-created account: if the profile write or the verification
            // email failed, keeping the auth user would make every retry fail with
            // "email already exists". Deleting it lets the student simply try again.
            user.delete().await()
            throw e
        }
    }

    /** Signs in with email/password; Firebase persists the session across app launches. */
    suspend fun signIn(email: String, password: String) {
        auth.signInWithEmailAndPassword(email, password).await()
    }

    /** Sends a fresh verification link; the previous link may have expired or been lost. */
    suspend fun resendVerification() {
        auth.currentUser?.sendEmailVerification()?.await()
    }

    /** Firebase emails the reset link itself; the app never handles the token. */
    suspend fun sendPasswordReset(email: String) {
        auth.sendPasswordResetEmail(email).await()
    }

    /** Firebase requires a fresh sign-in before password or account changes. */
    suspend fun reauthenticate(password: String) {
        val user = auth.currentUser ?: error("Not signed in")
        val email = user.email ?: error("Account has no email")
        user.reauthenticate(EmailAuthProvider.getCredential(email, password)).await()
    }

    /** Changes the password, reauthenticating first because Firebase rejects stale sessions. */
    suspend fun changePassword(currentPassword: String, newPassword: String) {
        reauthenticate(currentPassword)
        val user = auth.currentUser ?: error("Not signed in")
        user.updatePassword(newPassword).await()
    }

    /** Deletes the Firebase Auth user; Settings removes the Firestore data beforehand. */
    suspend fun deleteCurrentUser() {
        val user = auth.currentUser ?: error("Not signed in")
        user.delete().await()
        // The deleted account must not keep its access allowance.
        allowedAt = 0L
    }

    /**
     * Decides whether the current user may use the app: signed in, email verified, and still
     * inside the graduation-based access window. Cheap local checks run first; the network
     * reload and profile read only happen when the short-lived cache has lapsed. Any state
     * other than Allowed also clears the cache, and expiry/deletion sign the user out so the
     * login screen can explain what happened.
     */
    suspend fun checkAccess(): AccessState {
        val cached = auth.currentUser ?: return AccessState.SignedOut
        if (allowedAt > 0L && System.currentTimeMillis() - allowedAt < ACCESS_CACHE_MS) {
            return AccessState.Allowed
        }

        try {
            cached.reload().await() // reload asks for verified flag from firebase, the phone doesn't know on its own
        } catch (e: FirebaseAuthInvalidUserException) {
            // The account was deleted or disabled in the Firebase console
            allowedAt = 0L
            auth.signOut()
            return AccessState.SignedOut
        }
        val user = auth.currentUser ?: return AccessState.SignedOut
        if (!user.isEmailVerified) {
            allowedAt = 0L
            return AccessState.NeedsVerification
        }

        // Get a fresh ID token so Security Rules see email_verified = true. Without the forced
        // refresh the cached token could still say false and the profile read below would be
        // rejected even though the user just verified.
        user.getIdToken(true).await()

        // Verification is checked before this read because the Security Rules require a
        // verified email; reading first would fail with permission-denied instead of routing
        // the user to the verify screen.
        val expiresAt = users.document(user.uid).get().await()
            .getTimestamp("accessExpiresAt")?.toDate()
        if (expiresAt == null) {
            // No profile (e.g. deleted by hand during testing) Treat as signed out
            allowedAt = 0L
            auth.signOut()
            return AccessState.SignedOut
        }
        // Graduation lockout: once the stored expiry is in the past the student is signed out
        // and login shows the "access ended" dialog with the date.
        if (!expiresAt.after(Date())) {
            allowedAt = 0L
            auth.signOut()
            return AccessState.Expired(expiresAt)
        }
        // All three gates passed; start the short allowance so tab switches skip the network.
        allowedAt = System.currentTimeMillis()
        return AccessState.Allowed
    }

}