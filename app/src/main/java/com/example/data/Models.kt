package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class MemoryCategory(val label: String) {
    PREFERENCE("Preference"),
    FACT("Fact"),
    ROUTINE("Routine"),
    INSTRUCTION("Instruction"),
    PROJECT("Project");

    companion object {
        fun fromRaw(raw: String?): MemoryCategory =
            entries.firstOrNull { it.name == raw?.uppercase() } ?: FACT
    }
}

enum class MemorySource(val label: String) {
    AUTO("Auto-captured"),
    PINNED("Pinned"),
    MANUAL("Manual");

    companion object {
        fun fromRaw(raw: String?): MemorySource =
            entries.firstOrNull { it.name == raw?.uppercase() } ?: MANUAL
    }
}

enum class LessonCategory(val label: String) {
    TONE("Tone"),
    ACCURACY("Accuracy"),
    FORMAT("Format"),
    WORKFLOW("Workflow"),
    BEHAVIOR("Behavior");

    companion object {
        fun fromRaw(raw: String?): LessonCategory =
            entries.firstOrNull { it.name == raw?.uppercase() } ?: BEHAVIOR
    }
}

enum class LessonSeverity(val label: String, val sortOrder: Int) {
    CRITICAL("Critical", 0),
    IMPORTANT("Important", 1),
    STYLE("Style", 2);

    companion object {
        fun fromRaw(raw: String?): LessonSeverity =
            entries.firstOrNull { it.name == raw?.uppercase() } ?: IMPORTANT
    }
}

enum class LessonSource(val label: String) {
    AUTO("Auto-learned"),
    FLAGGED("From reply"),
    MANUAL("Manual");

    companion object {
        fun fromRaw(raw: String?): LessonSource =
            entries.firstOrNull { it.name == raw?.uppercase() } ?: MANUAL
    }
}

enum class ChatRole {
    USER,
    ASSISTANT;

    companion object {
        fun fromRaw(raw: String?): ChatRole =
            entries.firstOrNull { it.name == raw?.uppercase() } ?: ASSISTANT
    }
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val email: String? = null,
    val autoCaptureMemories: Boolean = true,
    val autoLearnMistakes: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class MemoryItem(
    @DocumentId val id: String = "",
    val userId: String = "",
    val content: String = "",
    val category: String = MemoryCategory.FACT.name,
    val source: String = MemorySource.MANUAL.name,
    val active: Boolean = true,
    val recallCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    val parsedCategory: MemoryCategory get() = MemoryCategory.fromRaw(category)
    val parsedSource: MemorySource get() = MemorySource.fromRaw(source)
}

@Keep
@IgnoreExtraProperties
data class MistakeLesson(
    @DocumentId val id: String = "",
    val userId: String = "",
    val mistake: String = "",
    val correction: String = "",
    val category: String = LessonCategory.BEHAVIOR.name,
    val severity: String = LessonSeverity.IMPORTANT.name,
    val source: String = LessonSource.MANUAL.name,
    val active: Boolean = true,
    val appliedCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
) {
    val parsedCategory: LessonCategory get() = LessonCategory.fromRaw(category)
    val parsedSeverity: LessonSeverity get() = LessonSeverity.fromRaw(severity)
    val parsedSource: LessonSource get() = LessonSource.fromRaw(source)
}

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val role: String = ChatRole.USER.name,
    val content: String = "",
    val capturedMemoryLabels: List<String> = emptyList(),
    val capturedLessonLabels: List<String> = emptyList(),
    val flaggedMistake: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
) {
    val parsedRole: ChatRole get() = ChatRole.fromRaw(role)
}

sealed interface DataUiState<out T> {
    data object Loading : DataUiState<Nothing>
    data class Success<T>(val data: T) : DataUiState<T>
    data class Error(val message: String) : DataUiState<Nothing>
}

data class MemoryDraft(
    val content: String,
    val category: MemoryCategory,
)

data class LessonDraft(
    val mistake: String,
    val correction: String,
    val category: LessonCategory,
    val severity: LessonSeverity,
)

data class ExtractedInsights(
    val memories: List<MemoryDraft> = emptyList(),
    val lessons: List<LessonDraft> = emptyList(),
)
