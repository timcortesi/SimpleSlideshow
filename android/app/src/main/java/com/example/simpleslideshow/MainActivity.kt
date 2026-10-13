package com.example.simpleslideshow

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.*
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

// ==========================================
// UTILITY FUNCTIONS
// ==========================================
private fun rotateBitmapIfNeeded(bitmap: Bitmap, orientation: Int): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f)
            matrix.postScale(-1f, 1f)
        }
        else -> return bitmap
    }
    return try {
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated != bitmap) {
            bitmap.recycle()
        }
        rotated
    } catch (_: Throwable) {
        bitmap
    }
}

private fun readFully(inputStream: InputStream, target: ByteArray): Int {
    var totalRead = 0
    while (totalRead < target.size) {
        val r = inputStream.read(target, totalRead, target.size - totalRead)
        if (r == -1) break
        totalRead += r
    }
    return totalRead
}

// ==========================================
// HARDWARE-BACKED ANDROID KEYSTORE MANAGER
// ==========================================
object KeyStoreManager {
    private const val KEY_ALIAS = "SimpleSlideshowVaultWrappingKey"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE
            )
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            keyGenerator.generateKey()
        }
        val entry = keyStore.getEntry(KEY_ALIAS, null) as KeyStore.SecretKeyEntry
        return entry.secretKey
    }

    fun wrap(data: ByteArray): ByteArray {
        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(data)

        return ByteBuffer.allocate(4 + iv.size + ciphertext.size)
            .putInt(iv.size)
            .put(iv)
            .put(ciphertext)
            .array()
    }

    fun unwrap(wrappedData: ByteArray): ByteArray {
        val secretKey = getOrCreateKey()
        val buffer = ByteBuffer.wrap(wrappedData)
        val ivSize = buffer.int
        val iv = ByteArray(ivSize)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    fun deleteKey() {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) {
                keyStore.deleteEntry(KEY_ALIAS)
            }
        } catch (_: Throwable) {}
    }
}

// ==========================================
// IN-MEMORY ENCRYPTED EXOPLAYER DATA SOURCE
// ==========================================
class EncryptedMediaDataSource(
    private val vaultManager: VaultManager
) : BaseDataSource(/* isNetwork = */ false) {

    class Factory(private val vaultManager: VaultManager) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            return EncryptedMediaDataSource(vaultManager)
        }
    }

    private var dataSpec: DataSpec? = null
    private var fileInputStream: RandomAccessFile? = null
    private var payloadStartOffset: Long = 0L
    private var totalUnencryptedSize: Long = 0L
    private var bytesReadPosition: Long = 0L

    private data class ChunkMeta(
        val plainStart: Long,
        val plainEnd: Long,
        val fileOffset: Long,
        val encLen: Int,
        val iv: ByteArray
    )
    private val chunks = mutableListOf<ChunkMeta>()

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        transferInitializing(dataSpec)

        val masterKey = vaultManager.getActiveMasterKey() ?: throw IOException("Vault locked")
        val uri = dataSpec.uri
        val filePath = uri.path ?: throw IOException("Invalid file path")
        val file = File(filePath)
        if (!file.exists()) throw IOException("File not found")

        val raf = RandomAccessFile(file, "r")
        this.fileInputStream = raf

        val headerIv = ByteArray(12)
        if (readFully(raf, headerIv) != 12) throw IOException("Invalid header IV")

        val lenBytes = ByteArray(4)
        if (readFully(raf, lenBytes) != 4) throw IOException("Invalid header len")
        val headerEncLen = ByteBuffer.wrap(lenBytes).int
        if (headerEncLen !in 16..4096) throw IOException("Invalid header enc length")

        val headerEncrypted = ByteArray(headerEncLen)
        if (readFully(raf, headerEncrypted) != headerEncLen) throw IOException("Invalid header payload")

        val headerCipher = Cipher.getInstance("AES/GCM/NoPadding")
        headerCipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, headerIv))
        val headerPlaintext = headerCipher.doFinal(headerEncrypted)

        if (headerPlaintext[0].toInt() != 0x03) throw IOException("Invalid header magic")

        payloadStartOffset = raf.channel.position()

        chunks.clear()
        var currentPlainOffset = 0L
        val fileLength = raf.length()

        val lenBuf = ByteArray(4)
        while (raf.channel.position() < fileLength) {
            val chunkFilePos = raf.channel.position()
            val rLen = readFully(raf, lenBuf)
            if (rLen < 4) break
            val chunkEncLen = ByteBuffer.wrap(lenBuf).int
            if (chunkEncLen <= 0 || chunkEncLen > 1024 * 1024 + 2048) break

            val chunkIv = ByteArray(12)
            if (readFully(raf, chunkIv) < 12) break

            val plainChunkSize = (chunkEncLen - 16).toLong()
            chunks.add(
                ChunkMeta(
                    plainStart = currentPlainOffset,
                    plainEnd = currentPlainOffset + plainChunkSize,
                    fileOffset = chunkFilePos,
                    encLen = chunkEncLen,
                    iv = chunkIv
                )
            )

            currentPlainOffset += plainChunkSize
            raf.seek(chunkFilePos + 4 + 12 + chunkEncLen)
        }

        totalUnencryptedSize = currentPlainOffset
        bytesReadPosition = dataSpec.position

        transferStarted(dataSpec)

        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else {
            totalUnencryptedSize - dataSpec.position
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesReadPosition >= totalUnencryptedSize) return C.RESULT_END_OF_INPUT

        val masterKey = vaultManager.getActiveMasterKey() ?: return C.RESULT_END_OF_INPUT
        val raf = fileInputStream ?: return C.RESULT_END_OF_INPUT

        val bytesToRead = minOf(length.toLong(), totalUnencryptedSize - bytesReadPosition).toInt()
        var totalWritten = 0

        while (totalWritten < bytesToRead) {
            val currentTargetPos = bytesReadPosition + totalWritten
            val chunk = chunks.firstOrNull { currentTargetPos >= it.plainStart && currentTargetPos < it.plainEnd }
                ?: break

            raf.seek(chunk.fileOffset + 4 + 12)
            val encChunk = ByteArray(chunk.encLen)
            val readEnc = readFully(raf, encChunk)
            if (readEnc != chunk.encLen) break

            val chunkCipher = Cipher.getInstance("AES/GCM/NoPadding")
            chunkCipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, chunk.iv))
            val plainChunk = chunkCipher.doFinal(encChunk)

            val sliceOffset = (currentTargetPos - chunk.plainStart).toInt()
            val availableInChunk = plainChunk.size - sliceOffset
            val copyLen = minOf(bytesToRead - totalWritten, availableInChunk)

            System.arraycopy(plainChunk, sliceOffset, buffer, offset + totalWritten, copyLen)
            plainChunk.fill(0) // Securely wipe decrypted buffer in RAM

            totalWritten += copyLen
        }

        if (totalWritten == 0) return C.RESULT_END_OF_INPUT

        bytesReadPosition += totalWritten
        bytesTransferred(totalWritten)
        return totalWritten
    }

    override fun getUri(): Uri? = dataSpec?.uri

    override fun close() {
        try {
            fileInputStream?.close()
        } catch (_: Throwable) {}
        fileInputStream = null
        chunks.clear()
        if (dataSpec != null) {
            transferEnded()
            dataSpec = null
        }
    }

    private fun readFully(raf: RandomAccessFile, target: ByteArray): Int {
        var totalRead = 0
        while (totalRead < target.size) {
            val r = raf.read(target, totalRead, target.size - totalRead)
            if (r == -1) break
            totalRead += r
        }
        return totalRead
    }
}

// ==========================================
// 1. DATA MODELS & ENUMS
// ==========================================
enum class MediaType { IMAGE, VIDEO, AUDIO }

data class VaultMediaItem(
    val id: String,
    val name: String,
    val type: MediaType,
    val folderPath: String = "",
    val file: File
)

enum class AppScreen { PIN_ENTRY, GALLERY, SLIDESHOW }

data class OperationProgressState(
    val isActive: Boolean = false,
    val title: String = "Processing...",
    val currentItemName: String = "",
    val processedCount: Int = 0,
    val totalCount: Int = 0,
    val isIndeterminate: Boolean = true,
    val isCancellable: Boolean = false,
    val errorMessage: String? = null
)

private data class FolderImportTask(
    val docId: String,
    val vaultFolderPath: String
)

// ==========================================
// 2. LIFO THUMBNAIL SCHEDULER
// ==========================================
class LIFOThumbnailScheduler(
    private val vaultManager: VaultManager,
    private val maxConcurrent: Int = 2
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val pendingStack = java.util.ArrayDeque<ThumbnailTask>()
    private var activeCount = 0

    private data class ThumbnailTask(
        val item: VaultMediaItem,
        val onResult: (Bitmap) -> Unit,
        var isCancelled: Boolean = false
    )

    @Synchronized
    fun requestThumbnail(item: VaultMediaItem, onResult: (Bitmap) -> Unit) {
        pendingStack.removeIf { it.item.id == item.id }
        val task = ThumbnailTask(item, onResult)
        pendingStack.addFirst(task)
        dispatchNext()
    }

    @Synchronized
    fun cancelRequest(itemId: String) {
        pendingStack.forEach {
            if (it.item.id == itemId) {
                it.isCancelled = true
            }
        }
        pendingStack.removeIf { it.item.id == itemId }
    }

    @Synchronized
    private fun dispatchNext() {
        while (activeCount < maxConcurrent && pendingStack.isNotEmpty()) {
            val task = pendingStack.removeFirst()
            if (task.isCancelled) continue

            activeCount++
            scope.launch {
                try {
                    if (!task.isCancelled) {
                        val bitmap = generateThumbnail(task.item)
                        if (bitmap != null && !task.isCancelled) {
                            withContext(Dispatchers.Main) {
                                if (!task.isCancelled) {
                                    task.onResult(bitmap)
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    synchronized(this@LIFOThumbnailScheduler) {
                        activeCount--
                        dispatchNext()
                    }
                }
            }
        }
    }

    private fun generateThumbnail(item: VaultMediaItem): Bitmap? {
        return vaultManager.loadEncryptedThumbnail(item.id)
    }
}

// ==========================================
// 3. SECURE VAULT & CRYPTO MANAGER
// ==========================================
class VaultManager(private val context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("vault_prefs", Context.MODE_PRIVATE)
    val vaultDir = File(context.filesDir, "simple_slideshow_vault").apply { if (!exists()) mkdirs() }
    val thumbDir = File(context.filesDir, "simple_slideshow_thumbs").apply { if (!exists()) mkdirs() }
    
    private var activeMasterKey: SecretKeySpec? = null

    fun getActiveMasterKey(): SecretKeySpec? = activeMasterKey

    val isPinSet: Boolean
        get() = prefs.contains("salt") && prefs.contains("enc_master_key")

    fun getRemainingLockoutSeconds(): Long {
        val lockoutUntil = prefs.getLong("lockout_until", 0L)
        val diff = lockoutUntil - System.currentTimeMillis()
        return if (diff > 0) diff / 1000 else 0
    }

    private fun registerFailedAttempt() {
        val attempts = prefs.getInt("failed_attempts", 0) + 1
        val editor = prefs.edit().putInt("failed_attempts", attempts)
        if (attempts >= 5) {
            val lockoutUntil = System.currentTimeMillis() + (30 * 1000L)
            editor.putLong("lockout_until", lockoutUntil)
        }
        editor.apply()
    }

    private fun resetFailedAttempts() {
        prefs.edit().remove("failed_attempts").remove("lockout_until").apply()
    }

    fun setupPin(passphrase: String): Boolean {
        if (passphrase.length < 8) return false
        return try {
            val salt = ByteArray(16).apply { SecureRandom().nextBytes(this) }
            val masterKeyBytes = ByteArray(32).apply { SecureRandom().nextBytes(this) }
            
            val pinKey = derivePinKey(passphrase, salt)
            val encMasterKeyWithPin = encryptAESGCM(masterKeyBytes, pinKey)

            // Double wrap using Hardware Android KeyStore
            val doubleEncryptedMasterKey = KeyStoreManager.wrap(encMasterKeyWithPin)

            prefs.edit()
                .putString("salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
                .putString("enc_master_key", android.util.Base64.encodeToString(doubleEncryptedMasterKey, android.util.Base64.NO_WRAP))
                .apply()

            activeMasterKey = SecretKeySpec(masterKeyBytes, "AES")
            resetFailedAttempts()
            cleanOrphanedCacheFiles()
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun unlockVault(passphrase: String): Boolean {
        if (getRemainingLockoutSeconds() > 0) return false
        if (passphrase.length < 8) return false

        return try {
            val saltStr = prefs.getString("salt", null) ?: return false
            val doubleEncStr = prefs.getString("enc_master_key", null) ?: return false

            val salt = android.util.Base64.decode(saltStr, android.util.Base64.NO_WRAP)
            val doubleEncryptedMasterKey = android.util.Base64.decode(doubleEncStr, android.util.Base64.NO_WRAP)

            // Unwrap with Hardware KeyStore
            val encMasterKeyWithPin = KeyStoreManager.unwrap(doubleEncryptedMasterKey)

            // Decrypt using PBKDF2 derived key
            val pinKey = derivePinKey(passphrase, salt)
            val masterKeyBytes = decryptAESGCM(encMasterKeyWithPin, pinKey)

            activeMasterKey = SecretKeySpec(masterKeyBytes, "AES")
            resetFailedAttempts()
            cleanOrphanedCacheFiles()
            true
        } catch (e: Exception) {
            registerFailedAttempt()
            false
        }
    }

    fun lockVault() {
        activeMasterKey = null
        cleanOrphanedCacheFiles()
    }

    fun wipeVaultPermanently() {
        vaultDir.listFiles()?.forEach { secureDelete(it) }
        thumbDir.listFiles()?.forEach { secureDelete(it) }
        cleanOrphanedCacheFiles()
        prefs.edit().clear().apply()
        KeyStoreManager.deleteKey()
        activeMasterKey = null
    }

    fun cleanOrphanedCacheFiles() {
        try {
            context.cacheDir.listFiles { _, name -> name.startsWith("dec_media_") }?.forEach {
                it.delete()
            }
        } catch (_: Throwable) {}
    }

    fun secureDelete(file: File) {
        if (!file.exists()) return
        try {
            val length = file.length()
            if (length > 0) {
                RandomAccessFile(file, "rws").use { raf ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = length
                    val random = SecureRandom()
                    while (remaining > 0) {
                        val toWrite = minOf(remaining, buffer.size.toLong()).toInt()
                        random.nextBytes(buffer)
                        raf.write(buffer, 0, toWrite)
                        remaining -= toWrite
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            file.delete()
        }
    }

    fun getCustomFolders(): Set<String> {
        val masterKey = activeMasterKey ?: return emptySet()
        val rawSet = prefs.getStringSet("enc_custom_folders", emptySet()) ?: emptySet()
        return rawSet.mapNotNull { encBase64 ->
            try {
                val encBytes = android.util.Base64.decode(encBase64, android.util.Base64.NO_WRAP)
                String(decryptAESGCM(encBytes, masterKey), Charsets.UTF_8)
            } catch (_: Throwable) {
                null
            }
        }.toSet()
    }

    fun addCustomFolder(folderPath: String) {
        val masterKey = activeMasterKey ?: return
        val currentDecrypted = getCustomFolders().toMutableSet()
        currentDecrypted.add(folderPath)

        val encryptedSet = currentDecrypted.map { path ->
            val encBytes = encryptAESGCM(path.toByteArray(Charsets.UTF_8), masterKey)
            android.util.Base64.encodeToString(encBytes, android.util.Base64.NO_WRAP)
        }.toSet()

        prefs.edit().putStringSet("enc_custom_folders", encryptedSet).apply()
    }

    fun removeCustomFolder(folderPath: String) {
        val masterKey = activeMasterKey ?: return
        val currentDecrypted = getCustomFolders().toMutableSet()
        currentDecrypted.removeAll { it == folderPath || it.startsWith("$folderPath/") }

        val encryptedSet = currentDecrypted.map { path ->
            val encBytes = encryptAESGCM(path.toByteArray(Charsets.UTF_8), masterKey)
            android.util.Base64.encodeToString(encBytes, android.util.Base64.NO_WRAP)
        }.toSet()

        prefs.edit().putStringSet("enc_custom_folders", encryptedSet).apply()
    }

    fun saveEncryptedThumbnail(id: String, bitmap: Bitmap) {
        val masterKey = activeMasterKey ?: return
        val thumbFile = File(thumbDir, "$id.thumb.enc")
        try {
            val baos = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            val thumbBytes = baos.toByteArray()

            val nameBytes = "thumb".toByteArray(Charsets.UTF_8)
            val folderBytes = "".toByteArray(Charsets.UTF_8)

            val headerBuffer = ByteBuffer.allocate(1 + 1 + 2 + nameBytes.size + 2 + folderBytes.size)
            headerBuffer.put(0x03.toByte())
            headerBuffer.put(MediaType.IMAGE.ordinal.toByte())
            headerBuffer.putShort(nameBytes.size.toShort())
            headerBuffer.put(nameBytes)
            headerBuffer.putShort(folderBytes.size.toShort())
            headerBuffer.put(folderBytes)
            val headerPlaintext = headerBuffer.array()

            val headerIv = ByteArray(12).apply { SecureRandom().nextBytes(this) }
            val headerCipher = Cipher.getInstance("AES/GCM/NoPadding")
            headerCipher.init(Cipher.ENCRYPT_MODE, masterKey, GCMParameterSpec(128, headerIv))
            val headerEncrypted = headerCipher.doFinal(headerPlaintext)

            FileOutputStream(thumbFile).use { fos ->
                fos.write(headerIv)
                val lenBuffer = ByteBuffer.allocate(4).putInt(headerEncrypted.size).array()
                fos.write(lenBuffer)
                fos.write(headerEncrypted)

                val chunkIv = ByteArray(12).apply { SecureRandom().nextBytes(this) }
                val chunkCipher = Cipher.getInstance("AES/GCM/NoPadding")
                chunkCipher.init(Cipher.ENCRYPT_MODE, masterKey, GCMParameterSpec(128, chunkIv))
                val encryptedChunk = chunkCipher.doFinal(thumbBytes)

                val chunkLenBytes = ByteBuffer.allocate(4).putInt(encryptedChunk.size).array()
                fos.write(chunkLenBytes)
                fos.write(chunkIv)
                fos.write(encryptedChunk)
            }
        } catch (e: Throwable) {
            Log.e("VaultManager", "Failed to save thumbnail for $id: ${e.localizedMessage}")
            secureDelete(thumbFile)
        }
    }

    fun loadEncryptedThumbnail(id: String): Bitmap? {
        val thumbFile = File(thumbDir, "$id.thumb.enc")
        if (!thumbFile.exists()) return null
        val bytes = decryptToByteArray(thumbFile) ?: return null
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } finally {
            bytes.fill(0)
        }
    }

    private fun generateAndSaveThumbnail(uri: Uri, id: String, type: MediaType) {
        try {
            when (type) {
                MediaType.VIDEO -> {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, uri)
                        val frame = retriever.getFrameAtTime(0)
                        if (frame != null) {
                            val maxDim = 300
                            val w = frame.width
                            val h = frame.height
                            if (w > 0 && h > 0) {
                                val scale = minOf(maxDim.toFloat() / w, maxDim.toFloat() / h, 1.0f)
                                val targetW = (w * scale).toInt().coerceAtLeast(1)
                                val targetH = (h * scale).toInt().coerceAtLeast(1)
                                val scaled = Bitmap.createScaledBitmap(frame, targetW, targetH, true)
                                saveEncryptedThumbnail(id, scaled)
                                if (scaled != frame) frame.recycle()
                                frame.recycle()
                            }
                        }
                    } catch (e: Throwable) {
                        Log.e("VaultManager", "Failed to generate video thumbnail for $id: ${e.localizedMessage}")
                    } finally {
                        try { retriever.release() } catch (_: Throwable) {}
                    }
                }
                MediaType.IMAGE -> {
                    try {
                        val inputStream = context.contentResolver.openInputStream(uri) ?: return
                        val bytes = inputStream.readBytes()
                        inputStream.close()

                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        val w = options.outWidth
                        val h = options.outHeight
                        if (w > 0 && h > 0) {
                            var sampleSize = 1
                            while (w / sampleSize > 300 || h / sampleSize > 300) {
                                sampleSize *= 2
                            }
                            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
                            if (decoded != null) {
                                val orientation = try {
                                    val exi = ExifInterface(ByteArrayInputStream(bytes))
                                    exi.getAttributeInt(
                                        ExifInterface.TAG_ORIENTATION,
                                        ExifInterface.ORIENTATION_NORMAL
                                    )
                                } catch (_: Throwable) {
                                    ExifInterface.ORIENTATION_NORMAL
                                }
                                val rotated = rotateBitmapIfNeeded(decoded, orientation)
                                saveEncryptedThumbnail(id, rotated)
                                if (rotated != decoded) decoded.recycle()
                                rotated.recycle()
                            }
                        }
                    } catch (e: Throwable) {
                        Log.e("VaultManager", "Failed to generate image thumbnail for $id: ${e.localizedMessage}")
                    }
                }
                MediaType.AUDIO -> {}
            }
        } catch (e: Throwable) {
            Log.e("VaultManager", "Error generating thumbnail for $id: ${e.localizedMessage}")
        }
    }

    fun importAndEncryptInputStream(inputStream: InputStream, name: String, type: MediaType, folderPath: String = ""): VaultMediaItem? {
        val masterKey = activeMasterKey ?: return null
        val id = UUID.randomUUID().toString()
        val encFile = File(vaultDir, "$id.enc")

        return try {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val folderBytes = folderPath.toByteArray(Charsets.UTF_8)

            val headerBuffer = ByteBuffer.allocate(1 + 1 + 2 + nameBytes.size + 2 + folderBytes.size)
            headerBuffer.put(0x03.toByte())
            headerBuffer.put(type.ordinal.toByte())
            headerBuffer.putShort(nameBytes.size.toShort())
            headerBuffer.put(nameBytes)
            headerBuffer.putShort(folderBytes.size.toShort())
            headerBuffer.put(folderBytes)
            val headerPlaintext = headerBuffer.array()

            val headerIv = ByteArray(12).apply { SecureRandom().nextBytes(this) }
            val headerCipher = Cipher.getInstance("AES/GCM/NoPadding")
            headerCipher.init(Cipher.ENCRYPT_MODE, masterKey, GCMParameterSpec(128, headerIv))
            val headerEncrypted = headerCipher.doFinal(headerPlaintext)

            FileOutputStream(encFile).use { fos ->
                fos.write(headerIv)
                val lenBuffer = ByteBuffer.allocate(4).putInt(headerEncrypted.size).array()
                fos.write(lenBuffer)
                fos.write(headerEncrypted)

                val chunkSize = 1024 * 1024 // 1 MB per chunk
                val buffer = ByteArray(chunkSize)
                var bytesRead: Int
                val random = SecureRandom()

                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    val chunkIv = ByteArray(12).apply { random.nextBytes(this) }
                    val chunkCipher = Cipher.getInstance("AES/GCM/NoPadding")
                    chunkCipher.init(Cipher.ENCRYPT_MODE, masterKey, GCMParameterSpec(128, chunkIv))
                    val encryptedChunk = chunkCipher.doFinal(buffer, 0, bytesRead)

                    val chunkLenBytes = ByteBuffer.allocate(4).putInt(encryptedChunk.size).array()
                    fos.write(chunkLenBytes)
                    fos.write(chunkIv)
                    fos.write(encryptedChunk)
                }
                inputStream.close()
            }

            VaultMediaItem(id = id, name = name, type = type, folderPath = folderPath, file = encFile)
        } catch (e: CancellationException) {
            secureDelete(encFile)
            secureDelete(File(thumbDir, "$id.thumb.enc"))
            throw e
        } catch (e: Throwable) {
            Log.e("VaultManager", "Failed to import file $name: ${e.localizedMessage}", e)
            secureDelete(encFile)
            secureDelete(File(thumbDir, "$id.thumb.enc"))
            null
        }
    }

    fun importAndEncryptFile(uri: Uri, name: String, type: MediaType, folderPath: String = ""): VaultMediaItem? {
        val inputStream = context.contentResolver.openInputStream(uri) ?: return null
        val item = importAndEncryptInputStream(inputStream, name, type, folderPath)
        if (item != null) {
            generateAndSaveThumbnail(uri, item.id, type)
        }
        return item
    }

    fun importAndEncryptByteArray(data: ByteArray, name: String, type: MediaType, folderPath: String = ""): VaultMediaItem? {
        val bais = ByteArrayInputStream(data)
        return importAndEncryptInputStream(bais, name, type, folderPath)
    }

    fun updateItemFolder(item: VaultMediaItem, newFolderPath: String): Boolean {
        val decBytes = decryptToByteArray(item.file) ?: return false
        val newItem = try {
            importAndEncryptByteArray(decBytes, item.name, item.type, newFolderPath)
        } finally {
            decBytes.fill(0)
        }
        if (newItem != null) {
            secureDelete(item.file)
            secureDelete(File(thumbDir, "${item.id}.thumb.enc"))
            return true
        }
        return false
    }

    fun readItemHeader(file: File): VaultMediaItem? {
        val masterKey = activeMasterKey ?: return null
        return try {
            FileInputStream(file).use { fis ->
                val headerIv = ByteArray(12)
                if (readFully(fis, headerIv) != 12) return null

                val lenBytes = ByteArray(4)
                if (readFully(fis, lenBytes) != 4) return null

                val headerEncLen = ByteBuffer.wrap(lenBytes).int
                if (headerEncLen !in 16..4096) return null

                val headerEncrypted = ByteArray(headerEncLen)
                if (readFully(fis, headerEncrypted) != headerEncLen) return null

                val headerCipher = Cipher.getInstance("AES/GCM/NoPadding")
                headerCipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, headerIv))
                val headerPlaintext = headerCipher.doFinal(headerEncrypted)

                parseHeaderPlaintext(headerPlaintext, file)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseHeaderPlaintext(headerBytes: ByteArray, file: File): VaultMediaItem? {
        return try {
            val byteBuffer = ByteBuffer.wrap(headerBytes)
            if (byteBuffer.remaining() < 2) return null

            val magic = byteBuffer.get().toInt()
            if (magic != 0x03) return null

            val typeOrdinal = byteBuffer.get().toInt()
            val type = MediaType.values().getOrNull(typeOrdinal) ?: MediaType.IMAGE

            if (byteBuffer.remaining() < 2) return null
            val nameLength = byteBuffer.short.toInt()
            if (byteBuffer.remaining() < nameLength) return null
            val nameBytes = ByteArray(nameLength)
            byteBuffer.get(nameBytes)
            val name = String(nameBytes, Charsets.UTF_8)

            var folderPath = ""
            if (byteBuffer.remaining() >= 2) {
                val folderLength = byteBuffer.short.toInt()
                if (folderLength > 0 && byteBuffer.remaining() >= folderLength) {
                    val folderBytes = ByteArray(folderLength)
                    byteBuffer.get(folderBytes)
                    folderPath = String(folderBytes, Charsets.UTF_8)
                }
            }

            VaultMediaItem(
                id = file.nameWithoutExtension,
                name = name,
                type = type,
                folderPath = folderPath,
                file = file
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun decryptPayload(
        fis: InputStream,
        os: OutputStream,
        masterKey: SecretKeySpec
    ) {
        val maxChunkSize = 1024 * 1024
        val lenBuf = ByteArray(4)
        val chunkIv = ByteArray(12)

        while (true) {
            val rLen = readFully(fis, lenBuf)
            if (rLen == 0) break
            if (rLen < 4) throw IOException("Truncated chunk length header")

            val chunkEncLen = ByteBuffer.wrap(lenBuf).int
            if (chunkEncLen <= 0 || chunkEncLen > maxChunkSize + 2048) {
                throw IOException("Invalid chunk size: $chunkEncLen")
            }

            if (readFully(fis, chunkIv) != 12) {
                throw IOException("Truncated chunk IV")
            }

            val encChunk = ByteArray(chunkEncLen)
            if (readFully(fis, encChunk) != chunkEncLen) {
                throw IOException("Truncated chunk ciphertext")
            }

            val chunkCipher = Cipher.getInstance("AES/GCM/NoPadding")
            chunkCipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, chunkIv))
            val plainChunk = chunkCipher.doFinal(encChunk)
            try {
                os.write(plainChunk)
            } finally {
                plainChunk.fill(0)
            }
        }
    }

    fun decryptToByteArray(file: File): ByteArray? {
        val masterKey = activeMasterKey ?: return null
        return try {
            FileInputStream(file).use { fis ->
                val headerIv = ByteArray(12)
                if (readFully(fis, headerIv) != 12) return null

                val lenBytes = ByteArray(4)
                if (readFully(fis, lenBytes) != 4) return null

                val headerEncLen = ByteBuffer.wrap(lenBytes).int
                if (headerEncLen !in 16..4096) return null

                val headerEncrypted = ByteArray(headerEncLen)
                if (readFully(fis, headerEncrypted) != headerEncLen) return null

                val headerCipher = Cipher.getInstance("AES/GCM/NoPadding")
                headerCipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, headerIv))
                val headerPlaintext = headerCipher.doFinal(headerEncrypted)

                val magic = headerPlaintext[0].toInt()
                if (magic != 0x03) return null

                val baos = ByteArrayOutputStream()
                decryptPayload(fis, baos, masterKey)
                baos.toByteArray()
            }
        } catch (e: Throwable) {
            Log.e("VaultManager", "Error decrypting byte array: ${e.localizedMessage}", e)
            null
        }
    }

    fun getVaultFiles(): List<File> = vaultDir.listFiles()?.filter { it.extension == "enc" } ?: emptyList()

    fun deleteMediaItem(item: VaultMediaItem) {
        secureDelete(item.file)
        secureDelete(File(thumbDir, "${item.id}.thumb.enc"))
    }

    private fun derivePinKey(pin: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(pin.toCharArray(), salt, 200000, 256)
        val keyBytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }

    private fun encryptAESGCM(data: ByteArray, key: SecretKeySpec): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = ByteArray(12).apply { SecureRandom().nextBytes(this) }
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(data)
        return iv + ciphertext
    }

    private fun decryptAESGCM(encryptedData: ByteArray, key: SecretKeySpec): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = encryptedData.copyOfRange(0, 12)
        val ciphertext = encryptedData.copyOfRange(12, encryptedData.size)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }
}

// ==========================================
// 4. APP VIEWMODEL
// ==========================================
class VaultViewModel(private val context: Context) : ViewModel() {
    val vaultManager = VaultManager(context)
    private val thumbnailScheduler = LIFOThumbnailScheduler(vaultManager)

    var isPickerActive: Boolean = false

    private val _currentScreen = MutableStateFlow(AppScreen.PIN_ENTRY)
    val currentScreen: StateFlow<AppScreen> = _currentScreen.asStateFlow()

    private val _items = MutableStateFlow<List<VaultMediaItem>>(emptyList())
    val items: StateFlow<List<VaultMediaItem>> = _items.asStateFlow()

    private val _customFolders = MutableStateFlow<Set<String>>(emptySet())
    val customFolders: StateFlow<Set<String>> = _customFolders.asStateFlow()

    private val _currentFolderPath = MutableStateFlow("")
    val currentFolderPath: StateFlow<String> = _currentFolderPath.asStateFlow()

    private val _selectedIndex = MutableStateFlow(0)
    val selectedIndex: StateFlow<Int> = _selectedIndex.asStateFlow()

    private val _isManualTransition = MutableStateFlow(false)
    val isManualTransition: StateFlow<Boolean> = _isManualTransition.asStateFlow()

    private val _isHorizontalTransition = MutableStateFlow(false)
    val isHorizontalTransition: StateFlow<Boolean> = _isHorizontalTransition.asStateFlow()

    private val _slideDirectionForward = MutableStateFlow(true)
    val slideDirectionForward: StateFlow<Boolean> = _slideDirectionForward.asStateFlow()

    private val _isSlideshowActive = MutableStateFlow(false)
    val isSlideshowActive: StateFlow<Boolean> = _isSlideshowActive.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    private val _delaySeconds = MutableStateFlow(5)
    val delaySeconds: StateFlow<Int> = _delaySeconds.asStateFlow()

    private val _isRandomEnabled = MutableStateFlow(false)
    val isRandomEnabled: StateFlow<Boolean> = _isRandomEnabled.asStateFlow()

    private val _isZoomed = MutableStateFlow(false)
    val isZoomed: StateFlow<Boolean> = _isZoomed.asStateFlow()

    private val _isDarkMode = MutableStateFlow(true)
    val isDarkMode: StateFlow<Boolean> = _isDarkMode.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _operationProgressState = MutableStateFlow(OperationProgressState())
    val operationProgressState: StateFlow<OperationProgressState> = _operationProgressState.asStateFlow()

    private val _failedImports = MutableStateFlow<List<String>>(emptyList())
    val failedImports: StateFlow<List<String>> = _failedImports.asStateFlow()

    private val _thumbnailCache = mutableStateMapOf<String, Bitmap>()
    val thumbnailCache: Map<String, Bitmap> get() = _thumbnailCache

    private val pendingSharedUris = mutableListOf<Uri>()
    private var slideshowJob: Job? = null
    private var activeTaskJob: Job? = null

    val currentFolderItems: List<VaultMediaItem>
        get() = _items.value.filter { it.folderPath == _currentFolderPath.value }

    val subfoldersInCurrentPath: List<String>
        get() {
            val path = _currentFolderPath.value
            val prefix = if (path.isEmpty()) "" else "$path/"
            val result = mutableSetOf<String>()

            for (folder in _customFolders.value) {
                if (folder.startsWith(prefix) && folder != path) {
                    val relative = folder.removePrefix(prefix)
                    val segment = relative.split("/").firstOrNull()
                    if (!segment.isNullOrEmpty()) result.add(segment)
                }
            }

            for (item in _items.value) {
                if (item.folderPath.startsWith(prefix) && item.folderPath != path) {
                    val relative = item.folderPath.removePrefix(prefix)
                    val segment = relative.split("/").firstOrNull()
                    if (!segment.isNullOrEmpty()) result.add(segment)
                }
            }

            return result.sorted()
        }

    val allAvailableFolderPaths: List<Pair<String, String>>
        get() {
            val result = mutableSetOf<String>()
            result.add("")
            result.addAll(_customFolders.value)
            for (item in _items.value) {
                if (item.folderPath.isNotEmpty()) result.add(item.folderPath)
            }
            return result.sorted().map { path ->
                val display = if (path.isEmpty()) "Root Folder" else path
                Pair(path, display)
            }
        }

    val selectedItem: VaultMediaItem?
        get() = currentFolderItems.getOrNull(_selectedIndex.value)

    fun dismissFailedImportsDialog() {
        _failedImports.value = emptyList()
    }

    fun requestThumbnail(item: VaultMediaItem) {
        if (_thumbnailCache.containsKey(item.id)) return
        thumbnailScheduler.requestThumbnail(item) { bitmap ->
            _thumbnailCache[item.id] = bitmap
        }
    }

    fun cancelThumbnailRequest(itemId: String) {
        thumbnailScheduler.cancelRequest(itemId)
    }

    fun unlockOrSetupPin(context: Context, passphrase: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        val remaining = vaultManager.getRemainingLockoutSeconds()
        if (remaining > 0) {
            onError("Security lockout active. Retry in $remaining sec.")
            return
        }

        if (passphrase.length < 8) {
            onError("PIN must be at least 8 digits long.")
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val success = if (vaultManager.isPinSet) {
                vaultManager.unlockVault(passphrase)
            } else {
                vaultManager.setupPin(passphrase)
            }

            withContext(Dispatchers.Main) {
                if (success) {
                    _currentScreen.value = AppScreen.GALLERY
                    loadVaultItems()
                    processPendingSharedUris(context)
                    onSuccess()
                } else {
                    val currentLockout = vaultManager.getRemainingLockoutSeconds()
                    if (currentLockout > 0) {
                        onError("Too many failed attempts. Locked for $currentLockout sec.")
                    } else {
                        onError("Invalid passphrase. Access denied.")
                    }
                }
            }
        }
    }

    fun wipeVault() {
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch(Dispatchers.IO) {
            _operationProgressState.value = OperationProgressState(
                isActive = true,
                title = "Wiping Vault",
                currentItemName = "Preparing wipe operation...",
                processedCount = 0,
                totalCount = 0,
                isIndeterminate = true,
                isCancellable = false
            )
            try {
                val files = vaultManager.getVaultFiles()
                val totalFiles = files.size
                var processed = 0

                _operationProgressState.value = OperationProgressState(
                    isActive = true,
                    title = "Wiping Vault Data",
                    currentItemName = if (totalFiles == 0) "Cleaning metadata..." else "Securely erasing media files...",
                    processedCount = 0,
                    totalCount = totalFiles,
                    isIndeterminate = totalFiles == 0,
                    isCancellable = false
                )

                for (file in files) {
                    currentCoroutineContext().ensureActive()
                    _operationProgressState.value = OperationProgressState(
                        isActive = true,
                        title = "Wiping Vault Data",
                        currentItemName = "Overwriting ${file.name}",
                        processedCount = processed,
                        totalCount = totalFiles,
                        isIndeterminate = false,
                        isCancellable = false
                    )
                    vaultManager.secureDelete(file)
                    processed++
                }

                _operationProgressState.value = OperationProgressState(
                    isActive = true,
                    title = "Wiping Vault Data",
                    currentItemName = "Cleaning cache and preferences...",
                    processedCount = processed,
                    totalCount = totalFiles,
                    isIndeterminate = true,
                    isCancellable = false
                )

                vaultManager.wipeVaultPermanently()

                withContext(Dispatchers.Main) {
                    _items.value = emptyList()
                    _customFolders.value = emptySet()
                    _currentFolderPath.value = ""
                    _thumbnailCache.values.forEach { if (!it.isRecycled) it.recycle() }
                    _thumbnailCache.clear()
                    _operationProgressState.value = OperationProgressState(isActive = false)
                    _currentScreen.value = AppScreen.PIN_ENTRY
                }
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                _operationProgressState.value = OperationProgressState(
                    isActive = true,
                    title = "Wipe Failed",
                    errorMessage = e.localizedMessage ?: "Failed to wipe vault data cleanly."
                )
            }
        }
    }

    fun dismissOperationError() {
        _operationProgressState.value = OperationProgressState(isActive = false)
        loadVaultItems()
    }

    fun lockVault() {
        vaultManager.lockVault()
        _thumbnailCache.values.forEach { try { if (!it.isRecycled) it.recycle() } catch (_: Throwable) {} }
        _thumbnailCache.clear()
        _currentScreen.value = AppScreen.PIN_ENTRY
    }

    fun refreshVault() {
        viewModelScope.launch(Dispatchers.IO) {
            _isRefreshing.value = true
            try {
                val folders = vaultManager.getCustomFolders()
                val files = vaultManager.getVaultFiles()
                val itemList = mutableListOf<VaultMediaItem>()

                for (file in files) {
                    val item = vaultManager.readItemHeader(file)
                    if (item != null) {
                        itemList.add(item)
                    }
                }
                withContext(Dispatchers.Main) {
                    _customFolders.value = folders
                    _items.value = itemList
                }
            } catch (_: Throwable) {
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun loadVaultItems() {
        viewModelScope.launch(Dispatchers.IO) {
            val folders = vaultManager.getCustomFolders()
            val files = vaultManager.getVaultFiles()
            val itemList = mutableListOf<VaultMediaItem>()

            for (file in files) {
                val item = vaultManager.readItemHeader(file)
                if (item != null) {
                    itemList.add(item)
                }
            }
            withContext(Dispatchers.Main) {
                _customFolders.value = folders
                _items.value = itemList
            }
        }
    }

    fun createFolder(folderName: String) {
        val cleanName = folderName.trim().replace("/", "_")
        if (cleanName.isEmpty()) return
        val newPath = if (_currentFolderPath.value.isEmpty()) cleanName else "${_currentFolderPath.value}/$cleanName"
        vaultManager.addCustomFolder(newPath)
        _customFolders.value = vaultManager.getCustomFolders()
    }

    fun navigateToFolder(subfolderName: String) {
        val newPath = if (_currentFolderPath.value.isEmpty()) subfolderName else "${_currentFolderPath.value}/$subfolderName"
        _currentFolderPath.value = newPath
        _selectedIndex.value = 0
    }

    fun navigateUpFolder() {
        val current = _currentFolderPath.value
        if (current.isEmpty()) return
        val parent = current.substringBeforeLast("/", "")
        _currentFolderPath.value = parent
        _selectedIndex.value = 0
    }

    fun deleteFolder(subfolderName: String) {
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch(Dispatchers.IO) {
            val folderPathToDelete = if (_currentFolderPath.value.isEmpty()) subfolderName else "${_currentFolderPath.value}/$subfolderName"
            
            _operationProgressState.value = OperationProgressState(
                isActive = true,
                title = "Deleting Folder",
                currentItemName = "Scanning files in '$subfolderName'...",
                processedCount = 0,
                totalCount = 0,
                isIndeterminate = true,
                isCancellable = false
            )

            try {
                val itemsToDelete = _items.value.filter {
                    it.folderPath == folderPathToDelete || it.folderPath.startsWith("$folderPathToDelete/")
                }

                val total = itemsToDelete.size
                var count = 0

                for (item in itemsToDelete) {
                    currentCoroutineContext().ensureActive()
                    _operationProgressState.value = OperationProgressState(
                        isActive = true,
                        title = "Deleting Folder '$subfolderName'",
                        currentItemName = item.name,
                        processedCount = count,
                        totalCount = total,
                        isIndeterminate = false,
                        isCancellable = false
                    )

                    vaultManager.deleteMediaItem(item)
                    _thumbnailCache.remove(item.id)?.let { if (!it.isRecycled) it.recycle() }
                    count++
                }

                vaultManager.removeCustomFolder(folderPathToDelete)
                loadVaultItems()

                _operationProgressState.value = OperationProgressState(isActive = false)
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                _operationProgressState.value = OperationProgressState(
                    isActive = true,
                    title = "Deletion Error",
                    errorMessage = e.localizedMessage ?: "An error occurred while deleting folder '$subfolderName'."
                )
            }
        }
    }

    fun moveItemToFolder(item: VaultMediaItem, targetFolderPath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (vaultManager.updateItemFolder(item, targetFolderPath)) {
                loadVaultItems()
            }
        }
    }

    private fun getDirectoryNameFromTreeUri(context: Context, treeUri: Uri): String {
        var name = "Imported_Folder"
        try {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (index != -1) {
                        val displayName = cursor.getString(index)
                        if (!displayName.isNullOrBlank()) {
                            name = displayName
                        }
                    }
                }
            }
        } catch (_: Throwable) {}
        return name
    }

    fun importDirectory(context: Context, treeUri: Uri) {
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch(Dispatchers.IO) {
            _operationProgressState.value = OperationProgressState(
                isActive = true,
                title = "Importing Folder",
                currentItemName = "Scanning folder structure...",
                processedCount = 0,
                totalCount = 0,
                isIndeterminate = true,
                isCancellable = true
            )
            val failedList = mutableListOf<String>()
            try {
                try {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                    context.contentResolver.takePersistableUriPermission(treeUri, flags)
                } catch (_: Throwable) {}

                val rootDirName = getDirectoryNameFromTreeUri(context, treeUri)
                val currentPath = _currentFolderPath.value
                val rootVaultFolderPath = if (currentPath.isEmpty()) rootDirName else "$currentPath/$rootDirName"
                vaultManager.addCustomFolder(rootVaultFolderPath)

                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                var count = 0

                traverseAndImportDirectoryIterative(
                    context = context,
                    treeUri = treeUri,
                    initialDocId = rootDocId,
                    initialVaultFolderPath = rootVaultFolderPath,
                    onItemImported = { name ->
                        count++
                        _operationProgressState.value = OperationProgressState(
                            isActive = true,
                            title = "Importing '$rootDirName'",
                            currentItemName = name,
                            processedCount = count,
                            totalCount = 0,
                            isIndeterminate = true,
                            isCancellable = true
                        )
                    },
                    onItemFailed = { name ->
                        failedList.add(name)
                    }
                )

                loadVaultItems()
                withContext(Dispatchers.Main) {
                    if (failedList.isNotEmpty()) {
                        _failedImports.value = failedList
                    }
                    Toast.makeText(context, "Imported $count item(s) from '$rootDirName'", Toast.LENGTH_SHORT).show()
                }
                _operationProgressState.value = OperationProgressState(isActive = false)
            } catch (e: CancellationException) {
                loadVaultItems()
                withContext(Dispatchers.Main) {
                    if (failedList.isNotEmpty()) {
                        _failedImports.value = failedList
                    }
                    Toast.makeText(context, "Import cancelled", Toast.LENGTH_SHORT).show()
                }
                _operationProgressState.value = OperationProgressState(isActive = false)
            } catch (e: Throwable) {
                loadVaultItems()
                withContext(Dispatchers.Main) {
                    if (failedList.isNotEmpty()) {
                        _failedImports.value = failedList
                    }
                }
                _operationProgressState.value = OperationProgressState(
                    isActive = true,
                    title = "Import Error",
                    errorMessage = e.localizedMessage ?: "Failed to import directory structure."
                )
            }
        }
    }

    private suspend fun traverseAndImportDirectoryIterative(
        context: Context,
        treeUri: Uri,
        initialDocId: String,
        initialVaultFolderPath: String,
        onItemImported: suspend (String) -> Unit,
        onItemFailed: suspend (String) -> Unit
    ) {
        val queue = ArrayDeque<FolderImportTask>()
        queue.add(FolderImportTask(initialDocId, initialVaultFolderPath))

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )

        while (queue.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val task = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, task.docId)

            try {
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                    val idColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeColumn = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)

                    if (idColumn != -1 && nameColumn != -1 && mimeColumn != -1) {
                        while (c.moveToNext()) {
                            currentCoroutineContext().ensureActive()
                            val docId = c.getString(idColumn) ?: continue
                            val name = c.getString(nameColumn) ?: "File_${System.currentTimeMillis()}"
                            val mimeType = c.getString(mimeColumn) ?: ""

                            if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                                val subVaultFolderPath = "${task.vaultFolderPath}/$name"
                                vaultManager.addCustomFolder(subVaultFolderPath)
                                queue.add(FolderImportTask(docId, subVaultFolderPath))
                            } else {
                                val type = when {
                                    mimeType.startsWith("image/") -> MediaType.IMAGE
                                    mimeType.startsWith("video/") -> MediaType.VIDEO
                                    mimeType.startsWith("audio/") -> MediaType.AUDIO
                                    else -> getMediaTypeFromFileName(name)
                                }
                                if (type != null) {
                                    val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                    try {
                                        val item = vaultManager.importAndEncryptFile(fileUri, name, type, task.vaultFolderPath)
                                        if (item != null) {
                                            onItemImported(name)
                                        } else {
                                            onItemFailed(name)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Throwable) {
                                        onItemFailed(name)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
    }

    private fun getMediaTypeFromFileName(fileName: String): MediaType? {
        val path = fileName.lowercase()
        return when {
            path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".png") || path.endsWith(".gif") || path.endsWith(".webp") || path.endsWith(".heic") || path.endsWith(".bmp") -> MediaType.IMAGE
            path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov") || path.endsWith(".mkv") || path.endsWith(".webm") || path.endsWith(".avi") -> MediaType.VIDEO
            path.endsWith(".mp3") || path.endsWith(".wav") || path.endsWith(".m4a") || path.endsWith(".flac") || path.endsWith(".aac") || path.endsWith(".ogg") -> MediaType.AUDIO
            else -> null
        }
    }

    fun queueSharedUrisForImport(context: Context, uris: List<Uri>) {
        if (_currentScreen.value == AppScreen.PIN_ENTRY) {
            pendingSharedUris.addAll(uris)
            Toast.makeText(context, "Vault Locked: ${uris.size} shared file(s) queued for import", Toast.LENGTH_SHORT).show()
        } else {
            importSharedUris(context, uris)
        }
    }

    private fun processPendingSharedUris(context: Context) {
        if (pendingSharedUris.isNotEmpty()) {
            val urisToImport = ArrayList(pendingSharedUris)
            pendingSharedUris.clear()
            importSharedUris(context, urisToImport)
        }
    }

    fun importSharedUris(context: Context, uris: List<Uri>) {
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch(Dispatchers.IO) {
            val total = uris.size
            _operationProgressState.value = OperationProgressState(
                isActive = true,
                title = "Importing Files",
                currentItemName = "Preparing import...",
                processedCount = 0,
                totalCount = total,
                isIndeterminate = false,
                isCancellable = true
            )
            var count = 0
            val failedList = mutableListOf<String>()
            val targetFolder = _currentFolderPath.value
            try {
                for (uri in uris) {
                    currentCoroutineContext().ensureActive()
                    val name = getFileNameFromUri(context, uri) ?: "Import_${System.currentTimeMillis()}_$count"
                    val type = getMediaTypeFromUri(context, uri)
                    
                    _operationProgressState.value = OperationProgressState(
                        isActive = true,
                        title = "Importing Files",
                        currentItemName = name,
                        processedCount = count,
                        totalCount = total,
                        isIndeterminate = false,
                        isCancellable = true
                    )

                    val item = vaultManager.importAndEncryptFile(uri, name, type, targetFolder)
                    if (item != null) {
                        count++
                    } else {
                        failedList.add(name)
                    }
                }
                loadVaultItems()
                withContext(Dispatchers.Main) {
                    if (failedList.isNotEmpty()) {
                        _failedImports.value = failedList
                    }
                    Toast.makeText(context, "Imported $count file(s) into Vault", Toast.LENGTH_SHORT).show()
                }
                _operationProgressState.value = OperationProgressState(isActive = false)
            } catch (e: CancellationException) {
                loadVaultItems()
                withContext(Dispatchers.Main) {
                    if (failedList.isNotEmpty()) {
                        _failedImports.value = failedList
                    }
                    Toast.makeText(context, "Import cancelled ($count imported)", Toast.LENGTH_SHORT).show()
                }
                _operationProgressState.value = OperationProgressState(isActive = false)
            } catch (e: Throwable) {
                loadVaultItems()
                withContext(Dispatchers.Main) {
                    if (failedList.isNotEmpty()) {
                        _failedImports.value = failedList
                    }
                }
                _operationProgressState.value = OperationProgressState(
                    isActive = true,
                    title = "Import Error",
                    errorMessage = e.localizedMessage ?: "An error occurred while importing files."
                )
            }
        }
    }

    fun cancelActiveOperation() {
        activeTaskJob?.cancel()
        activeTaskJob = null
        _operationProgressState.value = OperationProgressState(isActive = false)
        loadVaultItems()
    }

    private fun getFileNameFromUri(context: Context, uri: Uri): String? {
        var name: String? = null
        if (uri.scheme == "content") {
            try {
                val cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                cursor?.use {
                    if (it.moveToFirst()) {
                        val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index != -1) name = it.getString(index)
                    }
                }
            } catch (_: Throwable) {}
        }
        if (name == null) {
            name = uri.path?.let { File(it).name }
        }
        return name
    }

    private fun getMediaTypeFromUri(context: Context, uri: Uri): MediaType {
        val mimeType = try { context.contentResolver.getType(uri) ?: "" } catch (_: Throwable) { "" }
        return when {
            mimeType.startsWith("image/") -> MediaType.IMAGE
            mimeType.startsWith("video/") -> MediaType.VIDEO
            mimeType.startsWith("audio/") -> MediaType.AUDIO
            else -> {
                val path = uri.toString().lowercase()
                when {
                    path.endsWith(".mp4") || path.endsWith(".m4v") || path.endsWith(".mov") || path.endsWith(".mkv") -> MediaType.VIDEO
                    path.endsWith(".mp3") || path.endsWith(".wav") || path.endsWith(".m4a") || path.endsWith(".flac") -> MediaType.AUDIO
                    else -> MediaType.IMAGE
                }
            }
        }
    }

    fun deleteItem(item: VaultMediaItem) {
        viewModelScope.launch(Dispatchers.IO) {
            vaultManager.deleteMediaItem(item)
            _thumbnailCache.remove(item.id)?.let { if (!it.isRecycled) it.recycle() }
            cancelThumbnailRequest(item.id)
            loadVaultItems()
        }
    }

    fun selectItemAndOpenSlideshow(index: Int) {
        _selectedIndex.value = index
        _isManualTransition.value = false
        _currentScreen.value = AppScreen.SLIDESHOW
        _isSlideshowActive.value = true
        _isPaused.value = false
        _isZoomed.value = false
        startSlideshowTimer()
    }

    fun exitSlideshow() {
        slideshowJob?.cancel()
        _isSlideshowActive.value = false
        _isZoomed.value = false
        _currentScreen.value = AppScreen.GALLERY
    }

    fun moveSelection(delta: Int, isManual: Boolean = false, isHorizontal: Boolean = false) {
        val list = currentFolderItems
        if (list.isEmpty()) return

        _isManualTransition.value = isManual
        _isHorizontalTransition.value = isHorizontal
        _slideDirectionForward.value = delta >= 0

        var newIndex = _selectedIndex.value
        if (_isRandomEnabled.value) {
            newIndex = (list.indices).random()
        } else {
            newIndex = (newIndex + delta + list.size) % list.size
        }

        _selectedIndex.value = newIndex
        resetSlideshowTimer()
    }

    fun togglePause() {
        _isPaused.value = !_isPaused.value
        if (!_isPaused.value) startSlideshowTimer() else slideshowJob?.cancel()
    }

    fun toggleRandom() { _isRandomEnabled.value = !_isRandomEnabled.value }
    fun toggleZoom() { _isZoomed.value = !_isZoomed.value }
    fun toggleDarkMode() { _isDarkMode.value = !_isDarkMode.value }
    fun adjustDelay(deltaSeconds: Int) {
        _delaySeconds.value = (_delaySeconds.value + deltaSeconds).coerceIn(1, 60)
        resetSlideshowTimer()
    }

    fun getImageBitmapForItem(item: VaultMediaItem): Bitmap? {
        if (item.type != MediaType.IMAGE) return null
        val bytes = vaultManager.decryptToByteArray(item.file) ?: return null
        return try {
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val orientation = try {
                val exi = ExifInterface(ByteArrayInputStream(bytes))
                exi.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } catch (_: Throwable) {
                ExifInterface.ORIENTATION_NORMAL
            }
            rotateBitmapIfNeeded(bitmap, orientation)
        } finally {
            bytes.fill(0)
        }
    }

    private fun startSlideshowTimer() {
        slideshowJob?.cancel()
        val item = selectedItem
        if (item?.type != MediaType.IMAGE || _isPaused.value) return

        slideshowJob = viewModelScope.launch {
            delay(_delaySeconds.value * 1000L)
            moveSelection(1, isManual = false)
        }
    }

    private fun resetSlideshowTimer() {
        if (!_isPaused.value) startSlideshowTimer()
    }
}

// ==========================================
// 5. MAIN ACTIVITY & ENTRY POINT
// ==========================================
class MainActivity : ComponentActivity() {
    private var vaultViewModel: VaultViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableImmersiveMode(this)

        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        )

        val vm = VaultViewModel(applicationContext)
        vaultViewModel = vm

        handleIncomingShareIntent(intent, vm)

        setContent {
            val isDarkMode by vm.isDarkMode.collectAsState()
            val progressState by vm.operationProgressState.collectAsState()

            DisposableEffect(progressState.isActive) {
                if (progressState.isActive) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                onDispose {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            MaterialTheme(
                colorScheme = if (isDarkMode) darkColorScheme() else lightColorScheme()
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    SimpleSlideshowApp(vm)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vaultViewModel?.isPickerActive = false
    }

    override fun onPause() {
        super.onPause()
        val vm = vaultViewModel
        if (vm != null && !vm.isPickerActive) {
            vm.lockVault()
        }
    }

    override fun onStop() {
        super.onStop()
        val vm = vaultViewModel
        if (vm != null && !vm.isPickerActive) {
            vm.lockVault()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val vm = vaultViewModel
        if (vm != null) {
            handleIncomingShareIntent(intent, vm)
        }
    }

    @Suppress("DEPRECATION")
    private fun handleIncomingShareIntent(intent: Intent?, vm: VaultViewModel) {
        if (intent == null) return
        val uris = mutableListOf<Uri>()

        when (intent.action) {
            Intent.ACTION_SEND -> {
                var uri: Uri? = null
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    uri = intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
                }
                if (uri != null) {
                    uris.add(uri)
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                var uriList: List<*>? = null
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    uriList = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    uriList = intent.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM)
                }
                if (uriList != null) {
                    for (item in uriList) {
                        if (item is Uri) {
                            uris.add(item)
                        }
                    }
                }
            }
        }

        if (uris.isNotEmpty()) {
            vm.queueSharedUrisForImport(applicationContext, uris)
        }
    }

    private fun enableImmersiveMode(activity: Activity) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
fun SimpleSlideshowApp(viewModel: VaultViewModel) {
    val screen by viewModel.currentScreen.collectAsState()
    val progressState by viewModel.operationProgressState.collectAsState()
    val failedImports by viewModel.failedImports.collectAsState()

    Box(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(targetState = screen, label = "ScreenTransition") { targetScreen ->
            when (targetScreen) {
                AppScreen.PIN_ENTRY -> PinScreen(viewModel)
                AppScreen.GALLERY -> GalleryScreen(viewModel)
                AppScreen.SLIDESHOW -> SlideshowScreen(viewModel)
            }
        }

        if (progressState.isActive) {
            OperationProgressOverlay(
                progressState = progressState,
                onCancel = { viewModel.cancelActiveOperation() },
                onDismissError = { viewModel.dismissOperationError() }
            )
        }

        if (failedImports.isNotEmpty()) {
            FailedImportsDialog(
                failedFiles = failedImports,
                onDismiss = { viewModel.dismissFailedImportsDialog() }
            )
        }
    }
}

@Composable
fun FailedImportsDialog(
    failedFiles: List<String>,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = "Failed Imports",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(36.dp)
            )
        },
        title = {
            Text(
                text = "Failed Imports (${failedFiles.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "The following file(s) could not be imported:",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            shape = RoundedCornerShape(8.dp)
                        )
                        .padding(8.dp)
                ) {
                    LazyColumn {
                        items(failedFiles) { filename ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = filename,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Dismiss")
            }
        }
    )
}

@Composable
fun OperationProgressOverlay(
    progressState: OperationProgressState,
    onCancel: () -> Unit,
    onDismissError: () -> Unit
) {
    val isError = progressState.errorMessage != null

    AlertDialog(
        onDismissRequest = {},
        icon = {
            if (isError) {
                Icon(
                    imageVector = Icons.Default.ErrorOutline,
                    contentDescription = "Error",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(36.dp)
                )
            } else {
                CircularProgressIndicator(modifier = Modifier.size(36.dp))
            }
        },
        title = {
            Text(
                text = progressState.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (isError) {
                    Text(
                        text = progressState.errorMessage ?: "An unexpected error occurred.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    if (progressState.currentItemName.isNotEmpty()) {
                        Text(
                            text = progressState.currentItemName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )
                    }

                    if (!progressState.isIndeterminate && progressState.totalCount > 0) {
                        val progressFloat = (progressState.processedCount.toFloat() / progressState.totalCount.toFloat()).coerceIn(0f, 1f)
                        val percent = (progressFloat * 100).toInt()
                        LinearProgressIndicator(
                            progress = { progressFloat },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "${progressState.processedCount} of ${progressState.totalCount} ($percent%)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Processed ${progressState.processedCount} item(s)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (isError) {
                Button(onClick = onDismissError) {
                    Text("OK")
                }
            }
        },
        dismissButton = {
            if (!isError && progressState.isCancellable) {
                Button(
                    onClick = onCancel,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Cancel")
                }
            }
        }
    )
}

@Composable
fun PullToRefreshLayout(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    var offsetY by remember { mutableStateOf(0f) }
    val refreshThreshold = 100f

    val nestedScrollConnection = remember(isRefreshing) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (offsetY > 0 && available.y < 0) {
                    val newOffset = (offsetY + available.y).coerceAtLeast(0f)
                    val consumed = offsetY - newOffset
                    offsetY = newOffset
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (available.y > 0 && source == NestedScrollSource.Drag) {
                    offsetY = (offsetY + available.y * 0.5f).coerceAtMost(200f)
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (offsetY >= refreshThreshold && !isRefreshing) {
                    onRefresh()
                }
                offsetY = 0f
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                offsetY = 0f
                return Velocity.Zero
            }
        }
    }

    Box(modifier = modifier.nestedScroll(nestedScrollConnection)) {
        content()
        if (isRefreshing || offsetY > 0f) {
            val topPadding = if (isRefreshing) 16.dp else (offsetY / 3).dp
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = topPadding)
                    .align(Alignment.TopCenter),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = CircleShape,
                    shadowElevation = 4.dp,
                    color = MaterialTheme.colorScheme.surface
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(8.dp)
                            .size(24.dp),
                        strokeWidth = 2.5.dp
                    )
                }
            }
        }
    }
}

// ==========================================
// 6. UI SCREENS & COMPONENTS
// ==========================================


@Composable
fun PinScreen(viewModel: VaultViewModel) {
    val context = LocalContext.current
    var pinText by remember { mutableStateOf("") }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showWipeConfirm by remember { mutableStateOf(false) }
    val isPinSet = viewModel.vaultManager.isPinSet

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = "Lock",
            modifier = Modifier.size(72.dp),
            tint = MaterialTheme.colorScheme.primary
        )

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = if (isPinSet) "Enter Vault PIN" else "Set Security PIN",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )

        Text(
            text = if (isPinSet) "Hardware Android KeyStore + PBKDF2 protected."
            else "WARNING: If you forget this PIN, all vault data is permanently unrecoverable.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 8.dp)
        )

        Spacer(modifier = Modifier.height(16.dp))

        OutlinedTextField(
            value = pinText,
            onValueChange = { if (it.length <= 20) pinText = it },
            label = { Text("PIN Code") },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            singleLine = true,
            modifier = Modifier.width(280.dp)
        )

        val currentError = errorMessage
        if (currentError != null) {
            Text(
                text = currentError,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = {
                if (pinText.length < 8) {
                    errorMessage = "PIN must be at least 8 digits long."
                    return@Button
                }
                viewModel.unlockOrSetupPin(
                    context = context,
                    passphrase = pinText,
                    onSuccess = { errorMessage = null },
                    onError = { err -> errorMessage = err }
                )
            },
            modifier = Modifier.width(280.dp)
        ) {
            Text(if (isPinSet) "Unlock Vault" else "Set PIN & Initialize")
        }

        if (isPinSet) {
            TextButton(
                onClick = { showWipeConfirm = true },
                modifier = Modifier.padding(top = 16.dp)
            ) {
                Text("Forgot PIN? Wipe Vault Data", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (showWipeConfirm) {
        AlertDialog(
            onDismissRequest = { showWipeConfirm = false },
            title = { Text("Permanently Destroy Vault?") },
            text = { Text("This will irretrievably wipe all encrypted assets and KeyStore hardware keys. This action cannot be undone.") },
            confirmButton = {
                Button(
                    onClick = {
                        showWipeConfirm = false
                        viewModel.wipeVault()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Irretrievably Wipe") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showWipeConfirm = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun GalleryScreen(viewModel: VaultViewModel) {
    val currentFolderPath by viewModel.currentFolderPath.collectAsState()
    val isDarkMode by viewModel.isDarkMode.collectAsState()
    val isRefreshing by viewModel.isRefreshing.collectAsState()
    val items by viewModel.items.collectAsState()
    val customFolders by viewModel.customFolders.collectAsState()
    val context = LocalContext.current

    val subfolders = remember(currentFolderPath, items, customFolders) {
        viewModel.subfoldersInCurrentPath
    }
    val folderMediaItems = remember(currentFolderPath, items, customFolders) {
        viewModel.currentFolderItems
    }

    var showImportMenu by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var newFolderNameText by remember { mutableStateOf("") }
    var folderToDelete by remember { mutableStateOf<String?>(null) }
    var itemToMove by remember { mutableStateOf<VaultMediaItem?>(null) }

    val fileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        viewModel.isPickerActive = false
        if (uris.isNotEmpty()) {
            viewModel.importSharedUris(context, uris)
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        viewModel.isPickerActive = false
        if (treeUri != null) {
            viewModel.importDirectory(context, treeUri)
        }
    }

    PullToRefreshLayout(
        isRefreshing = isRefreshing,
        onRefresh = { viewModel.refreshVault() },
        modifier = Modifier.fillMaxSize()
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    if (currentFolderPath.isNotEmpty()) {
                        IconButton(onClick = { viewModel.navigateUpFolder() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                    val pathDisplay = if (currentFolderPath.isEmpty()) "Root" else "Root / ${currentFolderPath.replace("/", " / ")}"
                    Text(
                        text = pathDisplay,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box {
                        Button(
                            onClick = { showImportMenu = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Import")
                        }

                        DropdownMenu(
                            expanded = showImportMenu,
                            onDismissRequest = { showImportMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Import Files") },
                                leadingIcon = { Icon(Icons.Default.InsertDriveFile, contentDescription = null) },
                                onClick = {
                                    showImportMenu = false
                                    viewModel.isPickerActive = true
                                    fileLauncher.launch("*/*")
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Import Folder") },
                                leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                                onClick = {
                                    showImportMenu = false
                                    viewModel.isPickerActive = true
                                    folderLauncher.launch(null)
                                }
                            )
                        }
                    }

                    IconButton(onClick = { showCreateFolderDialog = true }) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = "New Subfolder")
                    }

                    IconButton(onClick = { viewModel.toggleDarkMode() }) {
                        Icon(
                            if (isDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                            contentDescription = "Toggle Theme"
                        )
                    }
                }
            }

            if (subfolders.isEmpty() && folderMediaItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Folder is empty.\nTap 'Import' or create a subfolder.\n(Pull down to refresh)",
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 120.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(subfolders) { subfolderName ->
                        FolderCard(
                            folderName = subfolderName,
                            onClick = { viewModel.navigateToFolder(subfolderName) },
                            onDelete = { folderToDelete = subfolderName }
                        )
                    }

                    itemsIndexed(folderMediaItems) { index, item ->
                        GalleryCard(
                            item = item,
                            thumbnail = viewModel.thumbnailCache[item.id],
                            onRequestThumbnail = { viewModel.requestThumbnail(it) },
                            onCancelThumbnail = { viewModel.cancelThumbnailRequest(it) },
                            onClick = { viewModel.selectItemAndOpenSlideshow(index) },
                            onMove = { itemToMove = item },
                            onDelete = { viewModel.deleteItem(item) }
                        )
                    }
                }
            }
        }
    }

    if (showCreateFolderDialog) {
        AlertDialog(
            onDismissRequest = { showCreateFolderDialog = false },
            title = { Text("Create Subfolder") },
            text = {
                OutlinedTextField(
                    value = newFolderNameText,
                    onValueChange = { newFolderNameText = it },
                    label = { Text("Folder Name") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newFolderNameText.isNotBlank()) {
                            viewModel.createFolder(newFolderNameText)
                            newFolderNameText = ""
                            showCreateFolderDialog = false
                        }
                    }
                ) { Text("Create") }
            },
            dismissButton = {
                OutlinedButton(onClick = { showCreateFolderDialog = false }) { Text("Cancel") }
            }
        )
    }

    val currentFolderToDelete = folderToDelete
    if (currentFolderToDelete != null) {
        AlertDialog(
            onDismissRequest = { folderToDelete = null },
            title = { Text("Delete Folder '$currentFolderToDelete'?") },
            text = { Text("This will permanently delete the folder and all encrypted files inside it.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteFolder(currentFolderToDelete)
                        folderToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("Delete") }
            },
            dismissButton = {
                OutlinedButton(onClick = { folderToDelete = null }) { Text("Cancel") }
            }
        )
    }

    val currentItemToMove = itemToMove
    if (currentItemToMove != null) {
        AlertDialog(
            onDismissRequest = { itemToMove = null },
            title = { Text("Move '${currentItemToMove.name}'") },
            text = {
                Column {
                    Text("Select target destination:", style = MaterialTheme.typography.bodyMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    viewModel.allAvailableFolderPaths.forEach { (targetPath, displayLabel) ->
                        TextButton(
                            onClick = {
                                viewModel.moveItemToFolder(currentItemToMove, targetPath)
                                itemToMove = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val isCurrent = currentItemToMove.folderPath == targetPath
                            Text(
                                text = if (isCurrent) "$displayLabel (Current)" else displayLabel,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                OutlinedButton(onClick = { itemToMove = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun FolderCard(
    folderName: String,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        modifier = Modifier
            .aspectRatio(1f)
            .clickable { onClick() },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Folder,
                    contentDescription = "Folder",
                    modifier = Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = folderName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = onDelete,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                    .size(28.dp)
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Delete Folder",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun GalleryCard(
    item: VaultMediaItem,
    thumbnail: Bitmap?,
    onRequestThumbnail: (VaultMediaItem) -> Unit,
    onCancelThumbnail: (String) -> Unit,
    onClick: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit
) {
    LaunchedEffect(item.id, thumbnail) {
        if (thumbnail == null) {
            onRequestThumbnail(item)
        }
    }

    DisposableEffect(item.id) {
        onDispose {
            onCancelThumbnail(item.id)
        }
    }

    Card(
        modifier = Modifier
            .aspectRatio(1f)
            .clickable { onClick() },
        shape = RoundedCornerShape(12.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (thumbnail != null && !thumbnail.isRecycled) {
                Image(
                    bitmap = thumbnail.asImageBitmap(),
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when (item.type) {
                            MediaType.IMAGE -> Icons.Default.Image
                            MediaType.VIDEO -> Icons.Default.Movie
                            MediaType.AUDIO -> Icons.Default.Audiotrack
                        },
                        contentDescription = null,
                        modifier = Modifier.size(40.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
            ) {
                IconButton(
                    onClick = onMove,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                        .size(28.dp)
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.DriveFileMove,
                        contentDescription = "Move",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.5f), CircleShape)
                        .size(28.dp)
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

private fun formatMinSec(millis: Long): String {
    if (millis <= 0) return "00:00"
    val totalSeconds = millis / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format("%02d:%02d", minutes, seconds)
}

@Composable
fun SlideshowScreen(viewModel: VaultViewModel) {
    val context = LocalContext.current
    val activity = context as? Activity
    val selectedIndex by viewModel.selectedIndex.collectAsState()
    val isManualTransition by viewModel.isManualTransition.collectAsState()
    val isHorizontalTransition by viewModel.isHorizontalTransition.collectAsState()
    val slideDirectionForward by viewModel.slideDirectionForward.collectAsState()
    val selectedItem = viewModel.selectedItem
    val isPaused by viewModel.isPaused.collectAsState()
    val isRandom by viewModel.isRandomEnabled.collectAsState()
    val isZoomed by viewModel.isZoomed.collectAsState()
    val delaySecs by viewModel.delaySeconds.collectAsState()

    var showControls by remember { mutableStateOf(true) }
    var orientationMode by remember { mutableStateOf(0) }

    var currentVideoPosMs by remember { mutableStateOf(0L) }
    var currentVideoDurationMs by remember { mutableStateOf(0L) }
    var videoSeekAction by remember { mutableStateOf<((Long) -> Unit)?>(null) }

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    LaunchedEffect(Unit) {
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
    }

    DisposableEffect(Unit) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(showControls) {
        if (showControls) {
            delay(4000)
            showControls = false
        }
    }

    fun cycleOrientation() {
        orientationMode = (orientationMode + 1) % 3
        when (orientationMode) {
            0 -> activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
            1 -> activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            2 -> activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    var dragX by remember { mutableStateOf(0f) }
    var dragY by remember { mutableStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { showControls = !showControls }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = {
                        dragX = 0f
                        dragY = 0f
                    },
                    onDragEnd = {
                        val threshold = 80f
                        if (kotlin.math.abs(dragX) > kotlin.math.abs(dragY)) {
                            if (dragX < -threshold) {
                                viewModel.moveSelection(1, isManual = true, isHorizontal = true)
                            } else if (dragX > threshold) {
                                viewModel.moveSelection(-1, isManual = true, isHorizontal = true)
                            }
                        } else {
                            if (dragY < -threshold) {
                                viewModel.moveSelection(1, isManual = true, isHorizontal = false)
                            } else if (dragY > threshold) {
                                viewModel.moveSelection(-1, isManual = true, isHorizontal = false)
                            }
                        }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragX += dragAmount.x
                        dragY += dragAmount.y
                    }
                )
            }
    ) {
        AnimatedContent(
            targetState = selectedIndex,
            transitionSpec = {
                if (!isManualTransition) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else if (isHorizontalTransition) {
                    if (slideDirectionForward) {
                        (slideInHorizontally(animationSpec = tween(350, easing = FastOutSlowInEasing)) { width -> width } + fadeIn(tween(250))) togetherWith
                        (slideOutHorizontally(animationSpec = tween(350, easing = FastOutSlowInEasing)) { width -> -width } + fadeOut(tween(250)))
                    } else {
                        (slideInHorizontally(animationSpec = tween(350, easing = FastOutSlowInEasing)) { width -> -width } + fadeIn(tween(250))) togetherWith
                        (slideOutHorizontally(animationSpec = tween(350, easing = FastOutSlowInEasing)) { width -> width } + fadeOut(tween(250)))
                    }
                } else {
                    if (slideDirectionForward) {
                        (slideInVertically(animationSpec = tween(350, easing = FastOutSlowInEasing)) { height -> height } + fadeIn(tween(250))) togetherWith
                        (slideOutVertically(animationSpec = tween(350, easing = FastOutSlowInEasing)) { height -> -height } + fadeOut(tween(250)))
                    } else {
                        (slideInVertically(animationSpec = tween(350, easing = FastOutSlowInEasing)) { height -> -height } + fadeIn(tween(250))) togetherWith
                        (slideOutVertically(animationSpec = tween(350, easing = FastOutSlowInEasing)) { height -> height } + fadeOut(tween(250)))
                    }
                }
            },
            label = "SlideshowSlideTransition",
            modifier = Modifier.fillMaxSize()
        ) { targetIndex ->
            val currentItem = viewModel.currentFolderItems.getOrNull(targetIndex)
            if (currentItem != null) {
                Box(modifier = Modifier.fillMaxSize()) {
                    when (currentItem.type) {
                        MediaType.IMAGE -> {
                            var slideBitmap by remember(targetIndex) { mutableStateOf<Bitmap?>(null) }

                            DisposableEffect(targetIndex) {
                                val loaded = viewModel.getImageBitmapForItem(currentItem)
                                slideBitmap = loaded
                                onDispose {
                                    slideBitmap?.recycle()
                                    slideBitmap = null
                                }
                            }

                            val activeBmp = slideBitmap
                            if (activeBmp != null && !activeBmp.isRecycled) {
                                Image(
                                    bitmap = activeBmp.asImageBitmap(),
                                    contentDescription = null,
                                    contentScale = if (isZoomed) ContentScale.Crop else ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                CircularProgressIndicator(
                                    modifier = Modifier.align(Alignment.Center),
                                    color = Color.White
                                )
                            }
                        }
                        MediaType.VIDEO, MediaType.AUDIO -> {
                            if (targetIndex == selectedIndex) {
                                DecryptedMediaPlayer(
                                    vaultMediaItem = currentItem,
                                    vaultManager = viewModel.vaultManager,
                                    isVideo = currentItem.type == MediaType.VIDEO,
                                    isZoomed = isZoomed,
                                    isPaused = isPaused,
                                    onEnded = { viewModel.moveSelection(1, isManual = false) },
                                    onProgressUpdate = { pos, dur ->
                                        currentVideoPosMs = pos
                                        currentVideoDurationMs = dur
                                    },
                                    onBindSeekAction = { action -> videoSeekAction = action }
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black)
                                )
                            }
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                )
            }
        }

        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 36.dp, end = 16.dp)
        ) {
            IconButton(
                onClick = {
                    activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    viewModel.exitSlideshow()
                },
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.6f), CircleShape)
                    .size(44.dp)
            ) {
                Icon(Icons.Default.Close, contentDescription = "Exit Slideshow", tint = Color.White)
            }
        }

        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.8f))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = selectedItem?.name ?: "",
                    color = Color.White,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (selectedItem?.type == MediaType.VIDEO || selectedItem?.type == MediaType.AUDIO) {
                    Spacer(modifier = Modifier.height(4.dp))
                    
                    var sliderScrubbingValue by remember { mutableStateOf<Float?>(null) }
                    val currentPosFloat = sliderScrubbingValue ?: currentVideoPosMs.toFloat()
                    val durationFloat = currentVideoDurationMs.coerceAtLeast(1L).toFloat()

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = formatMinSec(currentPosFloat.toLong()),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(48.dp)
                        )

                        Slider(
                            value = currentPosFloat.coerceIn(0f, durationFloat),
                            onValueChange = { sliderScrubbingValue = it },
                            onValueChangeFinished = {
                                sliderScrubbingValue?.let { targetMs ->
                                    videoSeekAction?.invoke(targetMs.toLong())
                                }
                                sliderScrubbingValue = null
                            },
                            valueRange = 0f..durationFloat,
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = Color.Gray.copy(alpha = 0.5f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 8.dp)
                        )

                        Text(
                            text = formatMinSec(currentVideoDurationMs),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.width(48.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    IconButton(onClick = { viewModel.togglePause() }) {
                        Icon(
                            if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = "Play/Pause",
                            tint = Color.White,
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    IconButton(onClick = { viewModel.toggleRandom() }) {
                        Icon(
                            Icons.Default.Shuffle,
                            contentDescription = "Shuffle",
                            tint = if (isRandom) MaterialTheme.colorScheme.primary else Color.White
                        )
                    }

                    IconButton(onClick = { cycleOrientation() }) {
                        Icon(
                            Icons.Default.ScreenRotation,
                            contentDescription = "Rotate Screen",
                            tint = if (orientationMode != 0) MaterialTheme.colorScheme.primary else Color.White
                        )
                    }

                    if (selectedItem?.type != MediaType.AUDIO) {
                        IconButton(onClick = { viewModel.toggleZoom() }) {
                            Icon(
                                if (isZoomed) Icons.Default.ZoomInMap else Icons.Default.ZoomOutMap,
                                contentDescription = "Zoom",
                                tint = if (isZoomed) MaterialTheme.colorScheme.primary else Color.White
                            )
                        }
                    }

                    if (selectedItem?.type == MediaType.IMAGE) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { viewModel.adjustDelay(-1) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Remove, contentDescription = "-1s", tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                            Text("${delaySecs}s", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            IconButton(
                                onClick = { viewModel.adjustDelay(1) },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "+1s", tint = Color.White, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DecryptedMediaPlayer(
    vaultMediaItem: VaultMediaItem,
    vaultManager: VaultManager,
    isVideo: Boolean,
    isZoomed: Boolean,
    isPaused: Boolean,
    onEnded: () -> Unit,
    onProgressUpdate: (Long, Long) -> Unit,
    onBindSeekAction: ((Long) -> Unit) -> Unit
) {
    val context = LocalContext.current
    var savedPosition by rememberSaveable { mutableStateOf(0L) }

    val exoPlayer = remember(vaultMediaItem.id) {
        val dataSourceFactory = EncryptedMediaDataSource.Factory(vaultManager)
        val mediaSource = ProgressiveMediaSource.Factory(dataSourceFactory)
            .createMediaSource(MediaItem.fromUri(Uri.fromFile(vaultMediaItem.file)))

        ExoPlayer.Builder(context).build().apply {
            setMediaSource(mediaSource)
            prepare()
            if (savedPosition > 0) {
                seekTo(savedPosition)
            }
            playWhenReady = !isPaused
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) {
                        onEnded()
                    }
                }
            })
        }
    }

    LaunchedEffect(exoPlayer) {
        onBindSeekAction { targetMs ->
            exoPlayer.seekTo(targetMs)
        }
    }

    LaunchedEffect(exoPlayer) {
        while (isActive) {
            val currentPos = exoPlayer.currentPosition.coerceAtLeast(0L)
            val duration = exoPlayer.duration.coerceAtLeast(0L)
            onProgressUpdate(currentPos, duration)
            delay(250)
        }
    }

    LaunchedEffect(isPaused) {
        exoPlayer.playWhenReady = !isPaused
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            savedPosition = exoPlayer.currentPosition
            exoPlayer.release()
        }
    }

    if (isVideo) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                    resizeMode = if (isZoomed) androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            update = { playerView ->
                playerView.resizeMode = if (isZoomed) androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            },
            modifier = Modifier.fillMaxSize()
        )
    } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Default.Audiotrack,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(120.dp)
            )
        }
    }
}