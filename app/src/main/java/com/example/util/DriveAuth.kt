package com.example.util

import android.app.PendingIntent
import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed class DriveAuthResult {
    /** Drive access is granted; [accessToken] is short-lived (about an hour) and is asked for again on every backup. */
    data class Token(val accessToken: String, val email: String?) : DriveAuthResult()

    /** The user still has to pick an account / allow access. Launch [pendingIntent] from an Activity. */
    class NeedsConsent(val pendingIntent: PendingIntent) : DriveAuthResult()

    data class Failed(val message: String) : DriveAuthResult()
}

/**
 * Asks Google for permission to use ONLY the hidden "app data" folder of the user's Drive (scope drive.appdata).
 * That folder belongs to this app alone: the app cannot see any of the user's other Drive files, and the backup
 * file is not shown in the normal Drive file list.
 *
 * Once the user has allowed it, [authorize] returns a token silently, which is what lets the background backup
 * run without any screen.
 */
object DriveAuth {
    const val SCOPE_DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"

    suspend fun authorize(context: Context): DriveAuthResult {
        return try {
            val request = AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(SCOPE_DRIVE_APPDATA), Scope("email")))
                .build()
            val result = Identity.getAuthorizationClient(context.applicationContext)
                .authorize(request)
                .awaitResult()

            if (result.hasResolution()) {
                val pending = result.pendingIntent
                    ?: return DriveAuthResult.Failed("Google did not return a sign-in screen. Try again.")
                DriveAuthResult.NeedsConsent(pending)
            } else {
                val token = result.accessToken
                    ?: return DriveAuthResult.Failed("Google did not return an access token. Try again.")
                val email = try {
                    result.toGoogleSignInAccount()?.email
                } catch (e: Exception) {
                    null
                }
                DriveAuthResult.Token(token, email)
            }
        } catch (e: Exception) {
            DriveAuthResult.Failed(friendly(e))
        }
    }

    private fun friendly(e: Exception): String {
        val m = e.message.orEmpty()
        return when {
            // 10 = DEVELOPER_ERROR: the app's package name / signing key is not registered in Google Cloud
            m.contains("10:") || m.contains("DEVELOPER_ERROR", true) ->
                "Google sign-in is not set up for this build of the app (package name or signing key SHA-1 is not registered in Google Cloud). See DRIVE_BACKUP_SETUP.md."
            m.contains("16:") || m.contains("Cancel", true) -> "Google sign-in was cancelled."
            m.contains("7:") || m.contains("NETWORK", true) -> "No internet connection."
            m.isBlank() -> "Google sign-in failed."
            else -> "Google sign-in failed: $m"
        }
    }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { if (cont.isActive) cont.resume(it) }
    addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
