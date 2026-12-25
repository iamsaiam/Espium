package com.aroet.espium.ui.common

import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.aroet.espium.R
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions

@Composable
internal fun rememberNativeAd(
    adUnitIdRes: Int = R.string.admob_home_banner_unit_id,
): NativeAdState {
    val context = LocalContext.current
    val adUnitId = remember(context, adUnitIdRes) { context.getString(adUnitIdRes) }
    var nativeAd by remember { mutableStateOf<NativeAd?>(null) }
    var failedToLoad by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }

    DisposableEffect(context, adUnitId) {
        val builder = AdLoader.Builder(context, adUnitId)
            .forNativeAd { ad ->
                nativeAd?.destroy()
                nativeAd = ad
                isLoading = false
                failedToLoad = false
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    isLoading = false
                    failedToLoad = true
                }
            })
            .withNativeAdOptions(
                NativeAdOptions.Builder()
                    .setReturnUrlsForImageAssets(false)
                    .build(),
            )

        runCatching {
            builder.build().loadAd(AdRequest.Builder().build())
        }.onFailure {
            isLoading = false
            failedToLoad = true
        }

        onDispose {
            nativeAd?.destroy()
            nativeAd = null
        }
    }

    return remember(nativeAd, isLoading, failedToLoad) {
        NativeAdState(nativeAd = nativeAd, isLoading = isLoading, failedToLoad = failedToLoad)
    }
}

internal data class NativeAdState(
    val nativeAd: NativeAd?,
    val isLoading: Boolean,
    val failedToLoad: Boolean,
)

/** Native Ad item styled identically to a Download Row item in DownloadsScreen. */
@Composable
internal fun DownloadRowNativeAd(
    nativeAdState: NativeAdState,
    modifier: Modifier = Modifier,
) {
    val ad = nativeAdState.nativeAd
    if (nativeAdState.failedToLoad || nativeAdState.isLoading || ad == null) {
        return
    }

    val headline = ad.headline.orEmpty().ifBlank { "Sponsored" }
    val body = ad.body.orEmpty().ifBlank { ad.advertiser.orEmpty() }.ifBlank { "Promoted Content" }
    val cta = ad.callToAction.orEmpty().ifBlank { "Install" }
    val iconDrawable: Drawable? = ad.icon?.drawable

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable {
                runCatching {
                    val view = com.google.android.gms.ads.nativead.NativeAdView(ad.responseInfo?.let { null } ?: return@clickable)
                    view.performClick()
                }
            }
            .padding(vertical = 9.dp),
        color = androidx.compose.ui.graphics.Color.Transparent,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(13.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                if (iconDrawable != null) {
                    Image(
                        bitmap = iconDrawable.toBitmap().asImageBitmap(),
                        contentDescription = "Sponsored icon",
                        modifier = Modifier
                            .padding(8.dp)
                            .size(24.dp)
                            .clip(RoundedCornerShape(6.dp)),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = "Sponsored",
                        modifier = Modifier
                            .padding(11.dp)
                            .size(22.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.padding(end = 6.dp),
                    ) {
                        Text(
                            text = "AD",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                    Text(
                        text = headline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primary,
            ) {
                Text(
                    text = cta,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/** Native Ad item styled identically to a Tab Tile in TabOverview grid. */
@Composable
internal fun TabGridNativeAdTile(
    nativeAdState: NativeAdState,
    layout: String = "grid",
    modifier: Modifier = Modifier,
) {
    val ad = nativeAdState.nativeAd
    if (nativeAdState.failedToLoad || nativeAdState.isLoading || ad == null) {
        return
    }

    val headline = ad.headline.orEmpty().ifBlank { "Sponsored" }
    val body = ad.body.orEmpty().ifBlank { ad.advertiser.orEmpty() }.ifBlank { "Promoted" }
    val cta = ad.callToAction.orEmpty().ifBlank { "Open" }
    val iconDrawable: Drawable? = ad.icon?.drawable

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (layout == "list") Modifier.height(132.dp) else Modifier.aspectRatio(0.82f))
            .clickable {
                runCatching {
                    val view = com.google.android.gms.ads.nativead.NativeAdView(ad.responseInfo?.let { null } ?: return@clickable)
                    view.performClick()
                }
            },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (iconDrawable != null) {
                    Image(
                        bitmap = iconDrawable.toBitmap().asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Icon(
                        Icons.Default.Star,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = headline,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 6.dp, end = 4.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                ) {
                    Text(
                        text = "Ad",
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(vertical = 6.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primary,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = cta,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}
