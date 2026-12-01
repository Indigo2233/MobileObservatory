package com.indigo.mobileobservatory.media

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal object SolarPngGallery {
    private const val RELATIVE_DIRECTORY = "Pictures/MobileObservatory/Solar"
    private const val PNG_MIME_TYPE = "image/png"

    private fun taskDirectory(context: Context, source: File): File? {
        val captures = context.getExternalFilesDir("captures") ?: return null
        val root = File(captures, "SOLAR").canonicalFile.toPath()
        val path = source.canonicalFile.toPath()
        return if (source.extension.equals("png", ignoreCase = true) &&
            path.startsWith(root) && path.nameCount >= root.nameCount + 3 &&
            path.getName(root.nameCount + 1).toString() == "products"
        ) root.resolve(path.getName(root.nameCount)).toFile() else null
    }

    fun isSolarPng(context: Context, source: File): Boolean =
        runCatching { taskDirectory(context, source) != null }.getOrDefault(false)

    /** Copy the committed PNG bytes. Call from an IO dispatcher. */
    @Synchronized
    fun save(context: Context, source: File, checkActive: () -> Unit = {}) {
        val task = requireNotNull(taskDirectory(context, source))
        MediaUsageRegistry.acquire(listOf(task, source), waitForExclusive = false).use {
            checkActive()
            val bytes = source.length()
            require(source.isFile && bytes > 0)
            val group = source.canonicalFile.parentFile?.takeUnless { it == File(task, "products") }
                ?.let { "-${it.name.take(40)}" }.orEmpty()
            val name = "${source.nameWithoutExtension.take(100)}-${task.name}$group.png"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveScoped(context, source, name, bytes, checkActive)
            } else {
                saveLegacy(context, source, name, bytes, checkActive)
            }
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun saveScoped(
        context: Context, source: File, name: String, bytes: Long, checkActive: () -> Unit
    ) {
        val resolver = context.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relativePath = "$RELATIVE_DIRECTORY/"
        val existing = resolver.query(
            collection, arrayOf(MediaStore.Images.Media._ID),
            "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND ${MediaStore.Images.Media.DISPLAY_NAME} = ? " +
                "AND ${MediaStore.Images.Media.IS_PENDING} = 0",
            arrayOf(relativePath, name), null
        )?.use { rows ->
            var matches = false
            while (!matches && rows.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, rows.getLong(0))
                matches = runCatching { resolver.openFileDescriptor(uri, "r")?.use { it.statSize == bytes } }
                    .getOrNull() == true
            }
            matches
        } ?: false
        if (existing) return
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
            put(MediaStore.Images.Media.MIME_TYPE, PNG_MIME_TYPE)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val item = checkNotNull(resolver.insert(collection, values))
        var published = false
        try {
            checkNotNull(resolver.openOutputStream(item, "w")).use { output ->
                copyMediaBytes(source, output, bytes, checkActive)
            }
            checkActive()
            val available = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            check(resolver.update(item, available, null, null) == 1)
            published = true
        } finally {
            if (!published) runCatching { resolver.delete(item, null, null) }
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(
        context: Context, source: File, name: String, bytes: Long, checkActive: () -> Unit
    ) {
        val pictures = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        val directory = File(pictures, "MobileObservatory/Solar")
        check(directory.isDirectory || directory.mkdirs())
        val file = File(directory, name)
        if (!file.isFile || file.length() != bytes) {
            val temporary = File.createTempFile(".solar-", ".partial", directory)
            try {
                temporary.outputStream().use { copyMediaBytes(source, it, bytes, checkActive) }
                checkActive()
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally {
                temporary.delete()
            }
        }
        MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf(PNG_MIME_TYPE), null)
    }
}
