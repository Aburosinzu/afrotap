package com.afrotap.app

import android.content.Context
import android.content.SharedPreferences
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import java.security.MessageDigest
import java.util.UUID

/**
 * V43 native Google sign-in via Credential Manager: Android's own
 * account picker, no browser, so users never see the Supabase
 * project reference on a Google consent page. Free — no custom
 * domain needed. Needs (GOOGLE_SETUP.md §7):
 *  - an Android OAuth client in Google Cloud for package
 *    com.afrotap.app + the signing SHA-1, and
 *  - the existing WEB client ID in Backend.GOOGLE_WEB_CLIENT_ID
 *    (public identifier; the secret stays in Supabase only).
 * Until the web client ID is set, [available] is false and every
 * caller falls back to the browser flow automatically.
 */
object GoogleNative {

    fun available(sp: SharedPreferences): Boolean =
        Backend.googleNativeReady(sp)

    class NativeResult(val idToken: String, val rawNonce: String)

    /** User backed out of the picker — not an error, no fallback. */
    class Cancelled : Exception("cancelled")

    /** Picker unavailable/failed — caller may use browser flow. */
    class Unavailable(message: String) : Exception(message)

    /**
     * Show the account picker and return a Google ID token plus
     * the raw nonce (Google receives its SHA-256; Supabase gets
     * the raw value to verify against the token). Suspends; call
     * from a coroutine with an Activity context.
     */
    suspend fun requestIdToken(
        ctx: Context, sp: SharedPreferences,
    ): NativeResult {
        val webClientId = Backend.googleWebClientId(sp)
        if (webClientId.isBlank())
            throw Unavailable("web client id not set")
        val rawNonce = UUID.randomUUID().toString()
        val hashedNonce = MessageDigest.getInstance("SHA-256")
            .digest(rawNonce.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(false)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(false)
            .setNonce(hashedNonce)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(option)
            .build()
        val response = try {
            CredentialManager.create(ctx).getCredential(ctx, request)
        } catch (e: GetCredentialCancellationException) {
            throw Cancelled()
        } catch (e: NoCredentialException) {
            throw Unavailable("no google account on device")
        } catch (e: GetCredentialException) {
            throw Unavailable(e.message ?: "credential error")
        }
        val cred = response.credential
        if (cred is CustomCredential &&
            cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            val token = GoogleIdTokenCredential.createFrom(cred.data)
            return NativeResult(token.idToken, rawNonce)
        }
        throw Unavailable("unexpected credential type")
    }
}
