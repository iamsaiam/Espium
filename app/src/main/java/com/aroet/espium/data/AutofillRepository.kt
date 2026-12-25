package com.aroet.espium.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AddressProfile(
    val id: String = UUID.randomUUID().toString(),
    val fullName: String = "",
    val company: String = "",
    val streetAddress: String = "",
    val apartment: String = "",
    val city: String = "",
    val region: String = "",
    val postalCode: String = "",
    val country: String = "",
    val phone: String = "",
    val email: String = "",
)

data class PaymentCard(
    val id: String = UUID.randomUUID().toString(),
    val nameOnCard: String = "",
    val cardNumber: String = "",
    val expirationMonth: String = "",
    val expirationYear: String = "",
) {
    val lastFour: String get() = cardNumber.filter(Char::isDigit).takeLast(4)
}

/** Stores autofill records encrypted with an AES key held by Android Keystore. */
class AutofillRepository(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("secure_autofill", Context.MODE_PRIVATE)
    private val settings = context.applicationContext.getSharedPreferences("browser_autofill_settings", Context.MODE_PRIVATE)

    fun addressesEnabled(): Boolean = settings.getBoolean(KEY_ADDRESSES_ENABLED, true)
    fun paymentMethodsEnabled(): Boolean = settings.getBoolean(KEY_CARDS_ENABLED, true)
    fun setAddressesEnabled(enabled: Boolean) { settings.edit().putBoolean(KEY_ADDRESSES_ENABLED, enabled).apply() }
    fun setPaymentMethodsEnabled(enabled: Boolean) { settings.edit().putBoolean(KEY_CARDS_ENABLED, enabled).apply() }

    @Synchronized
    fun getAddresses(): List<AddressProfile> = runCatching {
        val array = JSONArray(readEncrypted(KEY_ADDRESSES))
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            AddressProfile(
                id = item.optString("id"),
                fullName = item.optString("fullName"),
                company = item.optString("company"),
                streetAddress = item.optString("streetAddress"),
                apartment = item.optString("apartment"),
                city = item.optString("city"),
                region = item.optString("region"),
                postalCode = item.optString("postalCode"),
                country = item.optString("country"),
                phone = item.optString("phone"),
                email = item.optString("email"),
            )
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun saveAddress(profile: AddressProfile) {
        val next = getAddresses().filterNot { it.id == profile.id } + profile
        writeEncrypted(KEY_ADDRESSES, JSONArray().apply {
            next.forEach { item ->
                put(JSONObject().apply {
                    put("id", item.id); put("fullName", item.fullName); put("company", item.company)
                    put("streetAddress", item.streetAddress); put("apartment", item.apartment); put("city", item.city)
                    put("region", item.region); put("postalCode", item.postalCode); put("country", item.country)
                    put("phone", item.phone); put("email", item.email)
                })
            }
        }.toString())
    }

    @Synchronized
    fun removeAddress(id: String) {
        val next = getAddresses().filterNot { it.id == id }
        writeEncrypted(KEY_ADDRESSES, JSONArray().apply {
            next.forEach { item -> put(JSONObject().apply {
                put("id", item.id); put("fullName", item.fullName); put("company", item.company)
                put("streetAddress", item.streetAddress); put("apartment", item.apartment); put("city", item.city)
                put("region", item.region); put("postalCode", item.postalCode); put("country", item.country)
                put("phone", item.phone); put("email", item.email)
            }) }
        }.toString())
    }

    @Synchronized
    fun getPaymentCards(): List<PaymentCard> = runCatching {
        val array = JSONArray(readEncrypted(KEY_CARDS))
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            PaymentCard(
                id = item.optString("id"),
                nameOnCard = item.optString("nameOnCard"),
                cardNumber = item.optString("cardNumber"),
                expirationMonth = item.optString("expirationMonth"),
                expirationYear = item.optString("expirationYear"),
            )
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun savePaymentCard(card: PaymentCard) {
        val next = getPaymentCards().filterNot { it.id == card.id } + card.copy(cardNumber = card.cardNumber.filter(Char::isDigit))
        writeEncrypted(KEY_CARDS, JSONArray().apply {
            next.forEach { item -> put(JSONObject().apply {
                put("id", item.id); put("nameOnCard", item.nameOnCard); put("cardNumber", item.cardNumber)
                put("expirationMonth", item.expirationMonth); put("expirationYear", item.expirationYear)
            }) }
        }.toString())
    }

    @Synchronized
    fun removePaymentCard(id: String) {
        val next = getPaymentCards().filterNot { it.id == id }
        writeEncrypted(KEY_CARDS, JSONArray().apply {
            next.forEach { item -> put(JSONObject().apply {
                put("id", item.id); put("nameOnCard", item.nameOnCard); put("cardNumber", item.cardNumber)
                put("expirationMonth", item.expirationMonth); put("expirationYear", item.expirationYear)
            }) }
        }.toString())
    }

    private fun readEncrypted(name: String): String {
        val encoded = preferences.getString(name, null) ?: return "[]"
        val combined = Base64.decode(encoded, Base64.NO_WRAP)
        val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
        val encrypted = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_LENGTH, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }

    private fun writeEncrypted(name: String, value: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val combined = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        preferences.edit().putString(name, Base64.encodeToString(combined, Base64.NO_WRAP)).apply()
    }

    private fun getOrCreateKey(): SecretKey = synchronized(KEY_LOCK) {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return@synchronized it }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }
    }

    private companion object {
        val KEY_LOCK = Any()
        const val KEY_ALIAS = "espium_secure_autofill_v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_IV_LENGTH = 12
        const val GCM_TAG_LENGTH = 128
        const val KEY_ADDRESSES = "addresses"
        const val KEY_CARDS = "payment_cards"
        const val KEY_ADDRESSES_ENABLED = "addresses_enabled"
        const val KEY_CARDS_ENABLED = "payment_methods_enabled"
    }
}
