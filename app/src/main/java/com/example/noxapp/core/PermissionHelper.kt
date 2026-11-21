// Shares runtime permission checks and denial recovery dialogs across screens.

package com.example.noxapp.core

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Shared runtime-permission plumbing (camera, photos) so every screen handles denial the same
 * way: check first, and when the OS refuses, explain why the feature needs the permission and
 * offer the only remaining recovery path.
 */
object PermissionHelper {

    /** True only when every listed permission is currently granted. */
    fun hasAll(context: Context, vararg permissions: String): Boolean =
        permissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    /**
     * Checks whether the user selected "Don't ask again" (or denied twice on Android 11+).
     * Call this ONLY inside the ActivityResultCallback after a permission comes back denied:
     * shouldShowRequestPermissionRationale is also false before the very first ask, so calling
     * it earlier would misread a first-time user as permanently denied.
     */
    fun isPermanentlyDenied(activity: Activity, permissions: Array<String>): Boolean =
        permissions.any { perm ->
            !hasAll(activity, perm) &&
                    !ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
        }

    /**
     * Shows a clear explanation dialog when a user denies a permission.
     * Offers "Open Settings" if permanently denied, or "Try Again" if they can still be prompted.
     */
    fun showDeniedDialog(
        activity: Activity,
        title: String,
        message: String,
        permanentlyDenied: Boolean,
        onRetry: (() -> Unit)? = null
    ) {
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Not Now", null)

        if (permanentlyDenied) {
            // Android will never show the system prompt again for this permission, so the
            // app's own Settings page is the only place the user can still grant it.
            builder.setPositiveButton("Open Settings") { _, _ ->
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", activity.packageName, null)
                )
                activity.startActivity(intent)
            }
        } else if (onRetry != null) {
            builder.setPositiveButton("Try Again") { _, _ -> onRetry() }
        }

        builder.show()
    }
}