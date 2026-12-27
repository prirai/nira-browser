package com.prirai.android.nira.browser.passwords

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.prirai.android.nira.R
import com.prirai.android.nira.ext.components
import com.prirai.android.nira.ui.components.NiraAlertDialog
import com.prirai.android.nira.ui.components.NiraCardRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mozilla.components.concept.storage.Address
import mozilla.components.concept.storage.CreditCard
import mozilla.components.concept.storage.NewCreditCardFields
import mozilla.components.concept.storage.UpdatableAddressFields
import mozilla.components.concept.storage.UpdatableCreditCardFields

@Composable
internal fun CardsTab(addRequest: Int) {
    val context = LocalContext.current
    val storage = context.components.autofillStorage
    val scope = rememberCoroutineScope()
    var cards by remember { mutableStateOf<List<CreditCard>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<CreditCard?>(null) }
    var adding by remember { mutableStateOf(false) }

    LaunchedEffect(addRequest) { if (addRequest > 0) adding = true }
    LaunchedEffect(refresh) {
        cards = withContext(Dispatchers.IO) { runCatching { storage.getAllCreditCards() }.getOrDefault(emptyList()) }
    }

    if (cards.isEmpty()) {
        Text(
            stringResource(R.string.cards_empty),
            modifier = Modifier.padding(24.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
        itemsIndexed(cards, key = { _, c -> c.guid }) { index, card ->
            NiraCardRow(
                title = card.billingName.ifBlank { card.obfuscatedCardNumber },
                isTopRow = index == 0,
                isBottomRow = index == cards.lastIndex,
                showDivider = index != cards.lastIndex,
                minRowHeight = 64.dp,
                dividerIndent = 16.dp,
                onClick = { selected = card },
                leading = { Icon(Icons.Default.CreditCard, contentDescription = null) },
                subtitle = {
                    Text(
                        "${card.obfuscatedCardNumber}  ·  " + stringResource(R.string.cards_expires, card.expiryMonth.toInt(), card.expiryYear),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            )
        }
    }

    if (adding) {
        CardEditor(initial = null, onDismiss = { adding = false }) { name, number, month, year ->
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching {
                        storage.addCreditCard(NewCreditCardFields(name, number, month, year, "", ""))
                    }
                }
                refresh++
            }
            adding = false
        }
    }
    selected?.let { card ->
        var revealed by remember(card.guid) { mutableStateOf(false) }
        var confirmDelete by remember(card.guid) { mutableStateOf(false) }
        var editing by remember(card.guid) { mutableStateOf(false) }
        if (editing) {
            CardEditor(initial = card, onDismiss = { editing = false }) { name, number, month, year ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            storage.updateCreditCard(
                                card.guid,
                                UpdatableCreditCardFields(name, number, month, year, card.cardType, card.cardCvv),
                            )
                        }
                    }
                    refresh++
                }
                selected = null
            }
        } else {
            NiraAlertDialog(
                onDismissRequest = { selected = null },
                title = { Text(card.billingName.ifBlank { stringResource(R.string.credit_cards_title) }) },
                text = {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.cards_number), style = MaterialTheme.typography.labelMedium)
                            Text(if (revealed) card.cardNumber else card.obfuscatedCardNumber)
                            Text(
                                stringResource(R.string.cards_expires, card.expiryMonth.toInt(), card.expiryYear),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        IconButton(onClick = { if (revealed) revealed = false else context.withUnlock { revealed = true } }) {
                            Icon(
                                if (revealed) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = stringResource(R.string.passwords_reveal),
                            )
                        }
                        IconButton(onClick = { context.withUnlock { context.copySecret("card", card.cardNumber, true) } }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.cards_copy_number))
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { editing = true }) { Text(stringResource(R.string.passwords_edit)) } },
                dismissButton = {
                    Row {
                        TextButton(onClick = { confirmDelete = true }) {
                            Icon(Icons.Default.Delete, contentDescription = null)
                            Text(stringResource(R.string.passwords_delete))
                        }
                        TextButton(onClick = { selected = null }) { Text(stringResource(R.string.passwords_close)) }
                    }
                },
            )
            if (confirmDelete) {
                NiraAlertDialog(
                    onDismissRequest = { confirmDelete = false },
                    title = { Text(stringResource(R.string.cards_delete_title)) },
                    text = { Text(stringResource(R.string.passwords_delete_message)) },
                    confirmButton = {
                        TextButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { runCatching { storage.deleteCreditCard(card.guid) } }
                                refresh++
                            }
                            selected = null
                        }) { Text(stringResource(R.string.passwords_delete)) }
                    },
                    dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
                )
            }
        }
    }
}

@Composable
private fun CardEditor(
    initial: CreditCard?,
    onDismiss: () -> Unit,
    onSave: (name: String, number: String, month: Long, year: Long) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.billingName ?: "") }
    var number by remember { mutableStateOf(initial?.cardNumber ?: "") }
    var month by remember { mutableStateOf(initial?.expiryMonth?.toString() ?: "") }
    var year by remember { mutableStateOf(initial?.expiryYear?.toString() ?: "") }
    val m = month.toLongOrNull()
    val y = year.toLongOrNull()
    val valid = number.filter { it.isDigit() }.length in 12..19 && m != null && m in 1..12 && y != null && y >= 2000

    NiraAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.cards_add else R.string.passwords_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.cards_name)) })
                OutlinedTextField(
                    number, { number = it }, singleLine = true,
                    label = { Text(stringResource(R.string.cards_number)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Row {
                    OutlinedTextField(
                        month, { month = it }, singleLine = true, modifier = Modifier.weight(1f),
                        label = { Text(stringResource(R.string.cards_expiry_month)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    OutlinedTextField(
                        year, { year = it }, singleLine = true, modifier = Modifier.weight(1f).padding(start = 8.dp),
                        label = { Text(stringResource(R.string.cards_expiry_year)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onSave(name.trim(), number.filter { it.isDigit() }, m!!, y!!)
            }) { Text(stringResource(R.string.passwords_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

@Composable
internal fun AddressesTab(addRequest: Int) {
    val context = LocalContext.current
    val storage = context.components.autofillStorage
    val scope = rememberCoroutineScope()
    var addresses by remember { mutableStateOf<List<Address>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<Address?>(null) }
    var adding by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(addRequest) { if (addRequest > 0) adding = true }
    LaunchedEffect(refresh) {
        addresses = withContext(Dispatchers.IO) { runCatching { storage.getAllAddresses() }.getOrDefault(emptyList()) }
    }

    if (addresses.isEmpty()) {
        Text(
            stringResource(R.string.addresses_empty),
            modifier = Modifier.padding(24.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    LazyColumn(Modifier.fillMaxSize().padding(top = 8.dp)) {
        itemsIndexed(addresses, key = { _, a -> a.guid }) { index, a ->
            NiraCardRow(
                title = a.name.ifBlank { a.streetAddress.ifBlank { a.email } },
                isTopRow = index == 0,
                isBottomRow = index == addresses.lastIndex,
                showDivider = index != addresses.lastIndex,
                minRowHeight = 64.dp,
                dividerIndent = 16.dp,
                onClick = { selected = a },
                leading = { Icon(Icons.Default.Home, contentDescription = null) },
                subtitle = {
                    Text(
                        listOf(a.streetAddress, a.addressLevel2, a.postalCode).filter { it.isNotBlank() }.joinToString(", ")
                            .replace('\n', ' '),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                },
            )
        }
    }

    if (adding || selected != null) {
        val current = selected
        AddressEditor(
            initial = current,
            onDismiss = { adding = false; selected = null },
            onDelete = if (current != null) ({ confirmDelete = true }) else null,
            onSave = { fields ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            if (current == null) storage.addAddress(fields) else storage.updateAddress(current.guid, fields)
                        }
                    }
                    refresh++
                }
                adding = false
                selected = null
            },
        )
    }
    if (confirmDelete) {
        NiraAlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.addresses_delete_title)) },
            text = { Text(stringResource(R.string.passwords_delete_message)) },
            confirmButton = {
                TextButton(onClick = {
                    val target = selected
                    scope.launch {
                        if (target != null) withContext(Dispatchers.IO) { runCatching { storage.deleteAddress(target.guid) } }
                        refresh++
                    }
                    confirmDelete = false
                    selected = null
                }) { Text(stringResource(R.string.passwords_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun AddressEditor(
    initial: Address?,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)?,
    onSave: (UpdatableAddressFields) -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var org by remember { mutableStateOf(initial?.organization ?: "") }
    var street by remember { mutableStateOf(initial?.streetAddress ?: "") }
    var city by remember { mutableStateOf(initial?.addressLevel2 ?: "") }
    var state by remember { mutableStateOf(initial?.addressLevel1 ?: "") }
    var postal by remember { mutableStateOf(initial?.postalCode ?: "") }
    var country by remember { mutableStateOf(initial?.country ?: "") }
    var tel by remember { mutableStateOf(initial?.tel ?: "") }
    var email by remember { mutableStateOf(initial?.email ?: "") }
    val valid = listOf(name, street, email, tel).any { it.isNotBlank() }

    NiraAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial == null) R.string.addresses_add else R.string.passwords_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.addresses_name)) })
                OutlinedTextField(org, { org = it }, singleLine = true, label = { Text(stringResource(R.string.addresses_organization)) })
                OutlinedTextField(street, { street = it }, label = { Text(stringResource(R.string.addresses_street)) })
                OutlinedTextField(city, { city = it }, singleLine = true, label = { Text(stringResource(R.string.addresses_city)) })
                OutlinedTextField(state, { state = it }, singleLine = true, label = { Text(stringResource(R.string.addresses_state)) })
                OutlinedTextField(postal, { postal = it }, singleLine = true, label = { Text(stringResource(R.string.addresses_postal)) })
                OutlinedTextField(country, { country = it }, singleLine = true, label = { Text(stringResource(R.string.addresses_country)) })
                OutlinedTextField(
                    tel, { tel = it }, singleLine = true, label = { Text(stringResource(R.string.addresses_phone)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
                OutlinedTextField(
                    email, { email = it }, singleLine = true, label = { Text(stringResource(R.string.addresses_email)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                onSave(
                    UpdatableAddressFields(
                        name = name.trim(),
                        organization = org.trim(),
                        streetAddress = street.trim(),
                        addressLevel3 = initial?.addressLevel3 ?: "",
                        addressLevel2 = city.trim(),
                        addressLevel1 = state.trim(),
                        postalCode = postal.trim(),
                        country = country.trim(),
                        tel = tel.trim(),
                        email = email.trim(),
                    ),
                )
            }) { Text(stringResource(R.string.passwords_save)) }
        },
        dismissButton = {
            Row {
                onDelete?.let { TextButton(onClick = it) { Text(stringResource(R.string.passwords_delete)) } }
                TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
            }
        },
    )
}
