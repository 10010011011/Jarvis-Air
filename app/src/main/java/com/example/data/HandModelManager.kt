package com.example.data

import android.content.Context
import com.example.model.ModelDownloadState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Resolves MediaPipe's hand_landmarker.task either from APK assets (bundled by CI)
 * or from app-private storage (downloaded on demand via Google's official MediaPipe bucket).
 */
class HandModelManager(private val context: Context) {

    sealed interface ResolvedModel {
        data class BundledAsset(val assetName: String) : ResolvedModel
        data class LocalFile(val file: File) : ResolvedModel
    }

    private val _state = MutableStateFlow<ModelDownloadState>(ModelDownloadState.Checking)
    val state: StateFlow<ModelDownloadState> = _state.asStateFlow()

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val localModelFile: File
        get() = File(File(context.filesDir, "models"), MODEL_FILENAME)

    fun refreshState(): ResolvedModel? {
        val resolved = resolveModel()
        _state.value = when (resolved) {
            is ResolvedModel.BundledAsset -> ModelDownloadState.Ready("Bundled offline asset")
            is ResolvedModel.LocalFile -> ModelDownloadState.Ready("Cached on device")
            null -> ModelDownloadState.Missing
        }
        return resolved
    }

    fun resolveModel(): ResolvedModel? {
        if (hasBundledAsset()) {
            return ResolvedModel.BundledAsset(MODEL_FILENAME)
        }
        val file = localModelFile
        if (file.exists() && file.length() > MIN_VALID_BYTES) {
            return ResolvedModel.LocalFile(file)
        }
        return null
    }

    private fun hasBundledAsset(): Boolean {
        return runCatching {
            context.assets.open(MODEL_FILENAME).use { stream ->
                stream.available() > 0 || stream.read() != -1
            }
        }.getOrDefault(false)
    }

    suspend fun ensureModelAvailable(): ResolvedModel? {
        resolveModel()?.let {
            refreshState()
            return it
        }
        return downloadModel()
    }

    suspend fun downloadModel(): ResolvedModel? = withContext(Dispatchers.IO) {
        if (_state.value is ModelDownloadState.Downloading) return@withContext null
        _state.value = ModelDownloadState.Downloading(0f)
        try {
            val request = Request.Builder().url(OFFICIAL_MODEL_URL).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    _state.value = ModelDownloadState.Error("HTTP ${response.code} downloading hand model")
                    return@withContext null
                }
                val body = response.body
                if (body == null) {
                    _state.value = ModelDownloadState.Error("Empty response body")
                    return@withContext null
                }
                val totalBytes = body.contentLength().coerceAtLeast(1L)
                val targetFile = localModelFile
                targetFile.parentFile?.mkdirs()
                val tempFile = File(targetFile.parentFile, "$MODEL_FILENAME.part")

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val progress = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            _state.value = ModelDownloadState.Downloading(progress)
                        }
                        output.flush()
                    }
                }

                if (tempFile.length() < MIN_VALID_BYTES) {
                    tempFile.delete()
                    _state.value = ModelDownloadState.Error("Downloaded model was incomplete")
                    return@withContext null
                }
                if (targetFile.exists()) targetFile.delete()
                if (!tempFile.renameTo(targetFile)) {
                    tempFile.copyTo(targetFile, overwrite = true)
                    tempFile.delete()
                }
                _state.value = ModelDownloadState.Ready("Cached on device")
                ResolvedModel.LocalFile(targetFile)
            }
        } catch (e: Exception) {
            _state.value = ModelDownloadState.Error(e.localizedMessage ?: "Network error")
            null
        }
    }

    companion object {
        const val MODEL_FILENAME = "hand_landmarker.task"
        const val OFFICIAL_MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"
        private const val MIN_VALID_BYTES = 1_000_000L
    }
}
