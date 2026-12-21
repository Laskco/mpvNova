package app.mpvnova.player

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.Locale
import java.util.UUID

private data class IncomingShader(
    val uri: Uri,
    val displayName: String,
    val normalizedName: String,
    val extension: String,
    val bytes: ByteArray?,
    val size: Long,
    val hash: String,
)

private data class ScanResult(
    val incoming: List<IncomingShader>,
    val inBatchDuplicates: Int,
    val failedNames: Set<String>,
    val errors: List<String>,
)

private data class SyncPlan(
    val keptIds: Set<String>,
    val renamedById: Map<String, String>,
    val updatesById: Map<String, IncomingShader>,
    val additions: List<IncomingShader>,
    val removedIds: Set<String>,
    val promotedEnabledIds: Set<String>,
    val skipped: Int,
)

internal data class ShaderSyncOutcome(
    val imported: Int,
    val updated: Int,
    val removed: Int,
    val skipped: Int,
    val errors: List<String>,
)

internal object UserShaderSync {
    fun sync(
        context: Context,
        uris: List<Uri>,
        standalone: Boolean,
        pruneMissing: Boolean,
    ): ShaderSyncOutcome {
        val knownExact = UserShaderManager.snapshotExactEntries(context, standalone)
        val scan = scanIncoming(context, uris, knownExact)
        return UserShaderManager.withLock {
            val existing = UserShaderManager.loadLocked(context)
            val root = UserShaderManager.directory(context)
            val hashBuffer = ByteArray(DEFAULT_BUFFER_SIZE)
            val existingHashes = existing.associate { it.id to UserShaderManager.shaderHash(root, it, hashBuffer) }
            val existingSizes = existing.associate { it.id to UserShaderManager.shaderSize(root, it) }
            val plan = buildPlan(
                existing = existing,
                existingHashes = existingHashes,
                scan = scan,
                standalone = standalone,
                pruneMissing = pruneMissing,
            )
            commitPlan(
                context = context,
                root = root,
                existing = existing,
                existingSizes = existingSizes,
                plan = plan,
                standalone = standalone,
                scanErrors = scan.errors,
            )
        }
    }

    private fun scanIncoming(
        context: Context,
        uris: List<Uri>,
        knownExact: Set<Pair<String, String>>,
    ): ScanResult {
        val seenHashes = HashSet<String>()
        val parsed = ArrayList<IncomingShader>(uris.size)
        val failedNames = HashSet<String>()
        val errors = ArrayList<String>()
        var inBatchDuplicates = 0

        uris.distinct().forEach { uri ->
            var resolvedNormalizedName: String? = null
            runCatching {
                val rawName = UserShaderManager.displayName(context, uri)
                    ?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.shader_unnamed)
                val truncatedName = rawName.take(UserShaderManager.MAX_DISPLAY_NAME_LENGTH)
                val normalizedName = truncatedName.lowercase(Locale.ROOT)
                resolvedNormalizedName = normalizedName
                val extension = rawName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (!UserShaderManager.isSupportedExtension(extension)) {
                    errors += context.getString(R.string.shader_import_unsupported, truncatedName)
                    return@runCatching
                }
                val bytes = UserShaderManager.readShader(context, uri)
                UserShaderManager.validateText(bytes, truncatedName)
                val hash = UserShaderManager.sha256(bytes)
                if (!seenHashes.add(hash)) {
                    inBatchDuplicates++
                    return@runCatching
                }
                // Release buffer immediately for files whose exact name and content are already stored.
                val retainedBytes = if ((normalizedName to hash) in knownExact) null else bytes
                parsed += IncomingShader(
                    uri = uri,
                    displayName = truncatedName,
                    normalizedName = normalizedName,
                    extension = extension,
                    bytes = retainedBytes,
                    size = bytes.size.toLong(),
                    hash = hash,
                )
            }.onFailure { error ->
                resolvedNormalizedName?.let(failedNames::add)
                errors += error.message ?: context.getString(R.string.shader_import_failed)
            }
        }
        return ScanResult(parsed, inBatchDuplicates, failedNames, errors)
    }

    private fun buildPlan(
        existing: List<UserShader>,
        existingHashes: Map<String, String?>,
        scan: ScanResult,
        standalone: Boolean,
        pruneMissing: Boolean,
    ): SyncPlan {
        val remainingIds = existing.filter { standalone || !it.standalone }.mapTo(LinkedHashSet()) { it.id }
        val keptIds = HashSet<String>()
        val renamedById = LinkedHashMap<String, String>()
        val updatesById = LinkedHashMap<String, IncomingShader>()
        val matchedByName = HashMap<String, String>()
        val unmatched = scan.incoming.toMutableList()
        var skipped = scan.inBatchDuplicates

        // Pass 1: exact hash + displayName match.
        unmatched.consumeMatches(existing, remainingIds, matchedByName, { s, e ->
            existingHashes[e.id] == s.hash && e.displayName.equals(s.displayName, ignoreCase = true)
        }) { _, match ->
            keptIds += match.id
            skipped++
        }

        // Pass 2: same displayName with updated content.
        unmatched.consumeMatches(existing, remainingIds, matchedByName, { s, e ->
            e.displayName.equals(s.displayName, ignoreCase = true)
        }) { shader, match ->
            if (existingHashes[match.id] == shader.hash) {
                keptIds += match.id
                skipped++
            } else {
                updatesById[match.id] = shader
            }
        }

        // Pass 3: exact hash match with a different displayName (rename on folder sync, duplicate on import).
        unmatched.consumeMatches(existing, remainingIds, matchedByName, { s, e ->
            existingHashes[e.id] == s.hash
        }) { shader, match ->
            keptIds += match.id
            if (!pruneMissing || match.displayName.equals(shader.displayName, ignoreCase = true)) {
                skipped++
            } else {
                renamedById[match.id] = shader.displayName
            }
        }

        val removedIds = if (pruneMissing) {
            existing.filter { entry ->
                entry.id in remainingIds && !entry.standalone &&
                    entry.displayName.lowercase(Locale.ROOT) !in scan.failedNames
            }.mapTo(HashSet()) { it.id }
        } else {
            emptySet()
        }
        val promotedEnabledIds = existing.mapNotNullTo(HashSet()) { entry ->
            if (entry.id in removedIds && entry.enabled) {
                matchedByName[entry.displayName.lowercase(Locale.ROOT)]
            } else {
                null
            }
        }
        return SyncPlan(keptIds, renamedById, updatesById, unmatched, removedIds, promotedEnabledIds, skipped)
    }

    private inline fun MutableList<IncomingShader>.consumeMatches(
        existing: List<UserShader>,
        remainingIds: MutableSet<String>,
        matchedByName: MutableMap<String, String>,
        crossinline predicate: (IncomingShader, UserShader) -> Boolean,
        crossinline onMatched: (IncomingShader, UserShader) -> Unit,
    ) {
        removeAll { shader ->
            val match = findCandidate(existing, remainingIds) { predicate(shader, it) } ?: return@removeAll false
            remainingIds.remove(match.id)
            matchedByName.putIfAbsent(shader.normalizedName, match.id)
            onMatched(shader, match)
            true
        }
    }

    private fun findCandidate(
        existing: List<UserShader>,
        remainingIds: Set<String>,
        predicate: (UserShader) -> Boolean,
    ): UserShader? {
        val candidates = existing.filter { it.id in remainingIds }
        return candidates.firstOrNull { it.enabled && predicate(it) } ?: candidates.firstOrNull(predicate)
    }

    @Suppress("LongParameterList")
    private fun commitPlan(
        context: Context,
        root: File,
        existing: List<UserShader>,
        existingSizes: Map<String, Long>,
        plan: SyncPlan,
        standalone: Boolean,
        scanErrors: List<String>,
    ): ShaderSyncOutcome {
        val errors = scanErrors.toMutableList()
        val writtenFiles = ArrayList<File>()
        val filesToDelete = ArrayList<File>()
        val resultEntries = ArrayList<UserShader>(existing.size + plan.additions.size)
        val state = CommitBudget(
            totalBytes = projectedBaseBytes(existing, existingSizes, plan),
        )

        var committed = false
        try {
            existing.forEach { entry ->
                applyExistingEntry(
                    context = context,
                    root = root,
                    entry = entry,
                    oldSize = existingSizes[entry.id] ?: 0L,
                    plan = plan,
                    state = state,
                    writtenFiles = writtenFiles,
                    filesToDelete = filesToDelete,
                    resultEntries = resultEntries,
                    errors = errors,
                )
            }
            plan.additions.forEach { addition ->
                applyAddition(
                    context = context,
                    root = root,
                    addition = addition,
                    standalone = standalone,
                    state = state,
                    writtenFiles = writtenFiles,
                    resultEntries = resultEntries,
                    errors = errors,
                )
            }
            UserShaderManager.saveLocked(context, resultEntries, sync = true)
            committed = true
        } finally {
            if (!committed) {
                writtenFiles.forEach { it.delete() }
            }
        }

        filesToDelete.forEach { it.delete() }
        return ShaderSyncOutcome(
            imported = state.imported,
            updated = state.updated,
            removed = plan.removedIds.size,
            skipped = plan.skipped,
            errors = errors.distinct(),
        )
    }

    private fun projectedBaseBytes(
        existing: List<UserShader>,
        existingSizes: Map<String, Long>,
        plan: SyncPlan,
    ): Long = existing
        .filterNot { it.id in plan.removedIds }
        .sumOf { entry ->
            val oldSize = existingSizes[entry.id] ?: 0L
            val update = plan.updatesById[entry.id]
            // Credit shrinking updates upfront so a paired grow + shrink fits within the budget.
            if (update != null && update.size < oldSize) update.size else oldSize
        }

    private data class CommitBudget(
        var totalBytes: Long,
        var imported: Int = 0,
        var updated: Int = 0,
    )

    @Suppress("LongParameterList")
    private fun applyExistingEntry(
        context: Context,
        root: File,
        entry: UserShader,
        oldSize: Long,
        plan: SyncPlan,
        state: CommitBudget,
        writtenFiles: MutableList<File>,
        filesToDelete: MutableList<File>,
        resultEntries: MutableList<UserShader>,
        errors: MutableList<String>,
    ) {
        if (entry.id in plan.removedIds) {
            filesToDelete += File(root, entry.fileName)
            return
        }
        val keepEnabled = entry.enabled || entry.id in plan.promotedEnabledIds
        val renamed = plan.renamedById[entry.id]
        val update = plan.updatesById[entry.id]
        if (update == null) {
            if (renamed != null) state.updated++
            resultEntries += entry.copy(
                displayName = renamed ?: entry.displayName,
                enabled = keepEnabled,
            )
            return
        }
        val creditedShrink = (oldSize - update.size).coerceAtLeast(0L)
        val bytes = update.bytes ?: runCatching {
            UserShaderManager.readShader(context, update.uri).also {
                UserShaderManager.validateText(it, update.displayName)
            }
        }.getOrElse { error ->
            state.totalBytes += creditedShrink
            errors += error.message ?: context.getString(R.string.shader_import_failed)
            resultEntries += entry.copy(enabled = keepEnabled)
            return
        }
        val actualSize = bytes.size.toLong()
        val deltaBytes = actualSize - minOf(oldSize, update.size)
        if (state.totalBytes + deltaBytes > UserShaderManager.MAX_TOTAL_SHADER_BYTES) {
            state.totalBytes += creditedShrink
            errors += context.getString(R.string.shader_import_total_too_large)
            resultEntries += entry.copy(enabled = keepEnabled)
            return
        }
        val newFileName = "${UUID.randomUUID()}.${update.extension}"
        val target = File(root, newFileName)
        UserShaderManager.writeAtomically(target, bytes)
        writtenFiles += target
        filesToDelete += File(root, entry.fileName)
        state.totalBytes += deltaBytes
        state.updated++
        resultEntries += entry.copy(
            displayName = update.displayName,
            fileName = newFileName,
            enabled = keepEnabled,
        )
    }

    @Suppress("LongParameterList")
    private fun applyAddition(
        context: Context,
        root: File,
        addition: IncomingShader,
        standalone: Boolean,
        state: CommitBudget,
        writtenFiles: MutableList<File>,
        resultEntries: MutableList<UserShader>,
        errors: MutableList<String>,
    ) {
        if (resultEntries.size >= UserShaderManager.MAX_SHADER_COUNT) {
            errors += context.getString(R.string.shader_import_limit_reached, UserShaderManager.MAX_SHADER_COUNT)
            return
        }
        val bytes = addition.bytes ?: runCatching {
            UserShaderManager.readShader(context, addition.uri).also {
                UserShaderManager.validateText(it, addition.displayName)
            }
        }.getOrElse { error ->
            errors += error.message ?: context.getString(R.string.shader_import_failed)
            return
        }
        val actualSize = bytes.size.toLong()
        if (state.totalBytes + actualSize > UserShaderManager.MAX_TOTAL_SHADER_BYTES) {
            errors += context.getString(R.string.shader_import_total_too_large)
            return
        }
        val id = UUID.randomUUID().toString()
        val fileName = "$id.${addition.extension}"
        val target = File(root, fileName)
        UserShaderManager.writeAtomically(target, bytes)
        writtenFiles += target
        state.totalBytes += actualSize
        state.imported++
        resultEntries += UserShader(
            id = id,
            displayName = addition.displayName,
            fileName = fileName,
            enabled = false,
            standalone = standalone,
        )
    }
}
