package com.aroet.espium.ui.media

import android.app.Activity
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.aroet.espium.browser.ActivePlayerMedia

@Composable
internal fun InAppVideoPlayerModal(
    media: com.aroet.espium.browser.ActivePlayerMedia,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val audioManager = remember(context) { context.getSystemService(android.content.Context.AUDIO_SERVICE) as? android.media.AudioManager }
    val maxVolume = remember(audioManager) { audioManager?.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) ?: 15 }

    val exoPlayer = remember(media.url) {
        androidx.media3.exoplayer.ExoPlayer.Builder(context).build().apply {
            val mediaItem = androidx.media3.common.MediaItem.fromUri(media.url)
            setMediaItem(mediaItem)
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }

    var overlayText by remember { mutableStateOf<String?>(null) }
    var overlayIcon by remember { mutableStateOf<androidx.compose.ui.graphics.vector.ImageVector?>(null) }
    var seekLeftText by remember { mutableStateOf<String?>(null) }
    var seekRightText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(overlayText, seekLeftText, seekRightText) {
        if (overlayText != null) {
            delay(1200)
            overlayText = null
            overlayIcon = null
        }
        if (seekLeftText != null) {
            delay(800)
            seekLeftText = null
        }
        if (seekRightText != null) {
            delay(800)
            seekRightText = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { offset ->
                            val isLeft = offset.x < size.width / 2
                            val pos = exoPlayer.currentPosition
                            if (isLeft) {
                                val newPos = (pos - 10000L).coerceAtLeast(0L)
                                exoPlayer.seekTo(newPos)
                                seekLeftText = "-10s"
                            } else {
                                val dur = exoPlayer.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                val newPos = (pos + 10000L).coerceAtMost(dur)
                                exoPlayer.seekTo(newPos)
                                seekRightText = "+10s"
                            }
                        }
                    )
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onVerticalDrag = { change, dragAmount ->
                            val isLeft = change.position.x < size.width / 2
                            val delta = -dragAmount / size.height.toFloat()
                            if (isLeft && activity != null) {
                                val window = activity.window
                                val attrs = window.attributes
                                val currentBrightness = if (attrs.screenBrightness < 0f) 0.5f else attrs.screenBrightness
                                val newBrightness = (currentBrightness + delta).coerceIn(0.01f, 1f)
                                attrs.screenBrightness = newBrightness
                                window.attributes = attrs
                                overlayText = "Brightness ${(newBrightness * 100).toInt()}%"
                                overlayIcon = Icons.Default.BrightnessMedium
                            } else if (audioManager != null) {
                                val currentVol = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                                val volChange = if (dragAmount < 0) 1 else -1
                                val newVol = (currentVol + volChange).coerceIn(0, maxVolume)
                                audioManager.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, newVol, 0)
                                overlayText = "Volume ${(newVol * 100 / maxVolume)}%"
                                overlayIcon = Icons.AutoMirrored.Filled.VolumeUp
                            }
                        }
                    )
                },
        ) {
            AndroidView(
                factory = { ctx ->
                    androidx.media3.ui.PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = true
                        setShowNextButton(false)
                        setShowPreviousButton(false)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Seek Left Overlay Ripple
            seekLeftText?.let { text ->
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.5f)
                        .align(Alignment.CenterStart)
                        .background(Color.White.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.FastRewind, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
                        Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Seek Right Overlay Ripple
            seekRightText?.let { text ->
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.5f)
                        .align(Alignment.CenterEnd)
                        .background(Color.White.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.FastForward, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
                        Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Volume / Brightness Toast Overlay
            overlayText?.let { text ->
                Surface(
                    modifier = Modifier.align(Alignment.Center),
                    shape = RoundedCornerShape(12.dp),
                    color = Color.Black.copy(alpha = 0.75f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        overlayIcon?.let { icon ->
                            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Header bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Close player",
                        tint = Color.White,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = media.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDownload) {
                    Icon(
                        Icons.Default.FileDownload,
                        contentDescription = "Download video",
                        tint = Color.White,
                    )
                }
            }
        }
    }
}
