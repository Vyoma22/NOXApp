// Gates screen startup on account eligibility before allowing Firestore-backed work.

package com.example.noxapp.core

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.noxapp.auth.AccessState
import com.example.noxapp.auth.AuthRepo
import com.example.noxapp.auth.LoginActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Re-checks access when a screen starts, then runs [onAllowed].
 *
 * Called from onStart of the Firestore-backed screens (Home, Browse, Chat inbox and
 * conversation, Profile).
 * It grants [onAllowed] only when AuthRepo reports Allowed: signed in, email verified, and
 * still inside the graduation-based access window. Anything else is routed to login.
 *
 * Every screen that reads Firestore needs the same gate. The graduation lockout and the verified
 * email flag can change while the app is backgrounded, and a listener restarted without the check
 * answers with permission errors instead of routing through the existing login flow.
 *
 * A check that fails outright (offline, Firebase hiccup) answers null and keeps the current screen:
 * clearing the task and bouncing through login is worse than showing what is already loaded.
 *
 * Returns the Job so the screen can cancel it in onStop.
 */
fun AppCompatActivity.checkAccessOnStart(onAllowed: () -> Unit): Job =
    lifecycleScope.launch {
        val state = try {
            AuthRepo.checkAccess()
        } catch (cancelled: CancellationException) {
            // Cancellation is lifecycle machinery (onStop), not a Firebase failure: rethrow so
            // structured concurrency unwinds properly instead of treating it as "offline".
            throw cancelled
        } catch (_: Exception) {
            null
        }
        // A signed-out result can be synchronous, before ON_START is dispatched.
        // onStop cancels this job, so no lifecycle-state check may skip the gate here.
        if (isFinishing || isDestroyed) return@launch
        if (state == null) return@launch
        // Denied (signed out, unverified, or expired): login re-runs checkAccess and picks the
        // right destination, so the gate itself never needs to know which screen to show.
        if (state != AccessState.Allowed) {
            goTo(LoginActivity::class.java)
            return@launch
        }
        onAllowed()
    }