package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

private enum class WakeTestStatus { LISTENING, PASSED, FAILED }

@Composable
fun WakeWordTestDialog(
    onStartTest: (onLiveHeard: (String) -> Unit, onMatched: (String) -> Unit, onError: (String) -> Unit) -> Unit,
    onStopTest: () -> Unit,
    onConfirmedEnable: () -> Unit,
    onDismiss: () -> Unit,
) {
    var status by remember { mutableStateOf(WakeTestStatus.LISTENING) }
    var heardText by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("Say \"Hey Flow\" out loud now…") }

    fun launchAttempt() {
        status = WakeTestStatus.LISTENING
        heardText = ""
        message = "Say \"Hey Flow\" out loud now…"
        onStartTest(
            { live -> heardText = live },
            { matched ->
                heardText = matched
                status = WakeTestStatus.PASSED
                message = "Perfect! TapFlow heard \"$matched\" and is ready to wake up anywhere."
                onConfirmedEnable()
            },
            { err ->
                status = WakeTestStatus.FAILED
                message = err
            },
        )
    }

    LaunchedEffect(Unit) {
        launchAttempt()
    }

    DisposableEffect(Unit) {
        onDispose { onStopTest() }
    }

    val pulseTransition = rememberInfiniteTransition(label = "wake_test_pulse")
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.09f,
        animationSpec = infiniteRepeatable(
            animation = tween(850, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulseScale",
    )

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("wake_word_test_dialog"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Hey Flow Voice Test",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )

                val circleColor = when (status) {
                    WakeTestStatus.LISTENING -> MaterialTheme.colorScheme.tertiary
                    WakeTestStatus.PASSED -> MaterialTheme.colorScheme.primary
                    WakeTestStatus.FAILED -> MaterialTheme.colorScheme.error
                }
                val iconTint = when (status) {
                    WakeTestStatus.LISTENING -> MaterialTheme.colorScheme.onTertiary
                    WakeTestStatus.PASSED -> MaterialTheme.colorScheme.onPrimary
                    WakeTestStatus.FAILED -> MaterialTheme.colorScheme.onError
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(104.dp),
                ) {
                    if (status == WakeTestStatus.LISTENING) {
                        Surface(
                            color = circleColor.copy(alpha = 0.22f),
                            shape = CircleShape,
                            modifier = Modifier
                                .size(96.dp)
                                .scale(pulseScale),
                        ) {}
                    }
                    Surface(
                        color = circleColor,
                        shape = CircleShape,
                        modifier = Modifier.size(72.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = when (status) {
                                    WakeTestStatus.LISTENING -> Icons.Rounded.Mic
                                    WakeTestStatus.PASSED -> Icons.Rounded.CheckCircle
                                    WakeTestStatus.FAILED -> Icons.Rounded.ErrorOutline
                                },
                                contentDescription = when (status) {
                                    WakeTestStatus.LISTENING -> "Listening for Hey Flow"
                                    WakeTestStatus.PASSED -> "Wake word verified"
                                    WakeTestStatus.FAILED -> "Wake word test failed"
                                },
                                tint = iconTint,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                }

                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )

                if (heardText.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RecordVoiceOver,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "\"$heardText\"",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("wake_test_close_button"),
                    ) {
                        Text(if (status == WakeTestStatus.PASSED) "Done" else "Cancel")
                    }
                    when (status) {
                        WakeTestStatus.FAILED -> {
                            Button(
                                onClick = { launchAttempt() },
                                modifier = Modifier.testTag("wake_test_retry_button"),
                            ) {
                                Text("Try Again")
                            }
                        }
                        WakeTestStatus.LISTENING -> {
                            Button(
                                onClick = { launchAttempt() },
                                modifier = Modifier.testTag("wake_test_restart_button"),
                            ) {
                                Text("Restart")
                            }
                        }
                        WakeTestStatus.PASSED -> {
                            Button(
                                onClick = onDismiss,
                                modifier = Modifier.testTag("wake_test_done_button"),
                            ) {
                                Text("Enable & Close")
                            }
                        }
                    }
                }
            }
        }
    }
}
