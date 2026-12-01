package com.fitnessapp.summary.nutrition

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class NutritionApi(
    baseUrl: String,
    private val token: suspend (String) -> String,
    private val requireOwner: (String) -> Unit
) {
    private val base = normalizeEndpoint(baseUrl)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(100, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .build()

    suspend fun sync(owner: String, body: JSONObject): JSONObject = request(owner, "/v1/sync", body)
    suspend fun recognize(owner: String, body: JSONObject): JSONObject = request(owner, "/v1/recognize", body)
    suspend fun archive(owner: String, body: JSONObject): JSONObject = request(owner, "/v1/photos/archive", body)
    suspend fun catalogStatus(owner: String): JSONObject = request(owner, "/v1/catalog/status")
    suspend fun foods(owner: String, query: String): List<FoodReference> {
        val url = (base + "/v1/foods").toHttpUrl().newBuilder().addQueryParameter("q", query)
            .addQueryParameter("limit", "30").build().toString()
        return NutritionJson.objects(request(owner, url, absolute = true).optJSONArray("foods")).map(NutritionJson::food)
    }

    private suspend fun request(owner: String, path: String, body: JSONObject? = null, absolute: Boolean = false): JSONObject {
        requireOwner(owner)
        val credential = token(owner)
        requireOwner(owner)
        return withContext(Dispatchers.IO) {
            requireOwner(owner)
            val builder = Request.Builder().url(if (absolute) path else base + path)
                .header("Authorization", "Bearer $credential").header("Accept", "application/json")
            if (body != null) builder.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            try {
                client.newCall(builder.build()).execute().use {
                    requireOwner(owner)
                    val stream = it.body?.byteStream() ?: throw NutritionFailure("empty_response", "Пустой ответ сервера", true)
                    val bytes = stream.readBytesBounded(MAX_RESPONSE_BYTES)
                    val json = try { JSONObject(bytes.toString(Charsets.UTF_8)) }
                        catch (_: Exception) { throw NutritionFailure("invalid_response", "Сервер вернул неподдерживаемый ответ", true) }
                    if (!it.isSuccessful) {
                        val error = json.optJSONObject("error")
                        val code = error?.optString("code")?.take(100)?.takeIf(String::isNotBlank) ?: "http_${it.code}"
                        val description = errorMessage(code, it.code)
                        throw NutritionFailure(code, description, it.code in setOf(408, 429, 500, 502, 503, 504) && code != "archive_not_configured")
                    }
                    requireOwner(owner)
                    json
                }
            } catch (e: java.io.IOException) {
                requireOwner(owner)
                throw NutritionFailure("network", "Сервер питания недоступен. Проверьте подключение к туннелю.", true)
            }
        }
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private fun errorMessage(code: String, status: Int): String = when (code) {
            "authentication_required", "invalid_token" -> "Сервер не подтвердил вход. Войдите в аккаунт повторно."
            "owner_not_allowed" -> "Этот аккаунт пока не подключён к серверу питания. Проверьте разрешённый аккаунт на сервере."
            "authentication_unavailable" -> "Сервер временно не может проверить вход. Повторим подключение позже."
            "recognition_busy" -> "Сейчас обрабатывается другая запись. Эта запись остаётся в очереди."
            "recognition_unavailable" -> "Распознавание на сервере временно недоступно. Запись сохранена; повторим позже."
            "recognition_invalid_result", "recognition_invalid_label" -> "Не удалось надёжно прочитать состав. Можно повторить распознавание или исправить запись вручную."
            "archive_not_configured" -> "Подключите архив Яндекс Диска на сервере. Оригиналы остаются на телефоне."
            "archive_authorization_required" -> "На сервере нужно обновить подключение к Яндекс Диску. Оригиналы остаются на телефоне."
            "archive_storage_full" -> "На Яндекс Диске закончилось место. Оригиналы остаются на телефоне."
            "archive_checksum_mismatch", "archive_file_conflict", "photo_checksum_mismatch" -> "Не удалось подтвердить целостность архива. Оригинал сохранён на телефоне."
            "archive_unavailable", "archive_pending_verification", "archive_invalid_response", "archive_invalid_provider_link" ->
                "Архив Яндекс Диска временно недоступен. Оригиналы сохранены на телефоне; проверка будет повторена."
            "images_too_large" -> "Фотографии слишком велики. Выберите меньше снимков и повторите распознавание."
            else -> when (status) {
                401 -> "Войдите в аккаунт повторно, чтобы подключиться к серверу питания."
                403 -> "Нет доступа к серверу питания для этого аккаунта."
                400, 422 -> "Сервер не принял данные записи. Проверьте состав, порции и настройки; локальные данные сохранены."
                409 -> "Версии данных различаются. Локальная запись сохранена; проверьте конфликт или повторите операцию."
                413 -> "Запрос слишком велик. Разделите данные на несколько записей."
                408, 429, 500, 502, 503, 504 -> "Сервер питания временно недоступен. Данные сохранены; повторим подключение позже."
                else -> "Сервер питания не выполнил запрос. Проверьте подключение и настройки сервера."
            }
        }

        fun normalizeEndpoint(value: String): String {
            val parsed = value.trim().trimEnd('/').toHttpUrl()
            require(parsed.scheme == "https") { "Адрес сервера должен начинаться с https://" }
            require(parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.query == null && parsed.fragment == null) {
                "Укажите адрес без пароля, параметров и фрагмента"
            }
            return parsed.toString().trimEnd('/')
        }
    }
}

internal fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
    val result = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(32 * 1024)
    var total = 0
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        total += count
        require(total <= limit) { "Слишком большой файл или ответ сервера" }
        result.write(buffer, 0, count)
    }
    return result.toByteArray()
}
