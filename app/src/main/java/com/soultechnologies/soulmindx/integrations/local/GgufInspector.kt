package com.soultechnologies.soulmindx.integrations.local

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.soultechnologies.soulmindx.core.AppLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID

private val Context.ggufDataStore by preferencesDataStore(name = "soulmindx_gguf_models")

@Serializable
data class LocalGgufModel(
    val id: String = UUID.randomUUID().toString(),
    val displayName: String,
    val uriString: String,
    val fileSizeBytes: Long,
    val ggufVersion: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val architecture: String = "unknown",
    val quantizationLabel: String = "Unknown",
    val contextLength: Int = 4096,
    val blockCount: Int = 0,
    val embeddingLength: Int = 0,
    val threads: Int = 4,
    val gpuLayers: Int = 0,
    val serverPort: Int = 8080,
    val sha256Hex: String = ""
) {
    fun estimatedRamMb(): Long {
        // Conservative estimate: file weight + ~22% overhead for KV cache & runtime buffers
        val baseMb = (fileSizeBytes / (1024L * 1024L)).coerceAtLeast(1L)
        return (baseMb * 1.22).toLong() + (contextLength / 1024L) * 48L
    }

    fun buildLlamaServerCommand(): String {
        val safeName = displayName.replace("\"", "")
        return "llama-server -m \"$safeName\" -c $contextLength -t $threads -ngl $gpuLayers --host 127.0.0.1 --port $serverPort"
    }
}

/**
 * Pure-Kotlin binary GGUF v1/v2/v3 header & metadata parser.
 * Uses Android SAF streams directly (zero broad storage permissions).
 */
object GgufInspector {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
    private const val MAX_STRING_BYTES = 16_384

    fun inspectStream(
        input: InputStream,
        displayName: String,
        uriString: String,
        fileSizeBytes: Long
    ): Result<LocalGgufModel> = runCatching {
        val dis = DataInputStream(BufferedInputStream(input, 65_536))
        val magic = readIntLE(dis)
        require(magic == GGUF_MAGIC) { "Not a valid GGUF file (bad magic header)." }
        val version = readIntLE(dis)
        require(version in 1..3) { "Unsupported GGUF version: $version" }

        val tensorCount = if (version == 1) readUInt32LE(dis) else readLongLE(dis)
        val kvCount = if (version == 1) readUInt32LE(dis) else readLongLE(dis)

        var arch = "unknown"
        var modelName = displayName
        var fileType = -1
        var ctxLen = 4096
        var blockCount = 0
        var embLen = 0

        val maxInspect = kvCount.coerceAtMost(96L).toInt()
        for (i in 0 until maxInspect) {
            val key = readGgufString(dis, version) ?: break
            val valueType = readIntLE(dis)
            when (valueType) {
                0, 1, 7 -> { // uint8, int8, bool
                    dis.readUnsignedByte()
                }
                2, 3 -> { // uint16, int16
                    skipFully(dis, 2)
                }
                4, 5 -> { // uint32, int32
                    val v = readIntLE(dis)
                    when {
                        key == "general.file_type" -> fileType = v
                        key.endsWith(".context_length") && v in 256..1_048_576 -> ctxLen = v
                        key.endsWith(".block_count") && v in 1..512 -> blockCount = v
                        key.endsWith(".embedding_length") && v in 64..65_536 -> embLen = v
                    }
                }
                6 -> skipFully(dis, 4) // float32
                8 -> { // string
                    val s = readGgufString(dis, version) ?: break
                    when (key) {
                        "general.architecture" -> arch = s
                        "general.name" -> if (s.isNotBlank()) modelName = s
                    }
                }
                9 -> { // array (stop early if massive tokenizer array)
                    val elemType = readIntLE(dis)
                    val len = if (version == 1) readUInt32LE(dis) else readLongLE(dis)
                    if (!skipArray(dis, elemType, len, version)) break
                }
                10, 11, 12 -> skipFully(dis, 8) // uint64, int64, float64
                else -> break
            }
        }

        LocalGgufModel(
            displayName = modelName.ifBlank { displayName },
            uriString = uriString,
            fileSizeBytes = fileSizeBytes,
            ggufVersion = version,
            tensorCount = tensorCount,
            kvCount = kvCount,
            architecture = arch,
            quantizationLabel = mapFileType(fileType),
            contextLength = ctxLen,
            blockCount = blockCount,
            embeddingLength = embLen
        )
    }

    private fun skipArray(dis: DataInputStream, elemType: Int, len: Long, version: Int): Boolean {
        if (len < 0 || len > 512_000L) return false
        val fixedSize = when (elemType) {
            0, 1, 7 -> 1L
            2, 3 -> 2L
            4, 5, 6 -> 4L
            10, 11, 12 -> 8L
            else -> -1L
        }
        if (fixedSize > 0) {
            val total = len * fixedSize
            if (total > 8_388_608L) return false
            skipFully(dis, total)
            return true
        }
        if (elemType == 8) {
            if (len > 4096L) return false
            for (j in 0 until len.toInt()) {
                readGgufString(dis, version) ?: return false
            }
            return true
        }
        return false
    }

    private fun readGgufString(dis: DataInputStream, version: Int): String? {
        val len = if (version == 1) readUInt32LE(dis) else readLongLE(dis)
        if (len < 0 || len > MAX_STRING_BYTES) return null
        val bytes = ByteArray(len.toInt())
        dis.readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun readIntLE(dis: DataInputStream): Int {
        val b = ByteArray(4)
        dis.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int
    }

    private fun readUInt32LE(dis: DataInputStream): Long =
        readIntLE(dis).toLong() and 0xFFFFFFFFL

    private fun readLongLE(dis: DataInputStream): Long {
        val b = ByteArray(8)
        dis.readFully(b)
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun skipFully(dis: DataInputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = dis.skip(remaining)
            if (skipped <= 0) {
                if (dis.read() == -1) error("Unexpected EOF while reading GGUF metadata")
                remaining--
            } else {
                remaining -= skipped
            }
        }
    }

    private fun mapFileType(ft: Int): String = when (ft) {
        0 -> "F32"
        1 -> "F16"
        2 -> "Q4_0"
        3 -> "Q4_1"
        7 -> "Q8_0"
        8 -> "Q5_0"
        9 -> "Q5_1"
        10 -> "Q2_K"
        11 -> "Q3_K_S"
        12 -> "Q3_K_M"
        13 -> "Q3_K_L"
        14 -> "Q4_K_S"
        15 -> "Q4_K_M"
        16 -> "Q5_K_S"
        17 -> "Q5_K_M"
        18 -> "Q6_K"
        19 -> "IQ2_XXS"
        20 -> "IQ2_XS"
        21 -> "IQ3_XXS"
        else -> if (ft >= 0) "Type $ft" else "Unknown"
    }
}

class LocalModelRepository(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val modelsKey = stringPreferencesKey("models_json")

    val models: StateFlow<List<LocalGgufModel>> = context.ggufDataStore.data
        .map { prefs ->
            val raw = prefs[modelsKey].orEmpty()
            if (raw.isBlank()) emptyList()
            else runCatching { json.decodeFromString<List<LocalGgufModel>>(raw) }.getOrDefault(emptyList())
        }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun availableDeviceRamMb(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem / (1024L * 1024L)
    }

    fun totalDeviceRamMb(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.totalMem / (1024L * 1024L)
    }

    suspend fun importFromUri(uri: Uri): Result<LocalGgufModel> = withContext(Dispatchers.IO) {
        runCatching {
            val (name, size) = queryDisplayNameAndSize(uri)
            val stream = context.contentResolver.openInputStream(uri)
                ?: error("Could not open selected file.")
            val inspected = stream.use {
                GgufInspector.inspectStream(it, name, uri.toString(), size).getOrThrow()
            }
            val updated = models.value.filterNot { it.uriString == inspected.uriString } + inspected
            persist(updated)
            inspected
        }.onFailure { err ->
            AppLogger.warn("LocalModelRepo", "Failed importing GGUF", err)
        }
    }

    suspend fun computeSha256(model: LocalGgufModel): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val uri = Uri.parse(model.uriString)
            val digest = MessageDigest.getInstance("SHA-256")
            val stream = context.contentResolver.openInputStream(uri)
                ?: error("File is no longer accessible. Re-import via picker.")
            stream.use { input ->
                val buf = ByteArray(65_536)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            val updated = models.value.map { if (it.id == model.id) it.copy(sha256Hex = hex) else it }
            persist(updated)
            hex
        }
    }

    suspend fun updateModelParams(model: LocalGgufModel) {
        val updated = models.value.map { if (it.id == model.id) model else it }
        persist(updated)
    }

    suspend fun deleteModel(id: String) {
        persist(models.value.filterNot { it.id == id })
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment ?: "model.gguf"
        var size = 0L
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
            }
        }
        return name to size
    }

    private suspend fun persist(list: List<LocalGgufModel>) {
        context.ggufDataStore.edit { prefs ->
            prefs[modelsKey] = json.encodeToString(list)
        }
    }
}
