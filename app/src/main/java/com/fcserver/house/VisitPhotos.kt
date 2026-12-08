package com.fcserver.house

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.max

internal class VisitPhotos(private val context: Context) {
    private val captures = File(context.filesDir, "camera")
    private val originals = File(context.filesDir, "photos")

    fun photo(id: String) = File(originals, "$id.jpg")
    private fun capture(id: String) = File(captures, "$id.jpg")

    fun startCapture(id: String): Uri {
        captures.mkdirs()
        check(capture(id).createNewFile())
        return FileProvider.getUriForFile(context, "${context.packageName}.photos", capture(id))
    }

    fun finishCapture(id: String) {
        if (!photo(id).isFile) normalize(id, capture(id))
    }

    fun clearCapture(id: String) {
        capture(id).delete()
    }

    fun clearImport(id: String) {
        File(originals, "$id.import").delete()
        File(originals, "$id.tmp").delete()
    }

    fun import(id: String, uri: Uri) {
        originals.mkdirs()
        val inputFile = File(originals, "$id.import")
        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("无法读取这张照片")
            stream.use { input ->
                inputFile.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > 40L * 1024 * 1024) throw IOException("照片超过 40 MB")
                        output.write(buffer, 0, count)
                    }
                }
            }
            normalize(id, inputFile)
        } finally {
            inputFile.delete()
        }
    }

    fun thumbnail(id: String): Bitmap? = decode(photo(id), 256)
    fun preview(id: String): Bitmap? = decode(photo(id), 1000)

    fun serverPhoto(path: String, size: Int): Bitmap? {
        val source = Uri.parse(if (path.startsWith("/media/")) "$SERVER_ORIGIN$path" else path)
        if (!isServerUri(source) || source.path?.startsWith("/media/") != true) return null
        val directory = File(context.cacheDir, "server-photos").apply { mkdirs() }
        val key = MessageDigest.getInstance("SHA-256").digest(source.toString().toByteArray())
            .joinToString("") { "%02x".format(it) }
        val cached = File(directory, "$key.img")
        if (!cached.isFile) {
            val connection = URL(source.toString()).openConnection() as HttpURLConnection
            val temporary = File.createTempFile("photo-", ".part", directory)
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 10_000
                if (connection.responseCode != 200 || connection.contentType?.startsWith("image/") != true) return null
                connection.inputStream.use { input ->
                    temporary.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            total += count
                            if (total > 20 * 1024 * 1024) return null
                            output.write(buffer, 0, count)
                        }
                    }
                }
                if (!temporary.renameTo(cached) && !cached.isFile) return null
            } finally {
                connection.disconnect()
                temporary.delete()
            }
        }
        cached.setLastModified(System.currentTimeMillis())
        val entries = directory.listFiles { file -> file.extension == "img" }.orEmpty()
        var total = entries.sumOf(File::length)
        for (file in entries.sortedBy(File::lastModified)) {
            if (total <= 64L * 1024 * 1024) break
            if (file == cached) continue
            val length = file.length()
            if (file.delete()) total -= length
        }
        return decode(cached, size)
    }

    private fun normalize(id: String, source: File) {
        val bitmap = decode(source, 2048) ?: throw IOException("没有收到可读取的照片")
        originals.mkdirs()
        val temporary = File(originals, "$id.tmp")
        try {
            FileOutputStream(temporary).use {
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) {
                    throw IOException("照片压缩失败")
                }
                it.fd.sync()
            }
            if (!temporary.renameTo(photo(id))) throw IOException("无法保存照片")
        } finally {
            bitmap.recycle()
            temporary.delete()
        }
    }

    private fun decode(source: File, size: Int): Bitmap? {
        if (!source.isFile || source.length() == 0L) return null
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
                val width = info.size.width
                val height = info.size.height
                val factor = max(width, height).toFloat() / size
                if (factor > 1) decoder.setTargetSize(max(1, (width / factor).toInt()), max(1, (height / factor).toInt()))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, options)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (max(options.outWidth, options.outHeight) / options.inSampleSize > size) {
            options.inSampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeFile(source.path, options) ?: return null
        val orientation = runCatching {
            ExifInterface(source.path).getAttributeInt(
                ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bitmap
        }
        val corrected = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (corrected !== bitmap) bitmap.recycle()
        return corrected
    }
}
