// Initializes the Firebase backend and saved app theme at process startup.

package com.example.noxapp

import android.app.Application
import android.content.pm.ApplicationInfo
import com.example.noxapp.core.Prefs
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Process-wide entry point that runs before any Activity. It picks the Firebase backend
 * (production or local emulators) and applies the student's saved theme so every screen,
 * including the very first one, inflates with the right day/night resources.
 */
class NoxApp : Application() {

    companion object {
        // TEMPORARY: local Firebase testing only.
        // Change to false before sharing the finished code.
        private const val USE_LOCAL_FIREBASE_EMULATORS = false
    }

    override fun onCreate() {
        super.onCreate()

        // FLAG_DEBUGGABLE is only set on debug builds, so it acts as a second guard
        // even if the constant above is accidentally left on.
        val isDebugBuild =
            (applicationInfo.flags and
                    ApplicationInfo.FLAG_DEBUGGABLE) != 0

        // Never redirect a release build to local emulators.
        // useEmulator must run before any other Firebase call, otherwise the SDK has already
        // opened a connection to production. 10.0.2.2 is the Android emulator's alias for the
        // host machine's localhost; 9099 and 8080 are the default Auth and Firestore emulator ports.
        if (isDebugBuild && USE_LOCAL_FIREBASE_EMULATORS) {

            FirebaseAuth.getInstance().useEmulator(
                "10.0.2.2",
                9099
            )

            FirebaseFirestore.getInstance().useEmulator(
                "10.0.2.2",
                8080
            )
        }

        // Keep the existing NOX theme functionality.
        Prefs.applyTheme(this)
    }
}
