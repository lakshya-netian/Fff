package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.automation.AgentPhase
import com.example.automation.AgentRuntimeState
import com.example.automation.AgentStepLog
import com.example.automation.FloatingControllerService
import com.example.automation.TapFlowAccessibilityBridge
import com.example.core.TapFlowPrefs
import com.example.ui.components.PillBadge

private val QuickScreenCommands = listOf(
    "Open Settings",
    "Open notifications",
    "Read this screen",
    "Scroll down",
    "Go home",
)

@Composable
fun AgentScreen(
    agentState: AgentRuntimeState,
    autoSpeak: Boolean,
    liveVisionEnabled: Boolean,
    wakeWordEnabled: Boolean,
    wakeWordTested: Boolean,
    accessibilityConnected: Boolean,
    activeMemoriesCount: Int,
    activeLessonsCount: Int,
    onRunCommand: (String) -> Unit,
    onToggleVoice: () -> Unit,
    onStopAgent: () -> Unit,
    onToggleAutoSpeak: (Boolean) -> Unit,
    onToggleLiveVision: (Boolean) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit,
    onOpenWakeWordTest: () -> Unit,
    onOpenContextSheet: () -> Unit,
    onFlagStepMistake: (AgentStepLog) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var commandText by remember { mutableStateOf("") }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var accessibilityEnabledInSettings by remember {
        mutableStateOf(TapFlowAccessibilityBridge.isEnabledInSettings(context))
    }
    var canDrawOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    val powerManager = remember(context) { context.getSystemService(PowerManager::class.java) }
    var ignoringBatteryOpt by remember {
        mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false)
    }

    // Refresh permissions whenever the user returns from system Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasMicPermission =
                    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                        PackageManager.PERMISSION_GRANTED
                accessibilityEnabledInSettings = TapFlowAccessibilityBridge.isEnabledInSettings(context)
                canDrawOverlay = Settings.canDrawOverlays(context)
                ignoringBatteryOpt = powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var pendingWakeTestAfterPermission by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (granted) {
            if (pendingWakeTestAfterPermission) {
                pendingWakeTestAfterPermission = false
                onOpenWakeWordTest()
            } else {
                onToggleVoice()
            }
        } else {
            pendingWakeTestAfterPermission = false
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        if (canDrawOverlay) FloatingControllerService.start(context)
    }

    val startVoiceWithPermission: () -> Unit = {
        pendingWakeTestAfterPermission = false
        if (hasMicPermission) {
            onToggleVoice()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val startWakeTestWithPermission: () -> Unit = {
        if (hasMicPermission) {
            onOpenWakeWordTest()
        } else {
            pendingWakeTestAfterPermission = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val toggleOverlay: () -> Unit = {
        if (!canDrawOverlay) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            )
            context.startActivity(intent)
        } else if (agentState.isOverlayActive) {
            FloatingControllerService.stop(context)
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                FloatingControllerService.start(context)
            }
        }
    }

    val isBusy = agentState.phase == AgentPhase.THINKING || agentState.phase == AgentPhase.ACTING

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Top active brain pill
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        onClick = onOpenContextSheet,
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.testTag("agent_context_pill"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Psychology,
                                contentDescription = "Active memory and guardrails",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "$activeMemoriesCount mem · $activeLessonsCount rules",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    Surface(
                        onClick = { onToggleAutoSpeak(!autoSpeak) },
                        shape = RoundedCornerShape(999.dp),
                        color = if (autoSpeak) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        modifier = Modifier.testTag("toggle_auto_speak_pill"),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = if (autoSpeak) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                                contentDescription = "Toggle spoken replies",
                                tint = if (autoSpeak) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (autoSpeak) "Voice On" else "Muted",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (autoSpeak) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }
            }

            // Live breathing talkable voice orb hero
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.extraLarge,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PillBadge(
                            text = agentState.phase.label.uppercase(),
                            containerColor = when (agentState.phase) {
                                AgentPhase.LISTENING -> MaterialTheme.colorScheme.tertiaryContainer
                                AgentPhase.ACTING, AgentPhase.THINKING -> MaterialTheme.colorScheme.primaryContainer
                                AgentPhase.ERROR -> MaterialTheme.colorScheme.errorContainer
                                else -> MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            contentColor = when (agentState.phase) {
                                AgentPhase.LISTENING -> MaterialTheme.colorScheme.onTertiaryContainer
                                AgentPhase.ACTING, AgentPhase.THINKING -> MaterialTheme.colorScheme.onPrimaryContainer
                                AgentPhase.ERROR -> MaterialTheme.colorScheme.onErrorContainer
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )

                        TalkableVoiceOrb(
                            phase = agentState.phase,
                            rms = agentState.voiceRms,
                            onClick = {
                                if (isBusy) onStopAgent() else startVoiceWithPermission()
                            },
                        )

                        Text(
                            text = when (agentState.phase) {
                                AgentPhase.LISTENING -> agentState.liveTranscript.ifBlank { "Speak your command…" }
                                AgentPhase.THINKING -> "Reading screen & planning next tap…"
                                AgentPhase.ACTING -> agentState.steps.lastOrNull()?.detail ?: "Controlling screen…"
                                AgentPhase.SPEAKING -> agentState.lastSpokenReply.ifBlank { "Speaking…" }
                                AgentPhase.ERROR -> agentState.lastError ?: "Something went wrong."
                                AgentPhase.IDLE -> if (agentState.lastSpokenReply.isNotBlank()) {
                                    agentState.lastSpokenReply
                                } else {
                                    "Tap the orb and tell me what to do on your phone."
                                }
                            },
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )

                        if (agentState.phase == AgentPhase.LISTENING) {
                            val secLabel = "${"%.1f".format(TapFlowPrefs.getSilenceConfirmMs(context) / 1000f)}".removeSuffix(".0")
                            Text(
                                text = "Take your time — waits ${secLabel}s after you stop speaking (tap orb to confirm now)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        } else if (agentState.activeCommand.isNotBlank()) {
                            Text(
                                text = "Last command: \"${agentState.activeCommand}\"",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }

            // Real Screen Control & Floating Bubble readiness toggles
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ControlStatusRow(
                        icon = Icons.Rounded.AccessibilityNew,
                        title = "Screen Control (Accessibility)",
                        subtitle = when {
                            accessibilityConnected -> "Connected — can read, tap, type & swipe"
                            accessibilityEnabledInSettings -> "Enabled in Settings, but not connected yet. Toggle it OFF and back ON in Accessibility Settings."
                            else -> "Tap to enable in Android Accessibility Settings"
                        },
                        active = accessibilityConnected,
                        accent = MaterialTheme.colorScheme.primary,
                        onClick = {
                            TapFlowAccessibilityBridge.openAccessibilitySettings(context)
                        },
                        trailingContent = {
                            if (accessibilityConnected) {
                                TextButton(
                                    onClick = {
                                        val diag = TapFlowAccessibilityBridge.runDiagnostic(context)
                                        Toast.makeText(context, diag.detail, Toast.LENGTH_LONG).show()
                                    },
                                    modifier = Modifier.testTag("test_accessibility_button"),
                                ) {
                                    Text("TEST")
                                }
                            } else {
                                PillBadge(
                                    text = if (accessibilityEnabledInSettings) "REBIND" else "ENABLE",
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        },
                        testTag = "accessibility_status_card",
                    )

                    if (!accessibilityConnected) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = if (accessibilityEnabledInSettings) {
                                        "Settings shows \"Not working\"? Open Accessibility → TapFlow → toggle OFF then ON."
                                    } else {
                                        "On Android 13+, if greyed out: App Info → ⋮ → Allow restricted settings."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(
                                    onClick = {
                                        if (accessibilityEnabledInSettings) {
                                            TapFlowAccessibilityBridge.openAccessibilitySettings(context)
                                        } else {
                                            TapFlowAccessibilityBridge.openAppInfoSettings(context)
                                        }
                                    },
                                ) {
                                    Text(if (accessibilityEnabledInSettings) "Fix" else "App Info")
                                }
                            }
                        }
                    }

                    val supportsLiveVision = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    val needsVisionRebind = supportsLiveVision && accessibilityConnected && !agentState.liveVisionAvailable
                    ControlStatusRow(
                        icon = if (agentState.isLiveVisionActive) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        title = "Live Screen Vision (RAM only)",
                        subtitle = when {
                            !supportsLiveVision -> "Requires Android 11 or newer"
                            !accessibilityConnected -> "Enable Screen Control above to watch your screen"
                            needsVisionRebind -> "Toggle TapFlow OFF then ON in Accessibility once to enable live vision"
                            agentState.isLiveVisionActive -> "Watching screen continuously — nothing saved to your phone"
                            else -> "Paused — toggle ON to keep seeing your screen"
                        },
                        active = agentState.isLiveVisionActive,
                        accent = MaterialTheme.colorScheme.secondary,
                        onClick = {
                            when {
                                !supportsLiveVision -> Unit
                                !accessibilityConnected || needsVisionRebind ->
                                    TapFlowAccessibilityBridge.openAccessibilitySettings(context)
                                else -> onToggleLiveVision(!liveVisionEnabled)
                            }
                        },
                        trailingContent = {
                            when {
                                needsVisionRebind -> PillBadge(
                                    text = "REBIND",
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                                supportsLiveVision && accessibilityConnected -> Switch(
                                    checked = liveVisionEnabled,
                                    onCheckedChange = onToggleLiveVision,
                                )
                                else -> PillBadge(
                                    text = "OFF",
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        testTag = "live_vision_status_card",
                    )

                    ControlStatusRow(
                        icon = Icons.Rounded.RecordVoiceOver,
                        title = "Wake Word (\"Hey Flow\")",
                        subtitle = when {
                            !wakeWordTested -> "Take a quick voice test to wake TapFlow anywhere by saying \"Hey Flow\""
                            !canDrawOverlay -> "Allow Floating Controller below so \"Hey Flow\" wakes over any app"
                            wakeWordEnabled && agentState.isWakeWordListening -> "Listening everywhere — say \"Hey Flow\" anytime"
                            wakeWordEnabled -> "Enabled — open Floating Controller to listen over other apps"
                            else -> "Calibrated — toggle ON to wake up with \"Hey Flow\""
                        },
                        active = wakeWordTested && wakeWordEnabled,
                        accent = MaterialTheme.colorScheme.tertiary,
                        onClick = {
                            if (!wakeWordTested) {
                                startWakeTestWithPermission()
                            } else {
                                onToggleWakeWord(!wakeWordEnabled)
                            }
                        },
                        trailingContent = {
                            if (!wakeWordTested) {
                                PillBadge(
                                    text = "TEST",
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = startWakeTestWithPermission,
                                        modifier = Modifier.testTag("retest_wake_word_button"),
                                    ) {
                                        Text("Test")
                                    }
                                    Switch(
                                        checked = wakeWordEnabled,
                                        onCheckedChange = { enabled ->
                                            if (enabled && !hasMicPermission) {
                                                startWakeTestWithPermission()
                                            } else {
                                                onToggleWakeWord(enabled)
                                            }
                                        },
                                    )
                                }
                            }
                        },
                        testTag = "wake_word_status_card",
                    )

                    ControlStatusRow(
                        icon = Icons.Rounded.Layers,
                        title = "Floating Screen Controller",
                        subtitle = when {
                            !canDrawOverlay -> "Grant Display Over Other Apps to float over any app"
                            agentState.isOverlayActive -> "Glowing orb active — tap to speak, long-press to open app"
                            else -> "Ready — toggle ON to show glowing AI orb"
                        },
                        active = agentState.isOverlayActive,
                        accent = MaterialTheme.colorScheme.tertiary,
                        onClick = toggleOverlay,
                        trailingContent = {
                            if (canDrawOverlay) {
                                Switch(
                                    checked = agentState.isOverlayActive,
                                    onCheckedChange = { toggleOverlay() },
                                )
                            } else {
                                PillBadge(
                                    text = "ALLOW",
                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        },
                        testTag = "floating_overlay_card",
                    )

                    ControlStatusRow(
                        icon = Icons.Rounded.BatterySaver,
                        title = "Keep active in background",
                        subtitle = if (ignoringBatteryOpt) {
                            "Unrestricted — settings & floating orb stay active"
                        } else {
                            "Set battery to Unrestricted so Android doesn't pause it"
                        },
                        active = ignoringBatteryOpt,
                        accent = MaterialTheme.colorScheme.primary,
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
                        trailingContent = {
                            PillBadge(
                                text = if (ignoringBatteryOpt) "ON" else "SETUP",
                                containerColor = if (ignoringBatteryOpt) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                                contentColor = if (ignoringBatteryOpt) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        },
                        testTag = "battery_optimization_card",
                    )
                }
            }

            // Quick 1-tap automation chips
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Quick actions",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        QuickScreenCommands.forEach { cmd ->
                            AssistChip(
                                onClick = { onRunCommand(cmd) },
                                label = { Text(cmd) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Rounded.TouchApp,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                            )
                        }
                    }
                }
            }

            // Live step-by-step execution feed
            if (agentState.steps.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Execution steps (${agentState.steps.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (isBusy) {
                            TextButton(onClick = onStopAgent) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Stop")
                            }
                        }
                    }
                }

                itemsIndexed(
                    items = agentState.steps,
                    key = { index, step -> "step_${index}_${step.timestampMs}" },
                ) { _, step ->
                    StepLogCard(
                        step = step,
                        onFlagMistake = { onFlagStepMistake(step) },
                    )
                }
            }
        }

        // Inline command bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 2.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = commandText,
                    onValueChange = { commandText = it.take(1000) },
                    placeholder = {
                        Text(
                            text = "Type a screen command (e.g. Open Settings)…",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(22.dp),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (commandText.isNotBlank() && !isBusy) {
                                val cmd = commandText
                                commandText = ""
                                onRunCommand(cmd)
                            }
                        }
                    ),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        focusedContainerColor = MaterialTheme.colorScheme.surface,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("agent_command_input"),
                )

                FilledIconButton(
                    onClick = {
                        if (isBusy) {
                            onStopAgent()
                        } else if (commandText.isNotBlank()) {
                            val cmd = commandText
                            commandText = ""
                            onRunCommand(cmd)
                        } else {
                            startVoiceWithPermission()
                        }
                    },
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = if (isBusy) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("agent_run_or_mic_button"),
                ) {
                    Icon(
                        imageVector = when {
                            isBusy -> Icons.Rounded.Stop
                            commandText.isNotBlank() -> Icons.AutoMirrored.Rounded.Send
                            else -> Icons.Rounded.Mic
                        },
                        contentDescription = if (isBusy) "Stop agent" else "Run or speak command",
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TalkableVoiceOrb(
    phase: AgentPhase,
    rms: Float,
    onClick: () -> Unit,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "orb_pulse")
    val breathe by infiniteTransition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breathe",
    )

    val primaryColor = MaterialTheme.colorScheme.primary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val errorColor = MaterialTheme.colorScheme.error
    val orbColor = when (phase) {
        AgentPhase.LISTENING -> tertiaryColor
        AgentPhase.ERROR -> errorColor
        else -> primaryColor
    }
    val ringScale = when (phase) {
        AgentPhase.LISTENING -> 1f + (rms * 0.28f)
        AgentPhase.THINKING, AgentPhase.ACTING, AgentPhase.SPEAKING -> breathe
        else -> 1f
    }

    Box(
        modifier = Modifier
            .size(144.dp)
            .clickable(onClick = onClick)
            .testTag("talkable_voice_orb"),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val baseRadius = size.minDimension * 0.34f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        orbColor.copy(alpha = 0.26f),
                        Color.Transparent,
                    ),
                    center = center,
                    radius = baseRadius * 1.48f * ringScale,
                ),
                radius = baseRadius * 1.48f * ringScale,
                center = center,
            )
            drawCircle(
                color = orbColor.copy(alpha = 0.16f),
                radius = baseRadius * 1.22f * ringScale,
                center = center,
            )
        }
        Surface(
            color = orbColor,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = CircleShape,
            shadowElevation = 6.dp,
            modifier = Modifier.size(86.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                when (phase) {
                    AgentPhase.THINKING -> CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(34.dp),
                    )
                    AgentPhase.ACTING -> Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = "Stop controlling screen",
                        modifier = Modifier.size(36.dp),
                    )
                    else -> Icon(
                        imageVector = Icons.Rounded.Mic,
                        contentDescription = "Speak command to TapFlow",
                        modifier = Modifier.size(36.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun ControlStatusRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit,
    trailingContent: @Composable () -> Unit,
    testTag: String,
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = 1.dp,
            color = if (active) accent.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outlineVariant,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = accent.copy(alpha = 0.14f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(38.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            trailingContent()
        }
    }
}

@Composable
private fun StepLogCard(
    step: AgentStepLog,
    onFlagMistake: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = 1.dp,
            color = if (step.succeeded) {
                MaterialTheme.colorScheme.outlineVariant
            } else {
                MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (step.succeeded) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = if (step.succeeded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Step ${step.stepNumber} · ${step.actionType.label}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = step.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onFlagMistake) {
                Icon(Icons.Rounded.Flag, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Fix")
            }
        }
    }
}
