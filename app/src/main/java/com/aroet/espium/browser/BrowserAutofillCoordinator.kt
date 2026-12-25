@file:Suppress("DEPRECATION", "OPT_IN_USAGE", "OPT_IN_USAGE_ERROR", "OPT_IN_IS_NOT_ENABLED")

package com.aroet.espium.browser

import android.app.Application
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.content.ContentValues
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.aroet.espium.EspiumApplication
import com.aroet.espium.browser.SearchEngine
import com.aroet.espium.data.BrowserPrivacySettings
import com.aroet.espium.data.BrowserRepository
import com.aroet.espium.data.AddressProfile
import com.aroet.espium.data.AutofillRepository
import com.aroet.espium.data.PaymentCard
import com.aroet.espium.data.DownloadEntry
import com.aroet.espium.data.DownloadStatus
import com.aroet.espium.data.TorrentDownloadEntry
import com.aroet.espium.data.DeniedAndroidPermission
import com.aroet.espium.data.HistoryEntry
import com.aroet.espium.engine.SecurePermissionDelegate
import com.aroet.espium.download.DownloadFileManager
import com.aroet.espium.download.deleteSegments
import com.aroet.espium.download.transferDirectDownload
import com.aroet.espium.download.cleanupHlsParts
import com.aroet.espium.download.hlsSegmentFile
import com.aroet.espium.download.transferHlsDownloadEngine
import com.aroet.espium.download.cleanupDashParts
import com.aroet.espium.download.dashSegmentFile
import com.aroet.espium.download.transferDashDownloadEngine
import com.aroet.espium.download.transferLiveDashRecordingEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ContentBlockingController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.Autofill
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoWebExecutor
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.TranslationsController
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.Locale
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import android.util.SparseArray
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** BrowserAutofillCoordinator operations. */
internal fun BrowserViewModel.coordinateDismissAutofillPrompt() {
    _autofillPrompt.value = null
}

internal fun BrowserViewModel.coordinateFillAutofillEntry(choiceId: String) {
    val prompt = _autofillPrompt.value ?: return
    val tab = activeTab ?: return dismissAutofillPrompt()
    val currentHost = Uri.parse(tab.url).host.orEmpty()
    if (tab.id != prompt.tabId || tab.privateMode || !tab.url.startsWith("https://", ignoreCase = true) || !currentHost.equals(prompt.domain, true)) {
        return dismissAutofillPrompt()
    }
    val form = tab.session.autofillSession
    val values = SparseArray<CharSequence>()
    val nodes = mutableListOf<Autofill.Node>()
    fun collect(node: Autofill.Node) {
        nodes += node
        node.children.forEach(::collect)
    }
    collect(form.root)

    if (prompt.paymentCard) {
        if (!autofillRepository.paymentMethodsEnabled()) return dismissAutofillPrompt()
        val card = autofillRepository.getPaymentCards().firstOrNull { it.id == choiceId } ?: return dismissAutofillPrompt()
        nodes.forEach { node ->
            if (!node.enabled || !node.focusable) return@forEach
            val field = autofillField(node) ?: return@forEach
            val value = when (field) {
                "cc-name" -> card.nameOnCard
                "cc-number" -> card.cardNumber
                "cc-exp-month" -> card.expirationMonth
                "cc-exp-year" -> card.expirationYear
                "cc-exp" -> "${card.expirationMonth}/${card.expirationYear}"
                else -> ""
            }
            if (value.isNotEmpty()) runCatching { values.put(form.dataFor(node).id, value) }
        }
    } else {
        if (!autofillRepository.addressesEnabled()) return dismissAutofillPrompt()
        val address = autofillRepository.getAddresses().firstOrNull { it.id == choiceId } ?: return dismissAutofillPrompt()
        val nameParts = address.fullName.trim().split(Regex("\\s+"), limit = 2)
        nodes.forEach { node ->
            if (!node.enabled || !node.focusable) return@forEach
            val field = autofillField(node) ?: return@forEach
            val value = when (field) {
                "name" -> address.fullName
                "given-name" -> nameParts.firstOrNull().orEmpty()
                "family-name" -> nameParts.getOrNull(1).orEmpty()
                "organization" -> address.company
                "address-line1" -> address.streetAddress
                "address-line2" -> address.apartment
                "city" -> address.city
                "region" -> address.region
                "postal-code" -> address.postalCode
                "country" -> address.country
                "tel" -> address.phone
                "email" -> address.email
                else -> ""
            }
            if (value.isNotEmpty()) runCatching { values.put(form.dataFor(node).id, value) }
        }
    }
    if (values.size() > 0) runCatching { form.autofill(values) }
    _autofillPrompt.value = null
}

internal fun BrowserViewModel.coordinateShowAutofillPrompt(session: GeckoSession, node: Autofill.Node) {
    val tab = _tabs.value.firstOrNull { it.session === session } ?: return
    if (tab.id != _activeTabId.value) return
    if (tab.privateMode || !tab.url.startsWith("https://", ignoreCase = true)) {
        _autofillPrompt.value = null
        return
    }
    val field = autofillField(node) ?: run { _autofillPrompt.value = null; return }
    val host = Uri.parse(tab.url).host.orEmpty()
    if (host.isBlank()) { _autofillPrompt.value = null; return }
    val isPayment = field.startsWith("cc-")
    val choices = if (isPayment) {
        if (!autofillRepository.paymentMethodsEnabled()) { _autofillPrompt.value = null; return }
        autofillRepository.getPaymentCards().map { card ->
            BrowserAutofillChoice(card.id, card.nameOnCard, "Card ending in ${card.lastFour} · ${card.expirationMonth}/${card.expirationYear}")
        }
    } else {
        if (!autofillRepository.addressesEnabled()) { _autofillPrompt.value = null; return }
        autofillRepository.getAddresses().map { address ->
            BrowserAutofillChoice(address.id, address.fullName, listOf(address.streetAddress, address.city, address.country).filter(String::isNotBlank).joinToString(", "))
        }
    }
    _autofillPrompt.value = choices.takeIf { it.isNotEmpty() }?.let { BrowserAutofillPrompt(UUID.randomUUID().toString(), tab.id, host, isPayment, it) }
}

internal fun BrowserViewModel.coordinateAutofillField(node: Autofill.Node): String? {
    val attrs = node.attributes
    val autocomplete = attrs["autocomplete"].orEmpty().lowercase(Locale.ROOT).substringAfterLast(' ')
    if (autocomplete == "off") return null
    val signals = listOf(
        autocomplete,
        attrs["name"].orEmpty(),
        attrs["id"].orEmpty(),
        attrs["placeholder"].orEmpty(),
        attrs["aria-label"].orEmpty(),
        attrs["type"].orEmpty(),
    ).joinToString(" ").lowercase(Locale.ROOT).replace('_', '-').replace(' ', '-')
    if (signals.contains("password") || signals.contains("username") || signals.contains("user-name") || signals.contains("cvv") || signals.contains("cvc")) return null
    return when {
        signals.contains("cc-number") || signals.contains("cardnumber") || signals.contains("card-number") || signals.contains("credit-card-number") -> "cc-number"
        signals.contains("cc-name") || signals.contains("cardholder") || signals.contains("card-name") || signals.contains("cardholder-name") -> "cc-name"
        signals.contains("cc-exp-month") || signals.contains("card-exp-month") || signals.contains("expiry-month") || signals.contains("exp-month") -> "cc-exp-month"
        signals.contains("cc-exp-year") || signals.contains("card-exp-year") || signals.contains("expiry-year") || signals.contains("exp-year") -> "cc-exp-year"
        signals.contains("cc-exp") || signals.contains("card-exp") || signals.contains("expiry") || signals.contains("expiration") -> "cc-exp"
        signals.contains("cc-") -> null
        autocomplete == "name" || signals.contains("fullname") || signals.contains("full-name") -> "name"
        autocomplete == "given-name" || signals.contains("given-name") || signals.contains("first-name") -> "given-name"
        autocomplete == "family-name" || signals.contains("family-name") || signals.contains("last-name") -> "family-name"
        autocomplete == "organization" || signals.contains("company") || signals.contains("organization") -> "organization"
        autocomplete == "address-line1" || signals.contains("street-address") || signals.contains("address-line1") || signals.contains("street") -> "address-line1"
        autocomplete == "address-line2" || signals.contains("address-line2") || signals.contains("apartment") || signals.contains("suite") -> "address-line2"
        autocomplete == "address-level2" || signals.contains("city") || signals.contains("town") -> "city"
        autocomplete == "address-level1" || signals.contains("state") || signals.contains("region") || signals.contains("province") -> "region"
        autocomplete == "postal-code" || signals.contains("postal") || signals.contains("zip-code") || signals.contains("zipcode") -> "postal-code"
        autocomplete == "country" || autocomplete == "country-name" || signals.contains("country") -> "country"
        autocomplete == "tel" || signals.contains("phone") || signals.contains("telephone") -> "tel"
        autocomplete == "email" || signals.contains("email") -> "email"
        else -> null
    }
}
