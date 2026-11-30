package com.example.data.remote

import android.content.Context
import com.example.R
import com.example.data.model.BookItem
import com.example.data.model.CloudBookRecord
import com.example.data.model.CloudOpdsConnection
import com.example.data.model.CloudPluginConfig
import com.example.data.model.OpdsConnectionItem
import com.example.data.model.PluginItem
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

/**
 * Optional Firestore Cloud Sync repository.
 * Strictly uses the named database ID from R.string.firestore_database_id,
 * enforces owner isolation under /users/{uid}/..., omits null fields via filterValues,
 * never stores "id" in written maps, and NEVER accesses Firestore when unauthenticated.
 */
class CloudSyncRepository(dbProvider: () -> FirebaseFirestore) {

    constructor(db: FirebaseFirestore) : this({ db })

    constructor(context: Context) : this({
        val appContext = context.applicationContext
        FirebaseFirestore.getInstance(
            appContext.getString(R.string.firestore_database_id)
        )
    })

    private val db: FirebaseFirestore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { dbProvider() }
    private val auth by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { Firebase.auth }

    fun currentUserIdOrNull(): String? = auth.currentUser?.uid?.takeIf { it.isNotBlank() }

    private fun requireUserId(): String {
        return currentUserIdOrNull()
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun observeCloudBooks(uid: String): Flow<List<CloudBookRecord>> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$uid/books"
        emitAll(
            db.collection("users").document(uid).collection("books")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudBookRecord::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeCloudPlugins(uid: String): Flow<List<CloudPluginConfig>> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$uid/plugins"
        emitAll(
            db.collection("users").document(uid).collection("plugins")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudPluginConfig::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeCloudOpdsConnections(uid: String): Flow<List<CloudOpdsConnection>> = flow {
        if (uid.isBlank() || auth.currentUser?.uid != uid) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$uid/opdsConnections"
        emitAll(
            db.collection("users").document(uid).collection("opdsConnections")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        CloudOpdsConnection::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun upsertBook(book: BookItem): Result<Unit> {
        val uid = currentUserIdOrNull() ?: return Result.success(Unit)
        val safeId = sanitizeDocId(book.id)
        val docRef = db.collection("users").document(uid).collection("books").document(safeId)
        val path = docRef.path
        return try {
            val existing = docRef.get().await()
            val mutableFields = mutableMapOf<String, Any?>(
                "title" to book.title.trim().ifBlank { "Untitled" }.take(300),
                "authors" to book.authors.map { it.trim().take(150) }.filter { it.isNotEmpty() }.take(20),
                "series" to book.series.trim().take(200).ifBlank { null },
                "seriesIndex" to book.seriesIndex?.takeIf { it >= 0.0 },
                "isbn" to book.isbn.trim().take(40).ifBlank { null },
                "publisher" to book.publisher.trim().take(200).ifBlank { null },
                "language" to book.language.trim().take(20).ifBlank { null },
                "description" to book.description.trim().take(5000).ifBlank { null },
                "tags" to book.tags.map { it.trim().take(60) }.filter { it.isNotEmpty() }.take(30),
                "shelf" to book.shelf.trim().take(80).ifBlank { null },
                "rating" to book.rating.coerceIn(0, 5),
                "format" to book.format.trim().ifBlank { "EPUB" }.take(20),
                "coverUrl" to book.coverUrl?.trim()?.take(1000)?.ifBlank { null },
                "localFileHash" to book.localFileHash?.trim()?.take(128)?.ifBlank { null },
                "wordCount" to book.wordCount.coerceAtLeast(0),
                "chapterCount" to book.chapterCount.coerceAtLeast(0),
                "readingProgress" to book.readingProgress.coerceIn(0.0, 1.0),
                "lastEditedSummary" to book.lastEditedSummary?.trim()?.take(300)?.ifBlank { null },
                "opdsSourceUrl" to book.opdsSourceUrl?.trim()?.take(1000)?.ifBlank { null },
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (existing.exists()) {
                val updatePayload = mutableFields.filterValues { it != null }
                docRef.update(updatePayload).await()
            } else {
                val createPayload = (mutableFields + mapOf(
                    "userId" to uid,
                    "createdAt" to FieldValue.serverTimestamp()
                )).filterValues { it != null }
                docRef.set(createPayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteBook(bookId: String): Result<Unit> {
        val uid = currentUserIdOrNull() ?: return Result.success(Unit)
        val docRef = db.collection("users").document(uid).collection("books").document(sanitizeDocId(bookId))
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun upsertPlugin(plugin: PluginItem): Result<Unit> {
        val uid = currentUserIdOrNull() ?: return Result.success(Unit)
        val safeId = sanitizeDocId(plugin.id)
        val docRef = db.collection("users").document(uid).collection("plugins").document(safeId)
        return try {
            val existing = docRef.get().await()
            val mutableFields = mutableMapOf<String, Any?>(
                "name" to plugin.name.trim().ifBlank { "Plugin" }.take(120),
                "category" to plugin.category.name,
                "enabled" to plugin.enabled,
                "customRecipe" to plugin.customRecipe,
                "description" to plugin.description.trim().take(600),
                "recipeJson" to plugin.recipeJson?.take(20000)?.ifBlank { null },
                "settings" to plugin.settings.takeIf { it.isNotEmpty() },
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (existing.exists()) {
                docRef.update(mutableFields.filterValues { it != null }).await()
            } else {
                val createPayload = (mutableFields + mapOf(
                    "userId" to uid,
                    "pluginKey" to plugin.pluginKey.trim().take(80),
                    "createdAt" to FieldValue.serverTimestamp()
                )).filterValues { it != null }
                docRef.set(createPayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deletePlugin(pluginId: String): Result<Unit> {
        val uid = currentUserIdOrNull() ?: return Result.success(Unit)
        val docRef = db.collection("users").document(uid).collection("plugins").document(sanitizeDocId(pluginId))
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun upsertOpdsConnection(conn: OpdsConnectionItem): Result<Unit> {
        val uid = currentUserIdOrNull() ?: return Result.success(Unit)
        val safeId = sanitizeDocId(conn.id)
        val docRef = db.collection("users").document(uid).collection("opdsConnections").document(safeId)
        return try {
            val existing = docRef.get().await()
            val mutableFields = mutableMapOf<String, Any?>(
                "name" to conn.name.trim().ifBlank { "OPDS Server" }.take(120),
                "serverUrl" to conn.serverUrl.trim().take(1000),
                "requiresAuth" to conn.requiresAuth,
                "bookCountHint" to conn.bookCountHint.coerceAtLeast(0),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (existing.exists()) {
                docRef.update(mutableFields.filterValues { it != null }).await()
            } else {
                val createPayload = (mutableFields + mapOf(
                    "userId" to uid,
                    "createdAt" to FieldValue.serverTimestamp()
                )).filterValues { it != null }
                docRef.set(createPayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteOpdsConnection(connectionId: String): Result<Unit> {
        val uid = currentUserIdOrNull() ?: return Result.success(Unit)
        val docRef = db.collection("users").document(uid).collection("opdsConnections").document(sanitizeDocId(connectionId))
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    companion object {
        fun sanitizeDocId(raw: String): String {
            val cleaned = raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(120)
            return cleaned.ifBlank { "doc_${System.currentTimeMillis()}" }
        }
    }
}
