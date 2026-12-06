package com.sanctum.tower.app

import android.content.Context
import android.content.Intent
import android.util.Base64
import androidx.core.content.edit
import com.sanctum.tower.BuildConfig
import com.sanctum.tower.HailApp
import java.security.MessageDigest
import java.security.SecureRandom

object HailApi {
    private const val API_AUTH_PREFS = "sanctum_api_auth"
    private const val KEY_INTERNAL_API_TOKEN = "internal_api_token"
    private const val TOKEN_BYTE_LENGTH = 32

    const val EXTRA_API_TOKEN = "${BuildConfig.APPLICATION_ID}.extra.API_TOKEN"

    /** @since 0.5.0 */
    const val ACTION_LAUNCH = "${BuildConfig.APPLICATION_ID}.action.LAUNCH"

    /** @since 0.5.0 */
    const val ACTION_FREEZE = "${BuildConfig.APPLICATION_ID}.action.FREEZE"

    /** @since 0.5.0 */
    const val ACTION_UNFREEZE = "${BuildConfig.APPLICATION_ID}.action.UNFREEZE"

    /** @since 1.1.0 */
    const val ACTION_FREEZE_TAG = "${BuildConfig.APPLICATION_ID}.action.FREEZE_TAG"

    /** @since 1.1.0 */
    const val ACTION_UNFREEZE_TAG = "${BuildConfig.APPLICATION_ID}.action.UNFREEZE_TAG"

    /** @since 0.5.0 */
    const val ACTION_FREEZE_ALL = "${BuildConfig.APPLICATION_ID}.action.FREEZE_ALL"

    /** @since 0.5.0 */
    const val ACTION_UNFREEZE_ALL = "${BuildConfig.APPLICATION_ID}.action.UNFREEZE_ALL"

    /** @since 1.0.0 */
    const val ACTION_FREEZE_NON_WHITELISTED =
        "${BuildConfig.APPLICATION_ID}.action.FREEZE_NON_WHITELISTED"

    /** @since 1.3.0 */
    const val ACTION_FREEZE_AUTO = "${BuildConfig.APPLICATION_ID}.action.FREEZE_AUTO"

    /** @since 0.6.0 */
    const val ACTION_LOCK = "${BuildConfig.APPLICATION_ID}.action.LOCK"

    /** @since 0.6.0 */
    const val ACTION_LOCK_FREEZE = "${BuildConfig.APPLICATION_ID}.action.LOCK_FREEZE"

    @Synchronized
    fun getOrCreateToken(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(API_AUTH_PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_INTERNAL_API_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing
        val bytes = ByteArray(TOKEN_BYTE_LENGTH)
        SecureRandom().nextBytes(bytes)
        val generated = Base64.encodeToString(bytes, Base64.NO_WRAP)
        prefs.edit { putString(KEY_INTERNAL_API_TOKEN, generated) }
        return generated
    }

    fun verifyToken(context: Context, candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        val expected = getOrCreateToken(context)
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            candidate.toByteArray(Charsets.UTF_8)
        )
    }

    fun Intent.withInternalToken(context: Context? = null): Intent {
        runCatching {
            val ctx = context ?: HailApp.app
            putExtra(EXTRA_API_TOKEN, getOrCreateToken(ctx))
        }
        return this
    }

    fun getActionIntent(action: String, context: Context? = null): Intent =
        Intent(action).withInternalToken(context)

    fun getIntentForPackage(action: String, packageName: String) =
        Intent(action)
            .putExtra(HailData.KEY_PACKAGE, packageName)
            .withInternalToken()

    fun Intent.addTag(tag: String) = putExtra(HailData.KEY_TAG, tag)

    fun getIntentForTag(action: String, tag: String) =
        Intent(action)
            .addTag(tag)
            .withInternalToken()
}