package com.fitnessapp.summary.nutrition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class NutritionPhotos(private val context: Context) {
    data class Capture(val photo: NutritionPhoto, val uri: Uri)

    /** FileProvider must expose files/nutrition/ only to the chosen camera activity. */
    fun prepareCapture(owner: String): Capture {
        val photo = NutritionPhoto(archiveStatus = "local")
        val target = file(owner, photo)
        check(target.createNewFile())
        return Capture(photo, FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target))
    }

    /** Убираем только пустую заготовку отменённой камеры; реальные снимки не удаляем. */
    internal fun discardEmptyCapture(owner: String, id: String) {
        val target = file(owner, NutritionPhoto(id = id))
        if (target.isFile && target.length() == 0L) target.delete()
    }

    suspend fun finishCapture(owner: String, photo: NutritionPhoto): NutritionPhoto = withContext(Dispatchers.IO) {
        val target = file(owner, photo)
        require(target.length() in 1..MAX_ORIGINAL_BYTES.toLong()) { "Снимок не сохранён или слишком велик" }
        val bytes = target.inputStream().use { it.readBytesBounded(MAX_ORIGINAL_BYTES) }
        val mime = validateImage(bytes)
        require(mime == photo.mimeType) { "Камера вернула неподдерживаемый формат" }
        photo.copy(sha256 = sha256(bytes), archiveStatus = "pending")
    }

    suspend fun import(owner: String, uri: Uri): NutritionPhoto = withContext(Dispatchers.IO) {
        val bytes = requireNotNull(context.contentResolver.openInputStream(uri)) { "Не удалось прочитать фотографию" }
            .use { it.readBytesBounded(MAX_ORIGINAL_BYTES) }
        val mime = validateImage(bytes)
        val photo = NutritionPhoto(id = UUID.randomUUID().toString(), mimeType = mime, sha256 = sha256(bytes), archiveStatus = "pending")
        val target = file(owner, photo)
        val temp = File(target.parentFile, target.name + ".part")
        try {
            temp.outputStream().use { it.write(bytes); it.flush() }
            check(temp.renameTo(target)) { "Не удалось сохранить фотографию" }
        } finally { temp.delete() }
        photo
    }

    fun uri(owner: String, photo: NutritionPhoto): Uri? = file(owner, photo).takeIf { it.isFile && it.length() > 0 }
        ?.let(Uri::fromFile)

    fun exists(owner: String, photo: NutritionPhoto): Boolean = file(owner, photo).let { it.isFile && it.length() > 0 }

    suspend fun original(owner: String, photo: NutritionPhoto): ByteArray = withContext(Dispatchers.IO) {
        val target = file(owner, photo)
        if (!target.isFile) throw NutritionFailure("photo_missing", "Оригинал фотографии хранится на другом устройстве")
        val bytes = target.inputStream().use { it.readBytesBounded(MAX_ORIGINAL_BYTES) }
        require(sha256(bytes) == photo.sha256) { "Контрольная сумма фотографии не совпала" }
        bytes
    }

    suspend fun copyToOwner(from: String, to: String, photo: NutritionPhoto) = withContext(Dispatchers.IO) {
        val bytes = original(from, photo)
        val destination = file(to, photo)
        if (destination.exists()) {
            require(sha256(destination.inputStream().use { it.readBytesBounded(MAX_ORIGINAL_BYTES) }) == photo.sha256) {
                "Фотография с этим идентификатором уже существует"
            }
        } else {
            val temporary = File(destination.parentFile, destination.name + ".part")
            try {
                temporary.outputStream().use { it.write(bytes); it.flush() }
                check(temporary.renameTo(destination)) { "Не удалось сохранить копию фотографии" }
            } finally { temporary.delete() }
        }
    }

    /** A bounded, upright copy without EXIF metadata goes to the recognition model. Original stays intact. */
    suspend fun recognitionImage(owner: String, photo: NutritionPhoto): JSONObject = withContext(Dispatchers.IO) {
        val bytes = original(owner, photo)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }))
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> preScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> preScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { preScale(-1f, 1f); postRotate(90f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { preScale(-1f, 1f); postRotate(270f) }
            }
        }
        val upright = if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        val out = ByteArrayOutputStream()
        check(upright.compress(Bitmap.CompressFormat.JPEG, 88, out))
        if (upright !== bitmap) upright.recycle()
        bitmap.recycle()
        val encoded = out.toByteArray()
        require(encoded.size <= 3 * 1024 * 1024) { "Фотография слишком сложная: выберите меньший снимок" }
        JSONObject().put("mimeType", "image/jpeg").put("data", Base64.encodeToString(encoded, Base64.NO_WRAP))
    }

    private fun file(owner: String, photo: NutritionPhoto): File {
        require(photo.id.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) { "Недопустимый идентификатор фотографии" }
        val extension = when (photo.mimeType) {
            "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/webp" -> "webp"
            else -> throw IllegalArgumentException("Поддерживаются JPEG, PNG и WebP")
        }
        val ownerDirectory = sha256(owner.toByteArray()).take(32)
        val directory = File(context.filesDir, "nutrition/$ownerDirectory/photos")
        check(directory.isDirectory || directory.mkdirs())
        return File(directory, "${photo.id}.$extension")
    }

    companion object {
        const val MAX_ORIGINAL_BYTES = 20 * 1024 * 1024
        fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        private fun validateImage(bytes: ByteArray): String {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 100_000_000) { "Некорректное изображение" }
            return bounds.outMimeType.also { require(it in setOf("image/jpeg", "image/png", "image/webp")) { "Поддерживаются JPEG, PNG и WebP" } }
        }
    }
}
