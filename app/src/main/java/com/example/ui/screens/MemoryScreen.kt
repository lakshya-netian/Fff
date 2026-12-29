package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.DataUiState
import com.example.data.MemoryCategory
import com.example.data.MemoryItem
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.MetricPillCard
import com.example.ui.components.PillBadge

@Composable
fun MemoryScreen(
    memoriesState: DataUiState<List<MemoryItem>>,
    onAddClick: () -> Unit,
    onEditClick: (MemoryItem) -> Unit,
    onToggleActive: (MemoryItem) -> Unit,
    onDeleteClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<MemoryCategory?>(null) }

    when (memoriesState) {
        is DataUiState.Loading -> {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
        }

        is DataUiState.Error -> {
            EmptyStatePanel(
                icon = Icons.Rounded.ErrorOutline,
                title = "Could not load memories",
                subtitle = memoriesState.message,
                accentColor = MaterialTheme.colorScheme.error,
                modifier = modifier.fillMaxSize(),
            )
        }

        is DataUiState.Success -> {
            val allMemories = memoriesState.data
            val activeCount = remember(allMemories) { allMemories.count { it.active } }
            val totalRecalls = remember(allMemories) { allMemories.sumOf { it.recallCount } }

            val filtered = remember(allMemories, searchQuery, selectedCategory) {
                allMemories.filter { item ->
                    val matchesCat = selectedCategory == null || item.parsedCategory == selectedCategory
                    val matchesSearch = searchQuery.isBlank() ||
                        item.content.contains(searchQuery.trim(), ignoreCase = true)
                    matchesCat && matchesSearch
                }.sortedWith(
                    compareByDescending<MemoryItem> { it.active }
                        .thenByDescending { it.createdAt?.seconds ?: 0L }
                )
            }

            LazyColumn(
                modifier = modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MetricPillCard(
                            label = "Active Memories",
                            value = activeCount.toString(),
                            accentColor = MaterialTheme.colorScheme.primary,
                            icon = Icons.Rounded.Bookmark,
                            modifier = Modifier.weight(1f),
                        )
                        MetricPillCard(
                            label = "Times Recalled",
                            value = totalRecalls.toString(),
                            accentColor = MaterialTheme.colorScheme.secondary,
                            icon = Icons.Rounded.History,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                item {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search what you told TapFlow…") },
                        leadingIcon = {
                            Icon(Icons.Rounded.Search, contentDescription = null)
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("memory_search_input"),
                    )
                }

                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = selectedCategory == null,
                            onClick = { selectedCategory = null },
                            label = { Text("All (${allMemories.size})") },
                        )
                        MemoryCategory.entries.forEach { cat ->
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                                label = { Text(cat.label) },
                            )
                        }
                    }
                }

                if (filtered.isEmpty()) {
                    item {
                        EmptyStatePanel(
                            icon = Icons.Rounded.Bookmark,
                            title = if (allMemories.isEmpty()) stringResource(R.string.memories_empty_title) else "No matching memories",
                            subtitle = if (allMemories.isEmpty()) {
                                stringResource(R.string.memories_empty_subtitle)
                            } else {
                                "Try clearing your search or selecting a different category."
                            },
                            accentColor = MaterialTheme.colorScheme.primary,
                            action = if (allMemories.isEmpty()) {
                                {
                                    Button(onClick = onAddClick, modifier = Modifier.testTag("empty_add_memory_button")) {
                                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.size(6.dp))
                                        Text(stringResource(R.string.action_add_memory))
                                    }
                                }
                            } else null,
                        )
                    }
                } else {
                    itemsIndexed(
                        items = filtered,
                        key = { index, item -> item.id.ifBlank { "mem_$index" } },
                    ) { _, item ->
                        MemoryCard(
                            item = item,
                            onEdit = { onEditClick(item) },
                            onToggle = { onToggleActive(item) },
                            onDelete = { onDeleteClick(item.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryCard(
    item: MemoryItem,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(
            width = 1.dp,
            color = if (item.active) {
                MaterialTheme.colorScheme.outlineVariant
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("memory_item_card"),
    ) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PillBadge(
                    text = item.parsedCategory.label.uppercase(),
                    containerColor = if (item.active) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    contentColor = if (item.active) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                PillBadge(
                    text = item.parsedSource.label,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.weight(1f))
                Switch(
                    checked = item.active,
                    onCheckedChange = { onToggle() },
                )
            }

            Text(
                text = item.content,
                style = MaterialTheme.typography.bodyLarge,
                color = if (item.active) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(end = 6.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Recalled ${item.recallCount}×",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = onEdit) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Edit memory",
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
