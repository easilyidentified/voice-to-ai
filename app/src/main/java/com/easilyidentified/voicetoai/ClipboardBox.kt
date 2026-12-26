package com.easilyidentified.voicetoai

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * The clipboard part of the panel. Before the user switches it on, only the description is looked at,
 * which does not count as reading the clipboard. Works only while the panel has focus.
 */
class ClipboardBox(private val context: Context, private val onChange: () -> Unit) {
    enum class Kind(val label: String) { TEXT("글"), IMAGE("이미지"), NONE("없음") }

    var kind = Kind.NONE
        private set
    var sensitive = false
        private set
    var included = false
        private set
    var error: String? = null
        private set
    var text: String? = null
        private set
    var imageUri: Uri? = null
        private set
    var imageType = "image/*"
        private set
    var thumbnail: Bitmap? = null
        private set
    val loading get() = included && kind == Kind.IMAGE && imageUri == null

    private val manager = context.getSystemService(ClipboardManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val folder = File(context.cacheDir, "shared")
    private var file: File? = null
    private var closed = false

    init {
        // An app that received an image may still be reading it, so only older copies are deleted.
        thread { folder.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - KEEP_MS }?.forEach(File::delete) }
    }

    fun refreshKind() {
        if (included) return
        val description = manager.primaryClipDescription
        kind = when {
            description == null -> Kind.NONE
            description.hasMimeType("image/*") -> Kind.IMAGE
            description.hasMimeType("text/plain") || description.hasMimeType("text/html") -> Kind.TEXT
            else -> Kind.NONE
        }
        sensitive = description?.extras?.getBoolean(EXTRA_IS_SENSITIVE) == true
        onChange()
    }

    fun toggle() {
        error = null
        if (included) {
            exclude()
        } else {
            refreshKind()
            if (kind != Kind.NONE) {
                val clip = manager.primaryClip
                val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                when (kind) {
                    Kind.TEXT -> {
                        text = item?.text?.toString()
                        if (text.isNullOrBlank()) error = READ_ERROR else included = true
                    }
                    else -> item?.uri?.let { copyImage(it, clip.description) } ?: run { error = READ_ERROR }
                }
            }
        }
        onChange()
    }

    /** Deletes a copy that was not sent. */
    fun close(sent: Boolean) {
        closed = true
        if (!sent) exclude()
    }

    private fun exclude() {
        included = false
        text = null
        imageUri = null
        thumbnail = null
        file?.delete()
        file = null
    }

    private fun copyImage(source: Uri, description: ClipDescription) {
        included = true
        val type = context.contentResolver.getType(source)?.takeIf { it.startsWith("image/") }
            ?: description.filterMimeTypes("image/*")?.firstOrNull { !it.endsWith("*") } ?: "image/png"
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(type) ?: "png"
        val copy = File(folder, "clip-${System.currentTimeMillis()}.$extension")
        file = copy
        thread {
            val ok = try {
                folder.mkdirs()
                val input = context.contentResolver.openInputStream(source) ?: throw IOException("no stream")
                input.use { from -> copy.outputStream().use { from.copyTo(it) } }
                copy.length() > 0
            } catch (_: IOException) {
                false
            } catch (_: RuntimeException) { // the other app's provider may throw anything, e.g. SecurityException
                false
            }
            val preview = if (ok && !sensitive) decodeThumbnail(copy) else null
            main.post {
                if (closed || file !== copy) { // switched off or closed in the meantime
                    copy.delete()
                    return@post
                }
                if (ok) {
                    imageType = type
                    imageUri = FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
                    thumbnail = preview
                } else {
                    exclude()
                    error = READ_ERROR
                }
                onChange()
            }
        }
    }

    private fun decodeThumbnail(image: File): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(image)) { decoder, info, _ ->
            decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / 256).coerceAtLeast(1))
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) { // no preview is better than losing the speech
        null
    }

    private companion object {
        const val KEEP_MS = 60 * 60 * 1000L
        const val READ_ERROR = "클립보드를 읽지 못했습니다"

        /** ClipDescription.EXTRA_IS_SENSITIVE, which exists as a constant only from API 33. */
        const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    }
}
