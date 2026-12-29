package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.example.core.TapFlowPrefs
import com.example.data.LessonCategory
import com.example.data.LessonSeverity
import com.example.data.MemoryCategory
import com.example.data.MemoryItem
import com.example.data.MistakeLesson
import com.example.data.UserProfile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEditMemorySheet(
    existing: MemoryItem?,
    onDismiss: () -> Unit,
    onSave: (content: String, category: MemoryCategory, active: Boolean) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var content by remember(existing) { mutableStateOf(existing?.content.orEmpty()) }
    var category by remember(existing) { mutableStateOf(existing?.parsedCategory ?: MemoryCategory.PREFERENCE) }
    var active by remember(existing) { mutableStateOf(existing?.active ?: true) }
    var validationError by remember { mutableStateOf<String?>(null) }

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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Bookmark,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = if (existing == null) "Save to Memory Vault" else "Edit Memory",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            OutlinedTextField(
                value = content,
                onValueChange = {
                    content = it.take(600)
                    validationError = null
                },
                label = { Text("What should TapFlow remember?") },
                placeholder = { Text("e.g. I work in IST timezone and prefer concise replies.") },
                supportingText = { Text("${content.length}/600") },
                isError = validationError != null,
                minLines = 3,
                maxLines = 5,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("memory_content_input"),
            )
            if (validationError != null) {
                Text(
                    text = validationError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Text(
                text = "Category",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MemoryCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = category == cat,
                        onClick = { category = cat },
                        label = { Text(cat.label) },
                        modifier = Modifier.testTag("memory_cat_${cat.name.lowercase()}"),
                    )
                }
            }

            if (existing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Active in AI context", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Pause without deleting if you only need this temporarily.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = active, onCheckedChange = { active = it })
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Button(
                    onClick = {
                        if (content.trim().isEmpty()) {
                            validationError = "Please enter something for TapFlow to remember."
                        } else {
                            onSave(content.trim(), category, active)
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("save_memory_button"),
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEditLessonSheet(
    existing: MistakeLesson?,
    flaggedReplyPreview: String? = null,
    initialMistakeText: String? = null,
    onDismiss: () -> Unit,
    onSave: (
        mistake: String,
        correction: String,
        category: LessonCategory,
        severity: LessonSeverity,
        active: Boolean,
        regenerateReply: Boolean,
    ) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var mistake by remember(existing, flaggedReplyPreview, initialMistakeText) {
        mutableStateOf(
            existing?.mistake
                ?: initialMistakeText
                ?: if (!flaggedReplyPreview.isNullOrBlank()) {
                    "Previous reply: \"${flaggedReplyPreview.take(140).replace("\n", " ")}…\""
                } else ""
        )
    }
    var correction by remember(existing) { mutableStateOf(existing?.correction.orEmpty()) }
    var category by remember(existing) { mutableStateOf(existing?.parsedCategory ?: LessonCategory.BEHAVIOR) }
    var severity by remember(existing) { mutableStateOf(existing?.parsedSeverity ?: LessonSeverity.IMPORTANT) }
    var active by remember(existing) { mutableStateOf(existing?.active ?: true) }
    var regenerate by remember(flaggedReplyPreview) { mutableStateOf(flaggedReplyPreview != null) }
    var errorText by remember { mutableStateOf<String?>(null) }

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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                )
                Text(
                    text = when {
                        flaggedReplyPreview != null -> "Teach From This Mistake"
                        existing == null -> "Log a Mistake Lesson"
                        else -> "Edit Lesson"
                    },
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            Text(
                text = "TapFlow injects active lessons before every response so it never repeats the same error.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
                value = mistake,
                onValueChange = {
                    mistake = it.take(500)
                    errorText = null
                },
                label = { Text("What mistake happened?") },
                placeholder = { Text("e.g. Wrote a long wall of text instead of steps.") },
                supportingText = { Text("${mistake.length}/500") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("lesson_mistake_input"),
            )

            OutlinedTextField(
                value = correction,
                onValueChange = {
                    correction = it.take(600)
                    errorText = null
                },
                label = { Text("What should TapFlow do instead?") },
                placeholder = { Text("e.g. Always reply in 3–5 short numbered steps.") },
                supportingText = { Text("${correction.length}/600") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("lesson_correction_input"),
            )

            if (errorText != null) {
                Text(
                    text = errorText.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Text("Severity", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LessonSeverity.entries.forEach { sev ->
                    FilterChip(
                        selected = severity == sev,
                        onClick = { severity = sev },
                        label = { Text(sev.label) },
                        modifier = Modifier.testTag("lesson_sev_${sev.name.lowercase()}"),
                    )
                }
            }

            Text("Area", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LessonCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = category == cat,
                        onClick = { category = cat },
                        label = { Text(cat.label) },
                    )
                }
            }

            if (flaggedReplyPreview != null) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Checkbox(
                            checked = regenerate,
                            onCheckedChange = { regenerate = it },
                        )
                        Text(
                            text = "Retry my last request right now using this new rule",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                }
            } else if (existing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Enforce guardrail", style = MaterialTheme.typography.titleSmall)
                    Switch(checked = active, onCheckedChange = { active = it })
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Button(
                    onClick = {
                        when {
                            mistake.trim().isEmpty() -> errorText = "Describe what went wrong."
                            correction.trim().isEmpty() -> errorText = "Enter the rule TapFlow should follow instead."
                            else -> onSave(
                                mistake.trim(),
                                correction.trim(),
                                category,
                                severity,
                                active,
                                regenerate && flaggedReplyPreview != null,
                            )
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.tertiary,
                        contentColor = MaterialTheme.colorScheme.onTertiary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("save_lesson_button"),
                ) {
                    Text(if (flaggedReplyPreview != null) "Learn Rule" else stringResource(R.string.action_save))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActiveContextSheet(
    memories: List<MemoryItem>,
    lessons: List<MistakeLesson>,
    systemPromptPreview: String,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val activeMemories = memories.filter { it.active }
    val activeLessons = lessons.filter { it.active }
    var showRawPrompt by remember { mutableStateOf(false) }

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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Psychology,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "Active Context",
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            Text(
                text = "Every reply TapFlow sends is guided by these live guardrails and saved memories.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MetricPillCard(
                    label = "Active Memories",
                    value = activeMemories.size.toString(),
                    accentColor = MaterialTheme.colorScheme.primary,
                    icon = Icons.Rounded.Bookmark,
                    modifier = Modifier.weight(1f),
                )
                MetricPillCard(
                    label = "Guardrails On",
                    value = activeLessons.size.toString(),
                    accentColor = MaterialTheme.colorScheme.tertiary,
                    icon = Icons.Rounded.Shield,
                    modifier = Modifier.weight(1f),
                )
            }

            if (activeLessons.isNotEmpty()) {
                Text(
                    text = "Guardrails enforced first",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
                activeLessons.take(6).forEach { lesson ->
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "${lesson.parsedSeverity.label} · ${lesson.parsedCategory.label}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                            Text(
                                text = lesson.correction,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            if (activeMemories.isNotEmpty()) {
                Text(
                    text = "Remembered facts & preferences",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                activeMemories.take(6).forEach { item ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = item.content,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            TextButton(
                onClick = { showRawPrompt = !showRawPrompt },
                modifier = Modifier.testTag("toggle_prompt_preview_button"),
            ) {
                Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (showRawPrompt) "Hide live prompt" else "Inspect live AI instructions")
            }

            if (showRawPrompt) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.small,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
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
        }
    }
}
