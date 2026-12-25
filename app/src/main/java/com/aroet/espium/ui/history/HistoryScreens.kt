package com.aroet.espium.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aroet.espium.data.HistoryEntry
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*

private fun historyDateLabel(date: LocalDate, today: LocalDate): String = when (date) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault()))
}

@Composable
internal fun BookmarksOverview(
    bookmarks: Set<String>,
    onOpen: (String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text("Bookmarks", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("${bookmarks.size} saved pages", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (bookmarks.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Default.Bookmarks, null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("No bookmarks yet", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                Text("Save a page from the menu to find it here.", Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(bookmarks.sorted(), key = { it }) { url ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(url) }.padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(shape = RoundedCornerShape(11.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Icon(Icons.Default.Language, null, modifier = Modifier.padding(10.dp).size(19.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                        Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                            Text(runCatching { java.net.URI(url).host }.getOrNull() ?: url, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { onRemove(url) }) { Icon(Icons.Default.Close, "Remove bookmark") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                }
            }
        }
    }
}

@Composable
internal fun HistoryOverview(
    history: List<HistoryEntry>,
    onOpen: (HistoryEntry) -> Unit,
    onDeleteSelected: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    var selectionMode by remember { mutableStateOf(false) }
    var selectedHistoryIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var confirmDeleteSelected by remember { mutableStateOf(false) }
    val filteredHistory = remember(history, query) {
        val term = query.trim()
        if (term.isEmpty()) history else history.filter {
            it.title.contains(term, ignoreCase = true) || it.url.contains(term, ignoreCase = true)
        }
    }
    val allFilteredSelected = filteredHistory.isNotEmpty() && filteredHistory.all { it.id in selectedHistoryIds }
    LaunchedEffect(history) {
        val existingIds = history.mapTo(mutableSetOf()) { it.id }
        selectedHistoryIds = selectedHistoryIds intersect existingIds
        if (selectedHistoryIds.isEmpty()) selectionMode = false
    }
    val today = LocalDate.now(ZoneId.systemDefault())
    val groupedHistory = remember(filteredHistory) {
        val zone = ZoneId.systemDefault()
        filteredHistory.groupBy { Instant.ofEpochMilli(it.visitedAt).atZone(zone).toLocalDate() }
    }
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selectionMode) {
                IconButton(onClick = {
                    selectedHistoryIds = emptySet()
                    selectionMode = false
                }) { Icon(Icons.Default.Close, "Cancel selection") }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text("${selectedHistoryIds.size} selected", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("History pages", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                    onClick = {
                        selectedHistoryIds = if (allFilteredSelected) {
                            selectedHistoryIds - filteredHistory.map { it.id }.toSet()
                        } else {
                            selectedHistoryIds + filteredHistory.map { it.id }
                        }
                        if (selectedHistoryIds.isEmpty()) selectionMode = false
                    },
                    enabled = filteredHistory.isNotEmpty(),
                ) {
                    Icon(if (allFilteredSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                        if (allFilteredSelected) "Deselect all visible" else "Select all visible")
                }
                IconButton(
                    onClick = { confirmDeleteSelected = true },
                    enabled = selectedHistoryIds.isNotEmpty(),
                ) {
                    Icon(Icons.Default.Delete, "Delete selected history", tint = MaterialTheme.colorScheme.error)
                }
            } else {
                IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text("History", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("${history.size} visited pages", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(
                    onClick = {
                        searchExpanded = !searchExpanded
                        if (!searchExpanded) query = ""
                    },
                ) { Icon(Icons.Default.Search, if (searchExpanded) "Close search" else "Search history") }
            }
        }
        if (searchExpanded && !selectionMode) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                placeholder = { Text("Search history") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, "Clear search")
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                    focusedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                ),
            )
        }
        Text(
            if (query.isBlank()) "RECENTLY VISITED" else "SEARCH RESULTS",
            Modifier.padding(start = 4.dp, top = 22.dp, bottom = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
        )
        if (filteredHistory.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Default.History, null, modifier = Modifier.size(38.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    if (query.isBlank()) "No browsing history yet" else "No matching pages",
                    Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    if (query.isBlank()) "Pages you visit will appear here." else "Try another title or address.",
                    Modifier.padding(top = 5.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                groupedHistory.forEach { (date, entries) ->
                    item(key = "date-$date") {
                        Text(
                            historyDateLabel(date, today),
                            Modifier.fillMaxWidth().padding(top = 13.dp, bottom = 5.dp),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    items(entries, key = { it.id }) { entry ->
                        val isSelected = entry.id in selectedHistoryIds
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = .38f)
                                    else androidx.compose.ui.graphics.Color.Transparent,
                                )
                                .combinedClickable(
                                    onClick = {
                                        if (selectionMode) {
                                            selectedHistoryIds = if (isSelected) selectedHistoryIds - entry.id else selectedHistoryIds + entry.id
                                            if (selectedHistoryIds.isEmpty()) selectionMode = false
                                        } else onOpen(entry)
                                    },
                                    onLongClick = {
                                        selectionMode = true
                                        selectedHistoryIds = selectedHistoryIds + entry.id
                                    },
                                )
                                .padding(horizontal = 6.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(11.dp),
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            ) {
                                Icon(
                                    if (isSelected) Icons.Default.Check else Icons.Default.Language,
                                    null,
                                    modifier = Modifier.padding(10.dp).size(19.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                            Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                                Text(entry.title.ifBlank { entry.url }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    entry.url.removePrefix("https://").removePrefix("http://"),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    android.text.format.DateUtils.getRelativeTimeSpanString(entry.visitedAt).toString(),
                                    Modifier.padding(top = 2.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
                    }
                }
            }
        }
    }
    if (confirmDeleteSelected) {
        AlertDialog(
            onDismissRequest = { confirmDeleteSelected = false },
            title = { Text("Delete selected history?") },
            text = { Text("${selectedHistoryIds.size} selected ${if (selectedHistoryIds.size == 1) "page will" else "pages will"} be removed from browsing history.") },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteSelected(selectedHistoryIds)
                    selectedHistoryIds = emptySet()
                    selectionMode = false
                    confirmDeleteSelected = false
                }) { Text("Delete selected") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteSelected = false }) { Text("Cancel") } },
        )
    }
}


