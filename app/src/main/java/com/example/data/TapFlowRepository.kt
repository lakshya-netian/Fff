package com.example.data

import android.content.Context
import com.example.R
import com.example.core.OperationType
import com.example.core.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class TapFlowRepository(
    private val db: FirebaseFirestore,
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("Please sign in with Google to access TapFlow data.")

    private fun userDoc(uid: String) = db.collection("users").document(uid)

    fun observeProfile(expectedUid: String): Flow<UserProfile?> = flow {
        val uid = expectedUid.ifBlank { requireUserId() }
        val path = "users/$uid"
        emitAll(
            userDoc(uid).snapshots()
                .map { snapshot ->
                    snapshot.toObject(
                        UserProfile::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = findFirestoreException(error)
                    if (firestoreError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(firestoreError ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeMemories(expectedUid: String): Flow<List<MemoryItem>> = flow {
        val uid = expectedUid.ifBlank { requireUserId() }
        val path = "users/$uid/memories"
        emitAll(
            userDoc(uid).collection("memories")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        MemoryItem::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = findFirestoreException(error)
                    if (firestoreError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(firestoreError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeLessons(expectedUid: String): Flow<List<MistakeLesson>> = flow {
        val uid = expectedUid.ifBlank { requireUserId() }
        val path = "users/$uid/lessons"
        emitAll(
            userDoc(uid).collection("lessons")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        MistakeLesson::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = findFirestoreException(error)
                    if (firestoreError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(firestoreError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeMessages(expectedUid: String): Flow<List<ChatMessage>> = flow {
        val uid = expectedUid.ifBlank { requireUserId() }
        val path = "users/$uid/messages"
        emitAll(
            userDoc(uid).collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = findFirestoreException(error)
                    if (firestoreError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(firestoreError ?: error, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun ensureUserProfile(displayName: String, email: String?): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid)
            path = ref.path
            val existing = ref.get().await()
            if (!existing.exists()) {
                val payload = mapOf<String, Any?>(
                    "userId" to uid,
                    "displayName" to displayName.trim().take(100).ifBlank { "TapFlow User" },
                    "email" to email?.trim()?.take(200)?.ifBlank { null },
                    "autoCaptureMemories" to true,
                    "autoLearnMistakes" to true,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp(),
                ).filterValues { it != null }
                ref.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun updateLearningPreferences(
        autoCaptureMemories: Boolean,
        autoLearnMistakes: Boolean,
    ): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid)
            path = ref.path
            ref.update(
                mapOf(
                    "autoCaptureMemories" to autoCaptureMemories,
                    "autoLearnMistakes" to autoLearnMistakes,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun addMemory(
        content: String,
        category: MemoryCategory,
        source: MemorySource,
    ): Result<String> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/memories"
        return try {
            val uid = requireUserId()
            val clean = content.trim().take(600)
            require(clean.isNotEmpty()) { "Memory text cannot be empty." }
            val ref = userDoc(uid).collection("memories").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "content" to clean,
                "category" to category.name,
                "source" to source.name,
                "active" to true,
                "recallCount" to 0L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateMemory(
        memoryId: String,
        content: String,
        category: MemoryCategory,
        active: Boolean,
    ): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/memories/$memoryId"
        return try {
            val uid = requireUserId()
            require(memoryId.isNotBlank()) { "Memory ID is required." }
            val clean = content.trim().take(600)
            require(clean.isNotEmpty()) { "Memory text cannot be empty." }
            val ref = userDoc(uid).collection("memories").document(memoryId)
            path = ref.path
            ref.update(
                mapOf(
                    "content" to clean,
                    "category" to category.name,
                    "active" to active,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun incrementMemoryRecalls(memoryIds: List<String>): Result<Unit> {
        if (memoryIds.isEmpty()) return Result.success(Unit)
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/memories"
        return try {
            val uid = requireUserId()
            memoryIds.filter { it.isNotBlank() }.distinct().take(15).forEach { id ->
                val ref = userDoc(uid).collection("memories").document(id)
                path = ref.path
                try {
                    ref.update(
                        mapOf(
                            "recallCount" to FieldValue.increment(1L),
                            "updatedAt" to FieldValue.serverTimestamp(),
                        )
                    ).await()
                } catch (e: FirebaseFirestoreException) {
                    if (e.code != FirebaseFirestoreException.Code.NOT_FOUND) throw e
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteMemory(memoryId: String): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/memories/$memoryId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("memories").document(memoryId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun addLesson(
        mistake: String,
        correction: String,
        category: LessonCategory,
        severity: LessonSeverity,
        source: LessonSource,
    ): Result<String> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/lessons"
        return try {
            val uid = requireUserId()
            val cleanMistake = mistake.trim().take(500)
            val cleanCorrection = correction.trim().take(600)
            require(cleanMistake.isNotEmpty() && cleanCorrection.isNotEmpty()) {
                "Both the mistake and the rule to follow are required."
            }
            val ref = userDoc(uid).collection("lessons").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "mistake" to cleanMistake,
                "correction" to cleanCorrection,
                "category" to category.name,
                "severity" to severity.name,
                "source" to source.name,
                "active" to true,
                "appliedCount" to 0L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateLesson(
        lessonId: String,
        mistake: String,
        correction: String,
        category: LessonCategory,
        severity: LessonSeverity,
        active: Boolean,
    ): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/lessons/$lessonId"
        return try {
            val uid = requireUserId()
            val cleanMistake = mistake.trim().take(500)
            val cleanCorrection = correction.trim().take(600)
            require(cleanMistake.isNotEmpty() && cleanCorrection.isNotEmpty()) {
                "Both the mistake and the rule to follow are required."
            }
            val ref = userDoc(uid).collection("lessons").document(lessonId)
            path = ref.path
            ref.update(
                mapOf(
                    "mistake" to cleanMistake,
                    "correction" to cleanCorrection,
                    "category" to category.name,
                    "severity" to severity.name,
                    "active" to active,
                    "updatedAt" to FieldValue.serverTimestamp(),
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun incrementLessonApplied(lessonIds: List<String>): Result<Unit> {
        if (lessonIds.isEmpty()) return Result.success(Unit)
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/lessons"
        return try {
            val uid = requireUserId()
            lessonIds.filter { it.isNotBlank() }.distinct().take(15).forEach { id ->
                val ref = userDoc(uid).collection("lessons").document(id)
                path = ref.path
                try {
                    ref.update(
                        mapOf(
                            "appliedCount" to FieldValue.increment(1L),
                            "updatedAt" to FieldValue.serverTimestamp(),
                        )
                    ).await()
                } catch (e: FirebaseFirestoreException) {
                    if (e.code != FirebaseFirestoreException.Code.NOT_FOUND) throw e
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteLesson(lessonId: String): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/lessons/$lessonId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("lessons").document(lessonId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun addMessage(
        role: ChatRole,
        content: String,
        capturedMemoryLabels: List<String> = emptyList(),
        capturedLessonLabels: List<String> = emptyList(),
    ): Result<String> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/messages"
        return try {
            val uid = requireUserId()
            val clean = content.trim().take(8000)
            require(clean.isNotEmpty()) { "Message cannot be empty." }
            val ref = userDoc(uid).collection("messages").document()
            path = ref.path
            val payload = mapOf(
                "userId" to uid,
                "role" to role.name,
                "content" to clean,
                "capturedMemoryLabels" to capturedMemoryLabels.take(10).map { it.take(240) },
                "capturedLessonLabels" to capturedLessonLabels.take(10).map { it.take(240) },
                "flaggedMistake" to false,
                "createdAt" to FieldValue.serverTimestamp(),
            )
            ref.set(payload).await()
            Result.success(ref.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun attachMessageInsights(
        messageId: String,
        memoryLabels: List<String>,
        lessonLabels: List<String>,
    ): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/messages/$messageId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("messages").document(messageId)
            path = ref.path
            ref.update(
                mapOf(
                    "capturedMemoryLabels" to memoryLabels.take(10).map { it.take(240) },
                    "capturedLessonLabels" to lessonLabels.take(10).map { it.take(240) },
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun markMessageFlagged(messageId: String, flagged: Boolean = true): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/messages/$messageId"
        return try {
            val uid = requireUserId()
            val ref = userDoc(uid).collection("messages").document(messageId)
            path = ref.path
            ref.update(mapOf("flaggedMistake" to flagged)).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun clearChatHistory(): Result<Unit> {
        var path = "users/${auth.currentUser?.uid ?: "unauthenticated"}/messages"
        return try {
            val uid = requireUserId()
            val col = userDoc(uid).collection("messages")
            path = col.path
            val snapshot = col.get().await()
            if (!snapshot.isEmpty) {
                snapshot.documents.chunked(400).forEach { chunk ->
                    val batch = db.batch()
                    chunk.forEach { batch.delete(it.reference) }
                    batch.commit().await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    companion object {
        fun findFirestoreException(error: Throwable): FirebaseFirestoreException? =
            generateSequence(error) { it.cause }
                .filterIsInstance<FirebaseFirestoreException>()
                .firstOrNull()
    }
}
