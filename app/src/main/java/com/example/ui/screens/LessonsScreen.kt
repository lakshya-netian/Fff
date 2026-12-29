package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.DataUiState
import com.example.data.LessonSeverity
import com.example.data.MistakeLesson
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.LocalArtworkImage
import com.example.ui.components.MetricPillCard
import com.example.ui.components.PillBadge

private enum class LessonFilter(val label: String) {
    ALL("All"),
    CRITICAL("Critical"),
    ACTIVE("Active"),
    PAUSED("Paused"),
}

@Composable
fun LessonsScreen(
    lessonsState: DataUiState<List<MistakeLesson>>,
    onAddClick: () -> Unit,
    onEditClick: (MistakeLesson) -> Unit,
    onToggleActive: (MistakeLesson) -> Unit,
    onDeleteClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedFilter by remember { mutableStateOf(LessonFilter.ALL) }

    when (lessonsState) {
        is DataUiState.Loading -> {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.tertiary)
            }
        }

        is DataUiState.Error -> {
            EmptyStatePanel(
                icon = Icons.Rounded.ErrorOutline,
                title = "Could not load mistake journal",
                subtitle = lessonsState.message,
                accentColor = MaterialTheme.colorScheme.error,
                modifier = modifier.fillMaxSize(),
            )
        }

        is DataUiState.Success -> {
            val allLessons = lessonsState.data
            val activeCount = remember(allLessons) { allLessons.count { it.active } }
            val criticalCount = remember(allLessons) {
                allLessons.count { it.active && it.parsedSeverity == LessonSeverity.CRITICAL }
            }
            val totalApplied = remember(allLessons) { allLessons.sumOf { it.appliedCount } }

            val filtered = remember(allLessons, selectedFilter) {
                allLessons.filter { lesson ->
                    when (selectedFilter) {
                        LessonFilter.ALL -> true
                        LessonFilter.CRITICAL -> lesson.parsedSeverity == LessonSeverity.CRITICAL
                        LessonFilter.ACTIVE -> lesson.active
                        LessonFilter.PAUSED -> !lesson.active
                    }
                }.sortedWith(
                    compareByDescending<MistakeLesson> { it.active }
                        .thenBy { it.parsedSeverity.sortOrder }
                        .thenByDescending { it.appliedCount }
                )
            }

            LazyColumn(
                modifier = modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 172.dp)
                            .clip(MaterialTheme.shapes.large),
                    ) {
                        LocalArtworkImage(
                            resId = R.drawable.img_lessons_banner,
                            contentDescription = "Learning from mistakes abstract trajectory banner",
                            modifier = Modifier.matchParentSize(),
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            Color(0xE610161D),
                                            Color(0x6610161D),
                                        )
                                    )
                                ),
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            PillBadge(
                                text = "NEVER REPEAT",
                                containerColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.32f),
                                contentColor = Color(0xFFFFE7CC),
                                icon = Icons.Rounded.Shield,
                            )
                            Text(
                                text = stringResource(R.string.lessons_title),
                                style = MaterialTheme.typography.headlineMedium,
                                color = Color.White,
                            )
                            Text(
                                text = "Every correction becomes an active rule checked before replies.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFFDCE4EA),
                            )
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MetricPillCard(
                            label = "Guardrails",
                            value = activeCount.toString(),
                            accentColor = MaterialTheme.colorScheme.tertiary,
                            icon = Icons.Rounded.Shield,
                            modifier = Modifier.weight(1f),
                        )
                        MetricPillCard(
                            label = "Critical",
                            value = criticalCount.toString(),
                            accentColor = MaterialTheme.colorScheme.error,
                            icon = Icons.Rounded.PriorityHigh,
                            modifier = Modifier.weight(1f),
                        )
                        MetricPillCard(
                            label = "Applied",
                            value = totalApplied.toString(),
                            accentColor = MaterialTheme.colorScheme.primary,
                            icon = Icons.Rounded.VerifiedUser,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LessonFilter.entries.forEach { filter ->
                            FilterChip(
                                selected = selectedFilter == filter,
                                onClick = { selectedFilter = filter },
                                label = { Text(filter.label) },
                            )
                        }
                    }
                }

                if (filtered.isEmpty()) {
                    item {
                        EmptyStatePanel(
                            icon = Icons.Rounded.Shield,
                            title = if (allLessons.isEmpty()) stringResource(R.string.lessons_empty_title) else "No lessons match filter",
                            subtitle = if (allLessons.isEmpty()) {
                                stringResource(R.string.lessons_empty_subtitle)
                            } else {
                                "Switch filter chips above to view all logged rules."
                            },
                            accentColor = MaterialTheme.colorScheme.tertiary,
                            action = if (allLessons.isEmpty()) {
                                {
                                    Button(
                                        onClick = onAddClick,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.tertiary,
                                            contentColor = MaterialTheme.colorScheme.onTertiary,
                                        ),
                                        modifier = Modifier.testTag("empty_log_mistake_button"),
                                    ) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.size(6.dp))
                                        Text(stringResource(R.string.action_log_mistake))
                                    }
                                }
                            } else null,
                        )
                    }
                } else {
                    itemsIndexed(
                        items = filtered,
                        key = { index, lesson -> lesson.id.ifBlank { "lesson_$index" } },
                    ) { _, lesson ->
                        LessonCard(
                            lesson = lesson,
                            onEdit = { onEditClick(lesson) },
                            onToggle = { onToggleActive(lesson) },
                            onDelete = { onDeleteClick(lesson.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LessonCard(
    lesson: MistakeLesson,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    val severityBg = when (lesson.parsedSeverity) {
        LessonSeverity.CRITICAL -> MaterialTheme.colorScheme.errorContainer
        LessonSeverity.IMPORTANT -> MaterialTheme.colorScheme.tertiaryContainer
        LessonSeverity.STYLE -> MaterialTheme.colorScheme.secondaryContainer
    }
    val severityFg = when (lesson.parsedSeverity) {
        LessonSeverity.CRITICAL -> MaterialTheme.colorScheme.onErrorContainer
        LessonSeverity.IMPORTANT -> MaterialTheme.colorScheme.onTertiaryContainer
        LessonSeverity.STYLE -> MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = 1.dp,
            color = if (lesson.active && lesson.parsedSeverity == LessonSeverity.CRITICAL) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("lesson_item_card"),
    ) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PillBadge(
                    text = lesson.parsedSeverity.label.uppercase(),
                    containerColor = if (lesson.active) severityBg else MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = if (lesson.active) severityFg else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PillBadge(
                    text = lesson.parsedCategory.label,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.weight(1f))
                Switch(
                    checked = lesson.active,
                    onCheckedChange = { onToggle() },
                )
            }

            // Mistake -> Guardrail transformation card
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 6.dp),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "AVOID MISTAKE",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        text = lesson.mistake,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Icon(
                        imageVector = Icons.Rounded.ArrowDownward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "DO THIS INSTEAD",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = lesson.correction,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${lesson.parsedSource.label} · Applied ${lesson.appliedCount}×",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = onEdit) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Edit lesson",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.action_delete),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
