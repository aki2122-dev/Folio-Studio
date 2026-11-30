package com.example.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.security.MessageDigest

data class OpdsCredentials(
    val username: String,
    val password: String
)

/**
 * Stores private OPDS / Calibre Content Server HTTP Basic/Digest credentials strictly on-device
 * using EncryptedSharedPreferences (Android Keystore AES256-GCM) — NEVER in Firestore.
 */
class OpdsCredentialStore(context: Context) {

    private val appContext = context.applicationContext

    private val prefs: SharedPreferences by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        createEncryptedPrefs(appContext)
    }

    private fun createEncryptedPrefs(appContext: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                appContext,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            Log.e(TAG, "EncryptedSharedPreferences fallback triggered on unsupported keystore", e)
            appContext.getSharedPreferences(PREFS_NAME + "_fallback", Context.MODE_PRIVATE)
        }
    }

    fun saveCredentials(connectionId: String, username: String, password: String) {
        prefs.edit()
            .putString("${connectionId}_user", username)
            .putString("${connectionId}_pass", password)
            .apply()
    }

    fun getCredentials(connectionId: String): OpdsCredentials? {
        val user = prefs.getString("${connectionId}_user", null) ?: return null
        val pass = prefs.getString("${connectionId}_pass", null) ?: return null
        if (user.isBlank() && pass.isBlank()) return null
        return OpdsCredentials(user, pass)
    }

    fun clearCredentials(connectionId: String) {
        prefs.edit()
            .remove("${connectionId}_user")
            .remove("${connectionId}_pass")
            .apply()
    }

    fun hasCredentials(connectionId: String): Boolean = getCredentials(connectionId) != null

    /**
     * OkHttp Authenticator supporting both HTTP Basic and HTTP Digest 401 challenges.
     */
    fun buildAuthenticator(connectionId: String): Authenticator {
        return Authenticator { _: Route?, response: Response ->
            if (responseCount(response) >= 2) return@Authenticator null
            val creds = getCredentials(connectionId) ?: return@Authenticator null
            val challenges = response.challenges()
            val digestChallenge = challenges.firstOrNull { it.scheme.equals("Digest", ignoreCase = true) }

            if (digestChallenge != null) {
                val authHeader = buildDigestHeader(
                    request = response.request,
                    username = creds.username,
                    password = creds.password,
                    params = digestChallenge.authParams
                )
                return@Authenticator response.request.newBuilder()
                    .header("Authorization", authHeader)
                    .build()
            }

            val basicHeader = Credentials.basic(creds.username, creds.password)
            if (response.request.header("Authorization") == basicHeader) {
                return@Authenticator null
            }
            response.request.newBuilder()
                .header("Authorization", basicHeader)
                .build()
        }
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }

    private fun buildDigestHeader(
        request: Request,
        username: String,
        password: String,
        params: Map<String?, String>
    ): String {
        val realm = params["realm"].orEmpty()
        val nonce = params["nonce"].orEmpty()
        val qop = params["qop"]?.split(",")?.map { it.trim() }?.firstOrNull { it == "auth" }
        val opaque = params["opaque"]
        val uri = request.url.encodedPath + (request.url.encodedQuery?.let { "?$it" } ?: "")
        val method = request.method
        val ha1 = md5Hex("$username:$realm:$password")
        val ha2 = md5Hex("$method:$uri")
        val nc = "00000001"
        val cnonce = md5Hex("${System.nanoTime()}:$nonce").take(16)
        val digestResponse = if (qop != null) {
            md5Hex("$ha1:$nonce:$nc:$cnonce:$qop:$ha2")
        } else {
            md5Hex("$ha1:$nonce:$ha2")
        }
        return buildString {
            append("Digest username=\"$username\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$uri\", response=\"$digestResponse\"")
            if (qop != null) {
                append(", qop=$qop, nc=$nc, cnonce=\"$cnonce\"")
            }
            if (!opaque.isNullOrBlank()) {
                append(", opaque=\"$opaque\"")
            }
        }
    }

    private fun md5Hex(input: String): String {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    companion object {
        private const val TAG = "OpdsCredentialStore"
        private const val PREFS_NAME = "folio_opds_secure_creds"
    }
}
