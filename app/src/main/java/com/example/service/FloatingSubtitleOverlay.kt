package com.example.service

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.CaptionSourceType
import com.example.model.LiveSessionState
import com.example.model.OverlayPreferences
import com.example.ui.theme.LuminousTeal
import com.example.ui.theme.TarjimTheme
import com.example.ui.theme.WarmAmber
import kotlin.math.roundToInt

@Composable
fun FloatingSubtitleOverlay(
    sessionState: LiveSessionState,
    preferences: OverlayPreferences,
    hasScreenCapture: Boolean,
    onDragBy: (dx: Int, dy: Int) -> Unit,
    onToggleExpand: () -> Unit,
    onTogglePause: () -> Unit,
    onCaptureScreenNow: () -> Unit,
    onStopService: () -> Unit
) {
    TarjimTheme(darkTheme = true) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            val dragModifier = Modifier.pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDragBy(dragAmount.x.roundToInt(), dragAmount.y.roundToInt())
                }
            }

            if (!preferences.isOverlayExpanded) {
                MinimizedOverlayPill(
                    sessionState = sessionState,
                    opacity = preferences.overlayOpacity,
                    modifier = dragModifier,
                    onExpand = onToggleExpand
                )
            } else {
                ExpandedSubtitleCard(
                    sessionState = sessionState,
                    preferences = preferences,
                    hasScreenCapture = hasScreenCapture,
                    dragModifier = dragModifier,
                    onToggleExpand = onToggleExpand,
                    onTogglePause = onTogglePause,
                    onCaptureScreenNow = onCaptureScreenNow,
                    onStopService = onStopService
                )
            }
        }
    }
}

@Composable
private fun MinimizedOverlayPill(
    sessionState: LiveSessionState,
    opacity: Float,
    modifier: Modifier = Modifier,
    onExpand: () -> Unit
) {
    val pulse by rememberInfiniteTransition(label = "pillPulse").animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(800),
            repeatMode = RepeatMode.Reverse
        ),
        label = "alpha"
    )
    val dotColor = when {
        sessionState.isPaused -> WarmAmber
        sessionState.isRunning -> LuminousTeal.copy(alpha = pulse)
        else -> Color.Gray
    }

    Surface(
        shape = RoundedCornerShape(28.dp),
        color = Color(0xFF0A101E).copy(alpha = opacity.coerceIn(0.65f, 0.96f)),
        border = BorderStroke(1.dp, LuminousTeal.copy(alpha = 0.45f)),
        shadowElevation = 10.dp,
        modifier = modifier
            .widthIn(min = 140.dp, max = 260.dp)
            .clickable(onClick = onExpand)
            .testTag("overlay_minimized_pill")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Rounded.Translate,
                contentDescription = stringResource(R.string.overlay_expand_cd),
                tint = LuminousTeal,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = sessionState.currentCaption?.translatedText ?: "ترجم فوري",
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ExpandedSubtitleCard(
    sessionState: LiveSessionState,
    preferences: OverlayPreferences,
    hasScreenCapture: Boolean,
    dragModifier: Modifier,
    onToggleExpand: () -> Unit,
    onTogglePause: () -> Unit,
    onCaptureScreenNow: () -> Unit,
    onStopService: () -> Unit
) {
    val isBusy = sessionState.isProcessingAudio || sessionState.isProcessingScreen
    val badgeColor by animateColorAsState(
        targetValue = when {
            sessionState.isPaused -> WarmAmber
            sessionState.currentCaption?.sourceType == CaptionSourceType.SCREEN_TEXT -> Color(0xFF64B5F6)
            else -> LuminousTeal
        },
        label = "badgeColor"
    )

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color(0xFF0A101E).copy(alpha = preferences.overlayOpacity),
        border = BorderStroke(1.dp, Color(0xFF283A5E)),
        shadowElevation = 14.dp,
        modifier = Modifier
            .widthIn(min = 280.dp, max = 360.dp)
            .testTag("overlay_expanded_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            // Draggable Header Bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = dragModifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(badgeColor)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = sessionState.currentCaption?.let {
                            "${it.sourceType.arabicLabel} • ${it.detectedLanguage}"
                        } ?: sessionState.statusText,
                        color = Color(0xFFCBD5E1),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isBusy) {
                        Spacer(modifier = Modifier.width(6.dp))
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.8.dp,
                            color = LuminousTeal
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasScreenCapture) {
                        IconButton(
                            onClick = onCaptureScreenNow,
                            modifier = Modifier.testTag("overlay_btn_capture_screen")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DocumentScanner,
                                contentDescription = stringResource(R.string.overlay_translate_screen_cd),
                                tint = LuminousTeal,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = onTogglePause,
                        modifier = Modifier.testTag("overlay_btn_pause")
                    ) {
                        Icon(
                            imageVector = if (sessionState.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = stringResource(R.string.overlay_pause_cd),
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = onToggleExpand,
                        modifier = Modifier.testTag("overlay_btn_minimize")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.overlay_minimize_cd),
                            tint = Color(0xFF94A3B8),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = onStopService,
                        modifier = Modifier.testTag("overlay_btn_close")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.overlay_close_cd),
                            tint = Color(0xFFFF6B6B),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            // Live Translated Subtitle Content
            AnimatedContent(
                targetState = sessionState.currentCaption,
                label = "subtitleTransition"
            ) { caption ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                ) {
                    if (sessionState.errorMessage != null) {
                        Text(
                            text = sessionState.errorMessage,
                            color = Color(0xFFFFB74D),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    } else if (caption == null) {
                        Text(
                            text = if (sessionState.isPaused) {
                                stringResource(R.string.overlay_paused)
                            } else {
                                stringResource(R.string.overlay_listening)
                            },
                            color = Color(0xFF94A3B8),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    } else {
                        if (preferences.showOriginalText && caption.originalText.isNotBlank()) {
                            Text(
                                text = caption.originalText,
                                color = Color(0xFF94A3B8),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                        Text(
                            text = caption.translatedText,
                            color = Color.White,
                            fontSize = preferences.subtitleFontSizeSp.sp,
                            lineHeight = (preferences.subtitleFontSizeSp * 1.38f).sp,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
        }
    }
}
