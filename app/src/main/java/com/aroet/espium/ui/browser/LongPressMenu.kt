package com.aroet.espium.ui.browser

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aroet.espium.browser.BrowserViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LongPressMenu(model: BrowserViewModel) {
    val target by model.contextTarget.collectAsState()
    val (session, element) = target ?: return
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val link = element.linkUri
    val media = element.srcUri
    val isPrivate = model.isPrivateSession(session)

    @Composable
    fun Item(label: String, action: () -> Unit) = Text(
        label,
        Modifier.fillMaxWidth().clickable { model.dismissContextMenu(); action() }
            .padding(horizontal = 24.dp, vertical = 15.dp),
        style = MaterialTheme.typography.bodyLarge,
    )

    fun share(url: String) = context.startActivity(
        Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url), null),
    )

    ModalBottomSheet(onDismissRequest = model::dismissContextMenu) {
        Text(
            link ?: media.orEmpty(),
            Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (link != null) {
            Item("Open in new tab") { model.createTab(isPrivate, link) }
            if (!isPrivate) Item("Open in incognito tab") { model.createTab(true, link) }
            Item("Copy link") { clipboard.setText(AnnotatedString(link)) }
            Item("Share link") { share(link) }
            Item("Download link") { model.downloadFromContextMenu(session, link, element.baseUri) }
        }
        if (media != null && media.startsWith("http")) {
            Item("Open media in new tab") { model.createTab(isPrivate, media) }
            Item("Download media") { model.downloadFromContextMenu(session, media, element.baseUri) }
        }
        Spacer(Modifier.height(16.dp))
    }
}
