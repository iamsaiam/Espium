package com.aroet.espium.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.aroet.espium.data.AddressProfile
import com.aroet.espium.data.AutofillRepository
import com.aroet.espium.data.PaymentCard
import java.util.Calendar

@Composable
internal fun AutofillSettingsPage(repository: AutofillRepository) {
    var addressesEnabled by remember { mutableStateOf(repository.addressesEnabled()) }
    var cardsEnabled by remember { mutableStateOf(repository.paymentMethodsEnabled()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
        SettingsGroupTitle("Autofill")
        SettingsCardGroup(cornerRadius = 10.dp) {
            AutofillSettingSwitch(
                Icons.Default.LocationOn,
                "Save and fill addresses",
                "Manage contact and delivery details stored on this device.",
                addressesEnabled,
            ) {
                addressesEnabled = it
                repository.setAddressesEnabled(it)
            }
            AppearanceDivider()
            AutofillSettingSwitch(
                Icons.Default.CreditCard,
                "Save and fill payment methods",
                "Manage saved payment cards on this device.",
                cardsEnabled,
            ) {
                cardsEnabled = it
                repository.setPaymentMethodsEnabled(it)
            }
        }
        SettingsGroupTitle("Your saved information")
        Text(
            "Your addresses and card numbers are encrypted on this device. Espium never stores card security codes.",
            Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AutofillSettingSwitch(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.heightIn(min = 58.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Column(Modifier.weight(1f).padding(start = 18.dp, end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
internal fun PaymentMethodsSettingsPage(repository: AutofillRepository) {
    var enabled by remember { mutableStateOf(repository.paymentMethodsEnabled()) }
    var cards by remember { mutableStateOf(repository.getPaymentCards()) }
    var showEditor by remember { mutableStateOf(false) }
    var editingCard by remember { mutableStateOf<PaymentCard?>(null) }
    var pendingDelete by remember { mutableStateOf<PaymentCard?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
        SettingsGroupTitle("Payment methods")
        SettingsCardGroup(cornerRadius = 10.dp) {
            AutofillSettingSwitch(Icons.Default.CreditCard, "Save and fill payment methods", "Manage saved cards and your autofill preference.", enabled) {
                enabled = it
                repository.setPaymentMethodsEnabled(it)
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Saved cards", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { editingCard = null; showEditor = true }) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                Text("Add card", Modifier.padding(start = 6.dp))
            }
        }
        if (cards.isEmpty()) {
            SettingsCardGroup(cornerRadius = 10.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.CreditCard, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp))
                    Text("No saved cards", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Add a card to make checkout forms quicker.", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            cards.forEachIndexed { index, card ->
                SettingsCardGroup(cornerRadius = 10.dp) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CreditCard, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(25.dp))
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(card.nameOnCard, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text("•••• ${card.lastFour}  ·  Expires ${card.expirationMonth}/${card.expirationYear}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { editingCard = card; showEditor = true }) { Icon(Icons.Default.Edit, "Edit card") }
                        IconButton(onClick = { pendingDelete = card }) { Icon(Icons.Default.DeleteOutline, "Delete card", tint = MaterialTheme.colorScheme.error) }
                    }
                }
                if (index < cards.lastIndex) Spacer(Modifier.height(2.dp))
            }
        }
        SettingsGroupTitle("Security")
        Text(
            "Card numbers are encrypted with a key stored in Android Keystore. Security codes are not saved; enter one on the checkout page when needed.",
            Modifier.padding(horizontal = 12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (showEditor) {
        PaymentCardEditorDialog(
            initial = editingCard,
            onDismiss = { showEditor = false },
            onSave = { card ->
                repository.savePaymentCard(card)
                cards = repository.getPaymentCards()
                showEditor = false
            },
        )
    }
    pendingDelete?.let { card ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove card?") },
            text = { Text("${card.nameOnCard} ···· ${card.lastFour} will be deleted from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    repository.removePaymentCard(card.id)
                    cards = repository.getPaymentCards()
                    pendingDelete = null
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PaymentCardEditorDialog(initial: PaymentCard?, onDismiss: () -> Unit, onSave: (PaymentCard) -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial ?: PaymentCard()) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add payment card" else "Edit payment card") },
        text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState())) {
                AutofillTextField("Name on card", draft.nameOnCard, { draft = draft.copy(nameOnCard = it) })
                AutofillTextField("Card number", draft.cardNumber, { draft = draft.copy(cardNumber = it.filter { ch -> ch.isDigit() || ch.isWhitespace() }) }, KeyboardType.Number)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AutofillTextField("Expiry month", draft.expirationMonth, { draft = draft.copy(expirationMonth = it.filter(Char::isDigit).take(2)) }, KeyboardType.Number, Modifier.weight(1f))
                    AutofillTextField("Expiry year", draft.expirationYear, { draft = draft.copy(expirationYear = it.filter(Char::isDigit).take(4)) }, KeyboardType.Number, Modifier.weight(1f))
                }
                Text("Card security codes are never stored.", Modifier.padding(start = 4.dp, top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val digits = draft.cardNumber.filter(Char::isDigit)
                val month = draft.expirationMonth.toIntOrNull()
                val year = draft.expirationYear.toIntOrNull()
                val thisYear = Calendar.getInstance().get(Calendar.YEAR)
                val thisMonth = Calendar.getInstance().get(Calendar.MONTH) + 1
                error = when {
                    draft.nameOnCard.isBlank() -> "Enter the name printed on the card."
                    !isValidCardNumber(digits) -> "Enter a valid card number."
                    month == null || month !in 1..12 -> "Enter an expiry month from 1 to 12."
                    year == null || year < thisYear || (year == thisYear && month < thisMonth) -> "Enter a future expiry date."
                    else -> null
                }
                if (error == null) onSave(draft.copy(cardNumber = digits, expirationMonth = month!!.toString().padStart(2, '0')))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun isValidCardNumber(number: String): Boolean {
    if (number.length !in 12..19 || number.all { it == number.firstOrNull() }) return false
    val sum = number.reversed().mapIndexed { index, char ->
        var digit = char.digitToIntOrNull() ?: return false
        if (index % 2 == 1) { digit *= 2; if (digit > 9) digit -= 9 }
        digit
    }.sum()
    return sum % 10 == 0
}

@Composable
internal fun AddressesSettingsPage(repository: AutofillRepository) {
    var enabled by remember { mutableStateOf(repository.addressesEnabled()) }
    var addresses by remember { mutableStateOf(repository.getAddresses()) }
    var showEditor by remember { mutableStateOf(false) }
    var editingAddress by remember { mutableStateOf<AddressProfile?>(null) }
    var pendingDelete by remember { mutableStateOf<AddressProfile?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(top = 12.dp, bottom = 24.dp)) {
        SettingsGroupTitle("Addresses and more")
        SettingsCardGroup(cornerRadius = 10.dp) {
            AutofillSettingSwitch(Icons.Default.LocationOn, "Save and fill addresses", "Manage saved addresses and your autofill preference.", enabled) {
                enabled = it
                repository.setAddressesEnabled(it)
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 22.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Saved addresses", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { editingAddress = null; showEditor = true }) {
                Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                Text("Add address", Modifier.padding(start = 6.dp))
            }
        }
        if (addresses.isEmpty()) {
            SettingsCardGroup(cornerRadius = 10.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.LocationOn, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp))
                    Text("No saved addresses", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Add an address to fill contact and delivery forms faster.", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            addresses.forEachIndexed { index, address ->
                SettingsCardGroup(cornerRadius = 10.dp) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.LocationOn, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(25.dp))
                        Column(Modifier.weight(1f).padding(start = 14.dp)) {
                            Text(address.fullName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(listOf(address.streetAddress, address.city, address.country).filter(String::isNotBlank).joinToString(", "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (address.email.isNotBlank() || address.phone.isNotBlank()) Text(listOf(address.email, address.phone).filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { editingAddress = address; showEditor = true }) { Icon(Icons.Default.Edit, "Edit address") }
                        IconButton(onClick = { pendingDelete = address }) { Icon(Icons.Default.DeleteOutline, "Delete address", tint = MaterialTheme.colorScheme.error) }
                    }
                }
                if (index < addresses.lastIndex) Spacer(Modifier.height(2.dp))
            }
        }
    }

    if (showEditor) {
        AddressEditorDialog(
            initial = editingAddress,
            onDismiss = { showEditor = false },
            onSave = { address ->
                repository.saveAddress(address)
                addresses = repository.getAddresses()
                showEditor = false
            },
        )
    }
    pendingDelete?.let { address ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Remove address?") },
            text = { Text("${address.fullName} will be deleted from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    repository.removeAddress(address.id)
                    addresses = repository.getAddresses()
                    pendingDelete = null
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun AddressEditorDialog(initial: AddressProfile?, onDismiss: () -> Unit, onSave: (AddressProfile) -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial ?: AddressProfile()) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add address" else "Edit address") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                AutofillTextField("Full name", draft.fullName, { draft = draft.copy(fullName = it) })
                AutofillTextField("Company (optional)", draft.company, { draft = draft.copy(company = it) })
                AutofillTextField("Street address", draft.streetAddress, { draft = draft.copy(streetAddress = it) })
                AutofillTextField("Apartment, suite (optional)", draft.apartment, { draft = draft.copy(apartment = it) })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AutofillTextField("City", draft.city, { draft = draft.copy(city = it) }, modifier = Modifier.weight(1f))
                    AutofillTextField("State / region", draft.region, { draft = draft.copy(region = it) }, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AutofillTextField("Postal code", draft.postalCode, { draft = draft.copy(postalCode = it) }, modifier = Modifier.weight(1f))
                    AutofillTextField("Country", draft.country, { draft = draft.copy(country = it) }, modifier = Modifier.weight(1f))
                }
                AutofillTextField("Phone", draft.phone, { draft = draft.copy(phone = it) }, KeyboardType.Phone)
                AutofillTextField("Email", draft.email, { draft = draft.copy(email = it) }, KeyboardType.Email)
                error?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                error = when {
                    draft.fullName.isBlank() -> "Enter a name for this address."
                    draft.streetAddress.isBlank() -> "Enter a street address."
                    else -> null
                }
                if (error == null) onSave(draft)
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun AutofillTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    )
}

