package com.potret.app.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import com.potret.app.share.SocialExporter
import com.potret.app.share.SocialSharePreset
import com.potret.app.ui.theme.PotretColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class RecentMediaItem(
    val uri: Uri,
    val isVideo: Boolean,
    val dateAddedSec: Long,
    val displayName: String
)

object RecentMediaLoader {

    private val thumbCache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    suspend fun loadRecentPotretMedia(context: Context, limit: Int = 40): List<RecentMediaItem> =
        withContext(Dispatchers.IO) {
            val items = mutableListOf<RecentMediaItem>()

            runCatching {
                val projection = arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DATE_ADDED,
                    MediaStore.Images.Media.DISPLAY_NAME
                )
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
                    arrayOf("%Potret%"),
                    "${MediaStore.Images.Media.DATE_ADDED} DESC"
                )?.use { c ->
                    var count = 0
                    while (c.moveToNext() && count < limit) {
                        val id = c.getLong(0)
                        val date = c.getLong(1)
                        val name = c.getString(2) ?: "Photo"
                        items.add(
                            RecentMediaItem(
                                uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString()),
                                isVideo = false,
                                dateAddedSec = date,
                                displayName = name
                            )
                        )
                        count++
                    }
                }
            }

            runCatching {
                val projection = arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DATE_ADDED,
                    MediaStore.Video.Media.DISPLAY_NAME
                )
                context.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?",
                    arrayOf("%Potret%"),
                    "${MediaStore.Video.Media.DATE_ADDED} DESC"
                )?.use { c ->
                    var count = 0
                    while (c.moveToNext() && count < limit) {
                        val id = c.getLong(0)
                        val date = c.getLong(1)
                        val name = c.getString(2) ?: "Video"
                        items.add(
                            RecentMediaItem(
                                uri = Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id.toString()),
                                isVideo = true,
                                dateAddedSec = date,
                                displayName = name
                            )
                        )
                        count++
                    }
                }
            }

            items.sortedByDescending { it.dateAddedSec }.take(limit)
        }

    suspend fun loadThumbnail(context: Context, item: RecentMediaItem, maxEdge: Int = 1440): Bitmap? =
        withContext(Dispatchers.IO) {
            val cacheKey = "${item.uri}_$maxEdge"
            thumbCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return@withContext it }
            val decoded = runCatching {
                if (item.isVideo) {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, item.uri)
                        retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } finally {
                        retriever.release()
                    }
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(item.uri)?.use {
                        BitmapFactory.decodeStream(it, null, bounds)
                    }
                    val longest = max(bounds.outWidth, bounds.outHeight)
                    var sample = 1
                    while (longest / sample > maxEdge) sample *= 2
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    context.contentResolver.openInputStream(item.uri)?.use {
                        BitmapFactory.decodeStream(it, null, opts)
                    }
                }
            }.getOrNull()
            if (decoded != null) {
                thumbCache.put(cacheKey, decoded)
            }
            decoded
        }

    suspend fun readExifSummary(context: Context, item: RecentMediaItem): String =
        withContext(Dispatchers.IO) {
            if (item.isVideo) {
                return@withContext when {
                    item.displayName.contains("LOG10", ignoreCase = true) -> "VIDEO • 10-BIT XIAOMI LOG"
                    item.displayName.contains("HLG10", ignoreCase = true) -> "VIDEO • 10-BIT HLG10"
                    else -> "VIDEO • HEVC"
                }
            }
            runCatching {
                context.contentResolver.openInputStream(item.uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    val parts = mutableListOf<String>()
                    exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)?.let {
                        parts.add("${it}mm")
                    }
                    exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.toFloatOrNull()?.let { f ->
                        parts.add("f/${"%.2f".format(f).trimEnd('0').trimEnd('.')}")
                    }
                    exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.toDoubleOrNull()?.let { sec ->
                        if (sec > 0.0) {
                            val label = if (sec < 0.5) "1/${(1.0 / sec).roundToInt()}s" else "${"%.1f".format(sec)}s"
                            parts.add(label)
                        }
                    }
                    exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let {
                        parts.add("ISO $it")
                    }
                    if (parts.isEmpty()) item.displayName else parts.joinToString("  •  ")
                } ?: item.displayName
            }.getOrDefault(item.displayName)
        }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryOverlay(
    items: List<RecentMediaItem>,
    onClose: () -> Unit,
    onOpenDepthStudio: (Uri) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { items.size })
    val currentItem = items.getOrNull(pagerState.currentPage)

    var showShareSheet by remember { mutableStateOf(false) }
    var isExportingSocial by remember { mutableStateOf(false) }
    var exportProgress by remember { mutableFloatStateOf(0f) }
    var exportStatus by remember { mutableStateOf<String?>(null) }

    var exifSummary by remember { mutableStateOf("") }
    LaunchedEffect(currentItem?.uri) {
        exifSummary = if (currentItem != null) {
            RecentMediaLoader.readExifSummary(context, currentItem)
        } else {
            ""
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PotretColors.Obsidian)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        if (items.isEmpty()) {
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("No shots yet", color = PotretColors.WarmWhite, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.height(6.dp))
                Text("Photos and videos you take in Potret will appear here.", color = PotretColors.MutedText, fontSize = 12.sp)
            }
        } else {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val item = items[page]
                var bmp by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(item.uri) {
                    bmp = RecentMediaLoader.loadThumbnail(context, item, maxEdge = 1600)
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(vertical = 76.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val loaded = bmp
                    if (loaded != null) {
                        val img = remember(loaded) { loaded.asImageBitmap() }
                        Image(
                            bitmap = img,
                            contentDescription = item.displayName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (item.isVideo) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xB80A0A0B))
                                    .border(1.5.dp, PotretColors.WarmWhite, CircleShape)
                                    .clickable { openInSystemGallery(context, item) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = "Play Video",
                                    tint = PotretColors.WarmWhite,
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                        }
                    } else {
                        CircularProgressIndicator(
                            color = PotretColors.WarmWhite,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(PotretColors.PillBg)
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = PotretColors.WarmWhite)
            }

            if (currentItem != null) {
                val dateStr = remember(currentItem.dateAddedSec) {
                    SimpleDateFormat("MMM d • HH:mm", Locale.getDefault())
                        .format(Date(currentItem.dateAddedSec * 1000L))
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "${pagerState.currentPage + 1} / ${items.size}",
                        color = PotretColors.WarmWhite,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = dateStr,
                        color = PotretColors.MutedText,
                        fontSize = 11.sp
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(40.dp))
            }

            if (currentItem != null) {
                IconButton(
                    onClick = { openInSystemGallery(context, currentItem) },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(PotretColors.PillBg)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInNew,
                        contentDescription = "Open in Gallery",
                        tint = PotretColors.WarmWhite,
                        modifier = Modifier.size(19.dp)
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(40.dp))
            }
        }

        if (currentItem != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (exifSummary.isNotBlank()) {
                    Text(
                        text = exifSummary,
                        color = PotretColors.MutedText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        letterSpacing = 0.6.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(PotretColors.PillBg)
                            .border(1.dp, PotretColors.FocusGold.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
                            .clickable {
                                exportStatus = null
                                exportProgress = 0f
                                showShareSheet = true
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, tint = PotretColors.FocusGold, modifier = Modifier.size(16.dp))
                        Text("Social Share", color = PotretColors.WarmWhite, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }

                    if (!currentItem.isVideo) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(PotretColors.PillBg)
                                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(20.dp))
                                .clickable { onOpenDepthStudio(currentItem.uri) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, tint = PotretColors.FocusGold, modifier = Modifier.size(16.dp))
                            Text("Depth", color = PotretColors.WarmWhite, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(PotretColors.PillBg)
                            .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(20.dp))
                            .clickable { openInSystemGallery(context, currentItem) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.OpenInNew, contentDescription = null, tint = PotretColors.WarmWhite, modifier = Modifier.size(16.dp))
                        Text("Gallery", color = PotretColors.WarmWhite, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }

        if (showShareSheet && currentItem != null) {
            val presets = remember(currentItem.isVideo) {
                SocialSharePreset.entries.filter { it.isForVideo == currentItem.isVideo }
            }
            ModalBottomSheet(
                onDismissRequest = { if (!isExportingSocial) showShareSheet = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = PotretColors.SurfaceDark,
                contentColor = PotretColors.WarmWhite
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .navigationBarsPadding(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (currentItem.isVideo) "SOCIAL VIDEO EXPORT" else "SOCIAL PHOTO EXPORT",
                        color = PotretColors.MutedText,
                        fontSize = 11.sp,
                        letterSpacing = 1.6.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Pre-sized for Instagram, WhatsApp & TikTok while keeping your original untouched.",
                        color = PotretColors.MutedText,
                        fontSize = 12.sp
                    )

                    if (isExportingSocial) {
                        Spacer(modifier = Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { exportProgress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = PotretColors.FocusGold,
                            trackColor = Color(0xFF26262C)
                        )
                        Text(
                            text = "${exportStatus ?: "Optimizing..."} ${(exportProgress * 100).toInt()}%",
                            color = PotretColors.FocusGold,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    } else {
                        presets.forEach { preset ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(PotretColors.Obsidian)
                                    .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(14.dp))
                                    .clickable {
                                        isExportingSocial = true
                                        exportProgress = 0.05f
                                        exportStatus = preset.title
                                        scope.launch {
                                            val result = SocialExporter.export(
                                                context = context,
                                                sourceUri = currentItem.uri,
                                                displayName = currentItem.displayName,
                                                preset = preset,
                                                onProgress = { p -> exportProgress = p }
                                            )
                                            isExportingSocial = false
                                            if (result.isSuccess) {
                                                val exported = result.getOrThrow()
                                                showShareSheet = false
                                                SocialExporter.launchShareSheet(context, exported)
                                            } else {
                                                exportStatus = "Export failed: ${result.exceptionOrNull()?.message}"
                                            }
                                        }
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Text(
                                    text = preset.title,
                                    color = PotretColors.WarmWhite,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = preset.subtitle,
                                    color = PotretColors.MutedText,
                                    fontSize = 11.sp
                                )
                            }
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF1D1D22))
                                .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(14.dp))
                                .clickable {
                                    showShareSheet = false
                                    shareMedia(context, currentItem)
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = "Quick Standard Share",
                                color = PotretColors.WarmWhite,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Send directly via Android share sheet without re-sizing",
                                color = PotretColors.MutedText,
                                fontSize = 11.sp
                            )
                        }

                        val err = exportStatus
                        if (!err.isNullOrBlank()) {
                            Text(
                                text = err,
                                color = PotretColors.LeicaRed,
                                fontSize = 12.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                }
            }
        }
    }
}

private fun openInSystemGallery(context: Context, item: RecentMediaItem) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(item.uri, if (item.isVideo) "video/*" else "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}

private fun shareMedia(context: Context, item: RecentMediaItem) {
    runCatching {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = if (item.isVideo) "video/*" else "image/*"
            putExtra(Intent.EXTRA_STREAM, item.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Share"))
    }
}
