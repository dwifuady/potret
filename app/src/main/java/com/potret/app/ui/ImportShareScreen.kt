package com.potret.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.potret.app.share.SocialExporter
import com.potret.app.share.SocialSharePreset
import com.potret.app.ui.theme.PotretColors
import kotlinx.coroutines.launch

@Composable
fun ImportShareScreen(
    sourceUri: Uri,
    mimeType: String,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val displayName = remember(sourceUri) { resolveSharedDisplayName(context, sourceUri) }
    val isVideo = remember(mimeType) { !mimeType.startsWith("image/") }
    val presets = remember(isVideo) {
        SocialSharePreset.entries.filter { it.isForVideo == isVideo }
    }
    var exporting by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var status by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = true) { if (!exporting) onClose() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PotretColors.Obsidian)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 22.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(PotretColors.LeicaRed)
                        )
                        Text(
                            text = "SOCIAL SHARE IN",
                            color = PotretColors.MutedText,
                            fontSize = 11.sp,
                            letterSpacing = 1.8.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = displayName,
                        color = PotretColors.WarmWhite,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                    Text(
                        text = "Pre-sized for Instagram, WhatsApp & TikTok while keeping your original untouched.",
                        color = PotretColors.MutedText,
                        fontSize = 12.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(PotretColors.PillBg)
                        .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(12.dp))
                        .clickable(enabled = !exporting, onClick = onClose)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = PotretColors.WarmWhite,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            if (exporting) {
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = PotretColors.FocusGold,
                    trackColor = Color(0xFF26262C)
                )
                Text(
                    text = "${status ?: "Optimizing..."} ${(progress * 100).toInt()}%",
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
                            .background(PotretColors.SurfaceDark)
                            .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(14.dp))
                            .clickable {
                                exporting = true
                                progress = 0.05f
                                status = preset.title
                                scope.launch {
                                    val result = SocialExporter.export(
                                        context = context,
                                        sourceUri = sourceUri,
                                        displayName = displayName,
                                        preset = preset,
                                        onProgress = { p -> progress = p }
                                    )
                                    exporting = false
                                    if (result.isSuccess) {
                                        SocialExporter.launchShareSheet(context, result.getOrThrow())
                                        onClose()
                                    } else {
                                        status = "Export failed: ${result.exceptionOrNull()?.message}"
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
                            runCatching {
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = mimeType
                                    putExtra(Intent.EXTRA_STREAM, sourceUri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(
                                    Intent.createChooser(intent, "Share").apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                                onClose()
                            }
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

                val err = status
                if (!err.isNullOrBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Share,
                            contentDescription = null,
                            tint = PotretColors.LeicaRed,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = err,
                            color = PotretColors.LeicaRed,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

private fun resolveSharedDisplayName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: "Shared media"
}.getOrDefault("Shared media")
