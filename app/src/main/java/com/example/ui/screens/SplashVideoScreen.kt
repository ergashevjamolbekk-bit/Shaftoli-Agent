package com.example.ui.screens

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun SplashVideoScreen(
    onFinished: () -> Unit,
) {
    var finished by remember { mutableStateOf(false) }
    var progressStarted by remember { mutableStateOf(false) }
    var videoReady by remember { mutableStateOf(false) }
    var videoFailed by remember { mutableStateOf(false) }

    val progress by animateFloatAsState(
        targetValue = if (progressStarted) 1f else 0f,
        animationSpec = tween(durationMillis = 8000, easing = LinearEasing),
        label = "splash_progress",
    )

    val mediaPlayerRef = remember { arrayOfNulls<MediaPlayer>(1) }
    val surfaceRef = remember { arrayOfNulls<Surface>(1) }
    val isPrepared = remember { AtomicBoolean(false) }
    val isReleased = remember { AtomicBoolean(false) }

    fun releasePlayerSafely() {
        if (isReleased.compareAndSet(false, true)) {
            val mp = mediaPlayerRef[0]
            mediaPlayerRef[0] = null
            try {
                mp?.setSurface(null)
                if (isPrepared.get()) {
                    try {
                        if (mp?.isPlaying == true) {
                            mp.stop()
                        }
                    } catch (_: IllegalStateException) {
                    }
                }
                mp?.release()
            } catch (_: Exception) {
            }
            try {
                surfaceRef[0]?.release()
            } catch (_: Exception) {
            }
            surfaceRef[0] = null
        }
    }

    fun finishSplash() {
        if (!finished) {
            finished = true
            releasePlayerSafely()
            onFinished()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            releasePlayerSafely()
        }
    }

    LaunchedEffect(Unit) {
        progressStarted = true
        delay(8200L)
        finishSplash()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF070B16), Color(0xFF0F172A), Color(0xFF090E1A))
                )
            )
    ) {
        // Fallback artwork visible smoothly before video starts or if codec fails
        if (!videoReady || videoFailed) {
            Image(
                painter = painterResource(id = R.drawable.img_shaftoli_agent),
                contentDescription = "Shaftoli Agent",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (!videoFailed) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    TextureView(ctx).apply {
                        isOpaque = false
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(
                                surfaceTexture: SurfaceTexture,
                                width: Int,
                                height: Int,
                            ) {
                                if (isReleased.get()) return
                                try {
                                    val surface = Surface(surfaceTexture)
                                    surfaceRef[0] = surface
                                    val mp = MediaPlayer()
                                    mediaPlayerRef[0] = mp
                                    val videoUri = Uri.parse(
                                        "android.resource://${ctx.packageName}/${R.raw.splash_intro}"
                                    )
                                    mp.setDataSource(ctx, videoUri)
                                    mp.setSurface(surface)
                                    mp.isLooping = false
                                    mp.setOnErrorListener { _, _, _ ->
                                        videoFailed = true
                                        true
                                    }
                                    mp.setOnCompletionListener {
                                        finishSplash()
                                    }
                                    mp.setOnPreparedListener { prepared ->
                                        if (isReleased.get()) return@setOnPreparedListener
                                        isPrepared.set(true)
                                        applyCenterCropTransform(
                                            textureView = this@apply,
                                            viewWidth = width,
                                            viewHeight = height,
                                            videoWidth = prepared.videoWidth,
                                            videoHeight = prepared.videoHeight,
                                        )
                                        prepared.start()
                                        videoReady = true
                                    }
                                    mp.prepareAsync()
                                } catch (_: Exception) {
                                    videoFailed = true
                                }
                            }

                            override fun onSurfaceTextureSizeChanged(
                                surfaceTexture: SurfaceTexture,
                                width: Int,
                                height: Int,
                            ) {
                                val mp = mediaPlayerRef[0] ?: return
                                if (isPrepared.get() && !isReleased.get()) {
                                    applyCenterCropTransform(
                                        textureView = this@apply,
                                        viewWidth = width,
                                        viewHeight = height,
                                        videoWidth = mp.videoWidth,
                                        videoHeight = mp.videoHeight,
                                    )
                                }
                            }

                            override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
                                releasePlayerSafely()
                                return true
                            }

                            override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit
                        }
                    }
                }
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0x66060A14),
                            Color(0x1A060A14),
                            Color(0xCC060A14),
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color(0x66131C33),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = Color(0xFF38BDF8),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "SHAFTOLI AI AGENT",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFE2E8F0),
                        )
                    }
                }

                FilledTonalButton(
                    onClick = { finishSplash() },
                    modifier = Modifier.testTag("skip_splash_button"),
                ) {
                    Text("O'tkazib yuborish")
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = "O'tkazib yuborish",
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Shaftoli Agent",
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "Gmail • Drive • Rejalar • Kontaktlar • Ob-havo",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFCBD5E1),
                )
                Spacer(Modifier.height(20.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth(0.72f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(50)),
                    color = Color(0xFF38BDF8),
                    trackColor = Color(0x33FFFFFF),
                )
                Spacer(Modifier.height(8.dp))
                val secondsLeft = ((1f - progress) * 8f).toInt().coerceIn(0, 8)
                Text(
                    text = "Yuklanmoqda... ${secondsLeft}s",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF94A3B8),
                )
            }
        }
    }
}

private fun applyCenterCropTransform(
    textureView: TextureView,
    viewWidth: Int,
    viewHeight: Int,
    videoWidth: Int,
    videoHeight: Int,
) {
    if (viewWidth <= 0 || viewHeight <= 0 || videoWidth <= 0 || videoHeight <= 0) return
    val scaleX = viewWidth.toFloat() / videoWidth
    val scaleY = viewHeight.toFloat() / videoHeight
    val maxScale = maxOf(scaleX, scaleY)
    val scaledWidth = videoWidth * maxScale
    val scaledHeight = videoHeight * maxScale
    val dx = (viewWidth - scaledWidth) / 2f
    val dy = (viewHeight - scaledHeight) / 2f
    val matrix = Matrix()
    matrix.setScale(scaledWidth / viewWidth, scaledHeight / viewHeight)
    matrix.postTranslate(dx, dy)
    textureView.setTransform(matrix)
}
