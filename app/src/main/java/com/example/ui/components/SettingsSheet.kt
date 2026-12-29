package com.example.ui.components

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.automation.TapFlowAccessibilityBridge
import com.example.core.TapFlowPrefs
import com.example.data.UserProfile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    displayName: String,
    email: String?,
    profile: UserProfile?,
    memoriesCount: Int,
    lessonsCount: Int,
    autoSpeak: Boolean,
    systemPromptPreview: String,
    onToggleAutoSpeak: (Boolean) -> Unit,
    onToggleAutoMemories: (Boolean) -> Unit,
    onToggleAutoMistakes: (Boolean) -> Unit,
    onSilenceConfirmChanged: (Long) -> Unit,
    onSpeechRateChanged: (Float) -> Unit,
    onWakeBeepChanged: (Boolean) -> Unit,
    onHapticsChanged: (Boolean) -> Unit,
    onOrbEdgeSnapChanged: (Boolean) -> Unit,
    onOrbSizeChanged: (Int) -> Unit,
    onAutoRecoverChanged: (Boolean) -> Unit,
    onShowTapIndicatorChanged: (Boolean) -> Unit,
    onResetOrbPosition: () -> Unit,
    onClearChat: () -> Unit,
    onSignOut: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current

    var confirmClear by remember { mutableStateOf(false) }
    var showPrompt by remember { mutableStateOf(false) }

    val autoCapture = profile?.autoCaptureMemories ?: TapFlowPrefs.isAutoCaptureMemories(context)
    val autoLearn = profile?.autoLearnMistakes ?: TapFlowPrefs.isAutoLearnMistakes(context)

    var silenceMs by remember { mutableLongStateOf(TapFlowPrefs.getSilenceConfirmMs(context)) }
    var speechRate by remember { mutableFloatStateOf(TapFlowPrefs.getSpeechRate(context)) }
    var wakeBeep by remember { mutableStateOf(TapFlowPrefs.isWakeBeepEnabled(context)) }
    var haptics by remember { mutableStateOf(TapFlowPrefs.isHapticsEnabled(context)) }
    var edgeSnap by remember { mutableStateOf(TapFlowPrefs.isOrbEdgeSnapEnabled(context)) }
    var orbSizeDp by remember { mutableIntStateOf(TapFlowPrefs.getOrbSizeDp(context)) }
    var autoRecover by remember { mutableStateOf(TapFlowPrefs.isAutoRecoverEnabled(context)) }
    var showTapIndicator by remember { mutableStateOf(TapFlowPrefs.isShowTapIndicator(context)) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.titleLarge,
            )

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = displayName.ifBlank { "TapFlow User" },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!email.isNullOrBlank()) {
                        Text(
                            text = email,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "$memoriesCount memories · $lessonsCount mistake lessons synced",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            SettingsSectionLabel("Voice & Wake")

            SettingsSwitchRow(
                title = "Speak replies aloud",
                subtitle = "Read voice responses and screen action summaries out loud.",
                checked = autoSpeak,
                onCheckedChange = onToggleAutoSpeak,
                testTag = "toggle_auto_speak",
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Silence confirm delay", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1500L to "1.5s", 2000L to "2s", 3000L to "3s").forEach { (ms, label) ->
                        FilterChip(
                            selected = silenceMs == ms,
                            onClick = {
                                silenceMs = ms
                                onSilenceConfirmChanged(ms)
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Voice speed", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0.9f to "0.9×", 1.06f to "Normal", 1.25f to "1.25×").forEach { (rate, label) ->
                        FilterChip(
                            selected = kotlin.math.abs(speechRate - rate) < 0.05f,
                            onClick = {
                                speechRate = rate
                                onSpeechRateChanged(rate)
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }

            SettingsSwitchRow(
                title = "Wake beep chime",
                subtitle = "Play a soft beep when \"Hey Flow\" wakes TapFlow up.",
                checked = wakeBeep,
                onCheckedChange = {
                    wakeBeep = it
                    onWakeBeepChanged(it)
                },
                testTag = "toggle_wake_beep",
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsSectionLabel("Floating Orb & Control")

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Floating orb size", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(48 to "Compact", 58 to "Medium", 68 to "Large").forEach { (dpSize, label) ->
                        FilterChip(
                            selected = orbSizeDp == dpSize,
                            onClick = {
                                orbSizeDp = dpSize
                                onOrbSizeChanged(dpSize)
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }

            SettingsSwitchRow(
                title = "Snap orb to screen edge",
                subtitle = "Smoothly dock the orb to left or right after dragging.",
                checked = edgeSnap,
                onCheckedChange = {
                    edgeSnap = it
                    onOrbEdgeSnapChanged(it)
                },
                testTag = "toggle_edge_snap",
            )

            SettingsSwitchRow(
                title = "Haptic feedback",
                subtitle = "Subtle vibration when tapping the orb or waking up.",
                checked = haptics,
                onCheckedChange = {
                    haptics = it
                    onHapticsChanged(it)
                },
                testTag = "toggle_haptics",
            )

            SettingsSwitchRow(
                title = "Show live tap ripple",
                subtitle = "Flash a quick glowing ring where TapFlow taps on screen.",
                checked = showTapIndicator,
                onCheckedChange = {
                    showTapIndicator = it
                    onShowTapIndicatorChanged(it)
                },
                testTag = "toggle_tap_ripple",
            )

            SettingsSwitchRow(
                title = "Self-healing recovery",
                subtitle = "When a popup, error, or missed button appears, fix it and finish the task.",
                checked = autoRecover,
                onCheckedChange = {
                    autoRecover = it
                    onAutoRecoverChanged(it)
                },
                testTag = "toggle_auto_recover",
            )

            OutlinedButton(
                onClick = onResetOrbPosition,
                modifier = Modifier.fillMaxWidth().testTag("reset_orb_button"),
            ) {
                Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Reset floating orb position")
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsSectionLabel("Memory & Learning")

            SettingsSwitchRow(
                title = "Auto-capture memories",
                subtitle = "Automatically remember facts & preferences you mention.",
                checked = autoCapture,
                onCheckedChange = onToggleAutoMemories,
                testTag = "toggle_auto_memories",
            )

            SettingsSwitchRow(
                title = "Auto-learn from mistakes",
                subtitle = "Turn corrections into permanent guardrails automatically.",
                checked = autoLearn,
                onCheckedChange = onToggleAutoMistakes,
                testTag = "toggle_auto_mistakes",
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SettingsSectionLabel("Quick System Shortcuts")

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { TapFlowAccessibilityBridge.openAccessibilitySettings(context) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.AccessibilityNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Accessibility", maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }.onFailure {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${context.packageName}"),
                                )
                            )
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.BatterySaver, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Battery", maxLines = 1)
                }
            }

            OutlinedButton(
                onClick = { showPrompt = !showPrompt },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (showPrompt) "Hide active AI instructions" else "Preview active AI instructions")
            }

            if (showPrompt) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = systemPromptPreview,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            OutlinedButton(
                onClick = { confirmClear = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clear_chat_button"),
            ) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Clear chat history (keep memory & lessons)")
            }

            Button(
                onClick = onSignOut,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sign_out_button"),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.action_sign_out))
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear chat messages?") },
            text = {
                Text("Your conversation thread will be cleared, but all saved memories and learned mistake lessons will stay intact.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClear = false
                        onClearChat()
                        onDismiss()
                    }
                ) {
                    Text("Clear chat", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun SettingsSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag),
        )
    }
}
