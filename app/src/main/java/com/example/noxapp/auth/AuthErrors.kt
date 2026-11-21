// Maps Firebase authentication and database failures to student-facing messages.

package com.example.noxapp.auth

import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.firestore.FirebaseFirestoreException

/**
 * Turns Firebase exceptions into short messages a student can act on.
 *
 * The Firebase SDK reports failures as typed exception classes rather than error-code strings,
 * so matching on the class is the supported way to tell "wrong password" apart from "no account".
 * Every auth screen shows the result in a Toast instead of leaking raw SDK wording.
 */
object AuthErrors {
    fun message (e: Exception): String = when (e) {
        // run through each error
        is FirebaseAuthUserCollisionException -> "An account with this email already exists. Try logging in."
        // Firebase itself only requires 6 characters; the 8-character minimum is the app's own
        // rule enforced on the sign-up form, so the message quotes the stricter policy.
        is FirebaseAuthWeakPasswordException -> "Password must have at least 8 characters."
        is FirebaseAuthInvalidCredentialsException -> "Incorrect email or password."
        is FirebaseAuthRecentLoginRequiredException -> "Please sign in again and try that."
        is FirebaseAuthInvalidUserException -> "Email is not linked to an account, try creating an account."
        // Firebase temporarily blocks an account after repeated failed sign-ins; waiting is the
        // only fix, so the message says so instead of inviting another immediate retry.
        is FirebaseTooManyRequestsException -> "Too many failed attempts. Try again in a few minutes."
        is FirebaseNetworkException -> "No internet connection. Check your network and try again."
        // PERMISSION_DENIED here means Firestore Security Rules rejected the read, usually
        // because the email is not verified or the account's access window has ended.
        is FirebaseFirestoreException ->
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) "Access denied." else "Database error: ${e.code}"
        // Unknown failure: keep Firebase's own message when it has one, never show a blank Toast.
        else -> e.localizedMessage ?: "Something went wrong. Please try again."
    }
}