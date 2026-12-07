package com.plughub.app.data

import android.content.Context
import android.util.Base64
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.plughub.core.model.Credentials
import com.plughub.core.net.LenientJson
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypts device secrets (Tuya local keys, logins) with Tink AES-256-GCM. The Tink
 * keyset is itself encrypted by a master key in the Android Keystore, so the ciphertext
 * is useless off this phone.
 */
@Singleton
class SecretBox @Inject constructor(@ApplicationContext context: Context) {
    private val aead: Aead by lazy {
        AeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, PREF_FILE)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }

    fun seal(credentials: Credentials, deviceId: String): String? {
        if (credentials.isEmpty) return null
        val plain = LenientJson.encodeToString(Credentials.serializer(), credentials).toByteArray()
        return Base64.encodeToString(aead.encrypt(plain, deviceId.toByteArray()), Base64.NO_WRAP)
    }

    fun open(blob: String?, deviceId: String): Credentials {
        if (blob.isNullOrEmpty()) return Credentials()
        return runCatching {
            val plain = aead.decrypt(Base64.decode(blob, Base64.NO_WRAP), deviceId.toByteArray())
            LenientJson.decodeFromString(Credentials.serializer(), String(plain))
        }.getOrElse { Credentials() } // e.g. restored on a different phone: secrets must be re-entered
    }

    /** For brand-wide secrets (e.g. the TP-Link account) stored in DataStore. */
    fun sealString(value: String, context: String): String =
        Base64.encodeToString(aead.encrypt(value.toByteArray(), context.toByteArray()), Base64.NO_WRAP)

    fun openString(blob: String?, context: String): String? = blob?.let {
        runCatching { String(aead.decrypt(Base64.decode(it, Base64.NO_WRAP), context.toByteArray())) }.getOrNull()
    }

    companion object {
        private const val KEYSET_NAME = "plughub_secrets"
        private const val PREF_FILE = "plughub_keyset"
        private const val MASTER_KEY_URI = "android-keystore://plughub_master_key"
    }
}
