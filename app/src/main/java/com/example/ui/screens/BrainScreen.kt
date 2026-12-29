package com.example.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.DataUiState
import com.example.data.MemoryItem
import com.example.data.MistakeLesson

enum class BrainSubTab(val label: String) {
    MEMORIES("Memories"),
    LESSONS("Mistakes Learned"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrainScreen(
    selectedSubTab: BrainSubTab,
    onSelectSubTab: (BrainSubTab) -> Unit,
    memoriesState: DataUiState<List<MemoryItem>>,
    lessonsState: DataUiState<List<MistakeLesson>>,
    onAddMemory: () -> Unit,
    onEditMemory: (MemoryItem) -> Unit,
    onToggleMemory: (MemoryItem) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onAddLesson: () -> Unit,
    onEditLesson: (MistakeLesson) -> Unit,
    onToggleLesson: (MistakeLesson) -> Unit,
    onDeleteLesson: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            BrainSubTab.entries.forEachIndexed { index, subTab ->
                SegmentedButton(
                    selected = selectedSubTab == subTab,
                    onClick = { onSelectSubTab(subTab) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = BrainSubTab.entries.size,
                    ),
                    modifier = Modifier.testTag("brain_tab_${subTab.name.lowercase()}"),
                ) {
                    Text(subTab.label)
                }
            }
        }

        when (selectedSubTab) {
            BrainSubTab.MEMORIES -> {
                MemoryScreen(
                    memoriesState = memoriesState,
                    onAddClick = onAddMemory,
                    onEditClick = onEditMemory,
                    onToggleActive = onToggleMemory,
                    onDeleteClick = onDeleteMemory,
                    modifier = Modifier.weight(1f),
                )
            }

            BrainSubTab.LESSONS -> {
                LessonsScreen(
                    lessonsState = lessonsState,
                    onAddClick = onAddLesson,
                    onEditClick = onEditLesson,
                    onToggleActive = onToggleLesson,
                    onDeleteClick = onDeleteLesson,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
