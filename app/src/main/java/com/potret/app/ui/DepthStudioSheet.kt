package com.potret.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.potret.app.ui.theme.PotretColors

@Composable
fun DepthStudioOverlay(
    state: DepthStudioState,
    onClose: () -> Unit,
    onDownloadModel: () -> Unit,
    onTapFocus: (Float, Float) -> Unit,
    onChangeFStop: (Float) -> Unit,
    onToggleOriginal: (Boolean) -> Unit,
    onSaveCopy: () -> Unit
) {
    val displayBitmap = if (state.showOriginal) state.originalBitmap else (state.renderedBitmap ?: state.originalBitmap)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PotretColors.Obsidian)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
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
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = PotretColors.WarmWhite
                    )
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "DEPTH STUDIO",
                        color = PotretColors.WarmWhite,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 2.sp
                    )
                    if (state.depthMap != null) {
                        Text(
                            text = if (state.showOriginal) "Original" else "f/${"%.1f".format(state.fStop)} • Tap to refocus",
                            color = PotretColors.FocusGold,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }

                if (state.depthMap != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (state.showOriginal) PotretColors.WarmWhite else PotretColors.PillBg)
                            .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(18.dp))
                            .clickable { onToggleOriginal(!state.showOriginal) }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = if (state.showOriginal) "Original" else "Compare",
                            color = if (state.showOriginal) PotretColors.Obsidian else PotretColors.WarmWhite,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(40.dp))
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                if (displayBitmap != null) {
                    val imgBitmap = remember(displayBitmap) { displayBitmap.asImageBitmap() }
                    val ratio = (displayBitmap.width.toFloat() / displayBitmap.height.toFloat()).coerceIn(0.45f, 2.2f)

                    Box(
                        modifier = Modifier
                            .aspectRatio(ratio)
                            .clip(RoundedCornerShape(16.dp))
                            .pointerInput(state.depthMap != null) {
                                if (state.depthMap != null) {
                                    detectTapGestures { offset ->
                                        val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                        val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                                        onTapFocus(nx, ny)
                                    }
                                }
                            }
                    ) {
                        Image(
                            bitmap = imgBitmap,
                            contentDescription = "Captured Photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )

                        if (state.depthMap != null && !state.showOriginal) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                val cx = state.focusX * size.width
                                val cy = state.focusY * size.height
                                val r = 26.dp.toPx()
                                drawCircle(
                                    color = PotretColors.FocusGold.copy(alpha = 0.92f),
                                    radius = r,
                                    center = Offset(cx, cy),
                                    style = Stroke(width = 1.8.dp.toPx())
                                )
                                drawCircle(
                                    color = PotretColors.FocusGold,
                                    radius = 3.dp.toPx(),
                                    center = Offset(cx, cy)
                                )
                            }
                        }

                        if (state.isComputingDepth) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color(0x88000000)),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(
                                        color = PotretColors.FocusGold,
                                        strokeWidth = 2.5.dp,
                                        modifier = Modifier.size(32.dp)
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Text(
                                        text = "Mapping depth on-device...",
                                        color = PotretColors.WarmWhite,
                                        fontSize = 13.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(PotretColors.SurfaceDark)
                    .border(1.dp, PotretColors.PillBorder, RoundedCornerShape(24.dp))
                    .padding(horizontal = 20.dp, vertical = 16.dp)
            ) {
                when {
                    !state.isModelReady -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoFixHigh,
                                contentDescription = null,
                                tint = PotretColors.FocusGold,
                                modifier = Modifier.size(24.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Apple-Style Focus & Depth Control",
                                    color = PotretColors.WarmWhite,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = "One-time download of Depth Anything V2 (~25 MB). Runs 100% offline afterward.",
                                    color = PotretColors.MutedText,
                                    fontSize = 12.sp
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        if (state.isDownloadingModel) {
                            LinearProgressIndicator(
                                progress = { state.downloadProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = PotretColors.LeicaRed,
                                trackColor = Color(0xFF2B2B30)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Downloading AI Depth model... ${(state.downloadProgress * 100).toInt()}%",
                                color = PotretColors.MutedText,
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        } else {
                            Button(
                                onClick = onDownloadModel,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PotretColors.LeicaRed,
                                    contentColor = PotretColors.WarmWhite
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Enable AI Depth (25 MB)", fontWeight = FontWeight.SemiBold)
                            }
                        }
                        state.statusMessage?.let { msg ->
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(text = msg, color = PotretColors.MutedText, fontSize = 11.sp)
                        }
                    }

                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "APERTURE",
                                color = PotretColors.MutedText,
                                fontSize = 11.sp,
                                letterSpacing = 1.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "f/${"%.1f".format(state.fStop)}",
                                color = PotretColors.FocusGold,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace
                            )
                        }

                        Slider(
                            value = state.fStop,
                            onValueChange = onChangeFStop,
                            valueRange = 1.4f..16.0f,
                            enabled = state.depthMap != null && !state.isSaving,
                            colors = SliderDefaults.colors(
                                thumbColor = PotretColors.WarmWhite,
                                activeTrackColor = PotretColors.FocusGold,
                                inactiveTrackColor = Color(0xFF2D2D33)
                            )
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("f/1.4 Creamy", color = PotretColors.MutedText, fontSize = 11.sp)
                            Text("f/16 Sharp", color = PotretColors.MutedText, fontSize = 11.sp)
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            state.statusMessage?.let { msg ->
                                Text(
                                    text = msg,
                                    color = PotretColors.FocusGold,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f)
                                )
                            } ?: Spacer(modifier = Modifier.weight(1f))

                            Button(
                                onClick = onSaveCopy,
                                enabled = state.depthMap != null && !state.isSaving,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PotretColors.WarmWhite,
                                    contentColor = PotretColors.Obsidian
                                ),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text(
                                    text = if (state.isSaving) "Saving..." else "Save Portrait",
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
