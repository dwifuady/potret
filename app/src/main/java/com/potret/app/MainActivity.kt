package com.potret.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.potret.app.ui.CameraScreen
import com.potret.app.ui.CameraViewModel
import com.potret.app.ui.ImportShareScreen
import com.potret.app.ui.theme.PotretColors
import com.potret.app.ui.theme.PotretTheme

class MainActivity : ComponentActivity() {

    private val viewModel: CameraViewModel by viewModels()
    private var incomingShare: SharedIncoming? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        incomingShare = extractSharedMedia(intent)
        val shared = incomingShare
        if (shared != null) {
            setContent {
                PotretTheme {
                    ImportShareScreen(
                        sourceUri = shared.uri,
                        mimeType = shared.mimeType,
                        onClose = { finish() }
                    )
                }
            }
            return
        }

        setContent {
            PotretTheme {
                var hasCamera by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                            PackageManager.PERMISSION_GRANTED
                    )
                }
                var hasAudio by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                    )
                }

                val permLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { results ->
                    hasCamera = results[Manifest.permission.CAMERA] == true ||
                        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                    hasAudio = results[Manifest.permission.RECORD_AUDIO] == true ||
                        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                    if (hasCamera) {
                        viewModel.cameraController.start()
                    }
                }

                LaunchedEffect(Unit) {
                    if (!hasCamera) {
                        permLauncher.launch(
                            arrayOf(
                                Manifest.permission.CAMERA,
                                Manifest.permission.RECORD_AUDIO
                            )
                        )
                    }
                }

                if (hasCamera) {
                    CameraScreen(
                        viewModel = viewModel,
                        hasAudioPermission = hasAudio
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(PotretColors.Obsidian)
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(CircleShape)
                                    .background(PotretColors.LeicaRed)
                            )
                            Spacer(modifier = Modifier.height(20.dp))
                            Text(
                                text = "Potret",
                                color = PotretColors.WarmWhite,
                                fontSize = 26.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 1.sp
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Allow camera & microphone access to capture photos and graded video.",
                                color = PotretColors.MutedText,
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Button(
                                onClick = {
                                    permLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.CAMERA,
                                            Manifest.permission.RECORD_AUDIO
                                        )
                                    )
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PotretColors.LeicaRed,
                                    contentColor = PotretColors.WarmWhite
                                ),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text("Continue", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (incomingShare != null) return
        viewModel.startSensors()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.cameraController.start()
        }
    }

    override fun onPause() {
        super.onPause()
        if (incomingShare != null) return
        viewModel.stopSensors()
        viewModel.cameraController.stop()
    }
}

private data class SharedIncoming(
    val uri: Uri,
    val mimeType: String
)

private fun extractSharedMedia(intent: Intent?): SharedIncoming? {
    if (intent?.action != Intent.ACTION_SEND) return null
    val stream = runCatching {
        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    }.getOrNull() ?: return null
    return SharedIncoming(stream, intent.type ?: "video/*")
}
