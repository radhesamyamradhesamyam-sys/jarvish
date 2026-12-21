package com.example.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Biometric-gated local credential & sensitive-note vault for Jarvish.
 *
 * Uses built-in platform APIs (zero external crypto/biometric Maven dependencies):
 *  - Android Keystore AES-256-GCM key to encrypt every stored entry at rest.
 *  - Platform BiometricPrompt (API 28+) with device-credential support (API 30+)
 *    and KeyguardManager check fallback on API 24–27.
 *  - Never logs plaintext values or key material, and never exposes values unless unlocked.
 */
class JarvishBiometricVault(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isBiometricAvailable(): Boolean = runCatching {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                val bm = appContext.getSystemService(BiometricManager::class.java)
                    ?: return@runCatching false
                bm.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                ) == BiometricManager.BIOMETRIC_SUCCESS
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                val bm = appContext.getSystemService(BiometricManager::class.java)
                    ?: return@runCatching false
                @Suppress("DEPRECATION")
                bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.M -> {
                val km = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                km?.isDeviceSecure == true
            }
            else -> false
        }
    }.getOrDefault(false)

    /**
     * Prompts the user for biometric or device-credential authentication before
     * unlocking vault entries or performing sensitive account workflows.
     */
    fun authenticate(
        activity: Activity,
        title: String = "Unlock Jarvish Vault",
        subtitle: String = "Verify your identity to access saved credentials",
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            val km = activity.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            if (km?.isDeviceSecure == true) {
                onError("Biometric unlock requires Android 9 or newer. Use your device lock settings.")
            } else {
                onError("Set a screen lock PIN, pattern, or biometric on this device to protect your vault.")
            }
            return
        }

        val executor = ContextCompat.getMainExecutor(activity)
        val cancellationSignal = CancellationSignal()

        runCatching {
            val builder = BiometricPrompt.Builder(activity)
                .setTitle(title)
                .setSubtitle(subtitle)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                )
            } else {
                builder.setNegativeButton("Cancel", executor) { _, _ ->
                    onError("Authentication cancelled.")
                }
            }

            builder.build().authenticate(
                cancellationSignal,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        onSuccess()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        val msg = errString?.toString()?.takeIf { it.isNotBlank() }
                            ?: "Authentication unavailable."
                        onError(msg)
                    }

                    override fun onAuthenticationFailed() {
                        // System prompt remains open for retry
                    }
                },
            )
        }.onFailure { err ->
            Log.w(TAG, "Unable to present biometric prompt", err)
            onError("Biometric verification is unavailable on this device.")
        }
    }

    /**
     * Encrypts and stores [value] under sanitized [label]. Returns false on blank input or error.
     */
    fun saveSecret(label: String, value: String): Boolean {
        val key = sanitizeLabel(label) ?: return false
        val trimmedValue = value.trim()
        if (trimmedValue.isEmpty() || trimmedValue.length > MAX_SECRET_LENGTH) return false

        return try {
            val secretKey = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val iv = cipher.iv
            val cipherText = cipher.doFinal(trimmedValue.toByteArray(StandardCharsets.UTF_8))
            val encoded = Base64.encodeToString(iv, Base64.NO_WRAP) +
                ":" +
                Base64.encodeToString(cipherText, Base64.NO_WRAP)
            prefs.edit().putString(ENTRY_PREFIX + key, encoded).apply()
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to encrypt vault entry", t)
            false
        }
    }

    /**
     * Decrypts and returns the secret stored under [label], or null if missing/unreadable.
     */
    fun readSecret(label: String): String? {
        val key = sanitizeLabel(label) ?: return null
        val stored = prefs.getString(ENTRY_PREFIX + key, null) ?: return null
        return try {
            val parts = stored.split(':', limit = 2)
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val cipherBytes = Base64.decode(parts[1], Base64.NO_WRAP)
            val secretKey = getOrCreateKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to decrypt vault entry", t)
            null
        }
    }

    fun listLabels(): List<String> = runCatching {
        prefs.all.keys
            .filter { it.startsWith(ENTRY_PREFIX) }
            .map { it.removePrefix(ENTRY_PREFIX) }
            .sorted()
    }.getOrDefault(emptyList())

    fun entryCount(): Int = listLabels().size

    fun deleteSecret(label: String): Boolean {
        val key = sanitizeLabel(label) ?: return false
        val fullKey = ENTRY_PREFIX + key
        if (!prefs.contains(fullKey)) return false
        prefs.edit().remove(fullKey).apply()
        return true
    }

    fun clearAll(): Boolean = runCatching {
        prefs.edit().clear().apply()
        true
    }.getOrDefault(false)

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null)
        if (existing is SecretKey) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun sanitizeLabel(raw: String): String? {
        val cleaned = raw.trim()
            .replace(Regex("[^A-Za-z0-9._\\- ]"), "")
            .replace(Regex("\\s+"), " ")
            .take(MAX_LABEL_LENGTH)
        return cleaned.takeIf { it.isNotEmpty() }
    }

    companion object {
        private const val TAG = "JarvishVault"
        const val PREF_NAME = "jarvish_secure_vault"
        private const val ENTRY_PREFIX = "v1_"
        private const val KEY_ALIAS = "jarvish_vault_master_key"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val MAX_LABEL_LENGTH = 64
        private const val MAX_SECRET_LENGTH = 2048
    }
}
