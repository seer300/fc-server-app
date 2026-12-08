package com.fcserver.house

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

internal const val SERVER_ORIGIN = "http://47.108.252.203:5173"
internal const val SYNC_WORK = "visit-sync"

internal fun requestSync(context: Context) {
    val work = OneTimeWorkRequestBuilder<VisitSync>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
        .build()
    WorkManager.getInstance(context).enqueueUniqueWork(
        SYNC_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, work
    )
}

class VisitSync(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = VisitStore.get(applicationContext)
        store.activateServer()
        val api = VisitApi()
        val files = VisitPhotos(applicationContext)
        var retry = false
        val visits = store.queued()
        val initialSnapshot = try {
            api.snapshot(store.snapshotTag())
        } catch (error: IOException) {
            store.set("sync_error", error.message ?: "无法连接服务器")
            return@withContext if (error.isTemporary()) Result.retry() else Result.success()
        }
        store.saveSnapshot(initialSnapshot)
        store.set("sync_error", "")
        val photos = store.photos().filter { it.state == READY }
        if (!initialSnapshot.acceptsUploads) return@withContext Result.success()
        if (visits.isEmpty() && photos.none { store.visit(it.visit)?.state == SENT }) {
            return@withContext Result.success()
        }
        if (!store.bindServer()) {
            store.set("sync_error", "手机上的旧记录曾绑定其他服务器，已保留在本机")
            return@withContext Result.success()
        }

        for (visit in visits) {
            val parent = visit.parent?.let(store::visit)
            if (parent != null && parent.state != SENT) continue
            try {
                api.save(visit)
                store.visitState(visit.id, SENT)
                store.set("last_upload", System.currentTimeMillis().toString())
            } catch (error: IOException) {
                if (error.isTemporary()) {
                    retry = true
                    store.set("sync_error", "记录上传中断，将自动重试")
                }
                else store.visitState(visit.id, FAILED, error.message)
            }
        }

        for (item in photos) {
            val visit = store.visit(item.visit) ?: continue
            if (visit.state != SENT) continue
            try {
                api.photo(visit, item, files.photo(item.id))
                store.photoState(item.id, SENT)
                store.set("last_upload", System.currentTimeMillis().toString())
            } catch (error: IOException) {
                if (error.isTemporary()) {
                    retry = true
                    store.set("sync_error", "照片上传中断，将自动重试")
                }
                else store.photoState(item.id, FAILED, error.message)
            }
        }

        try {
            store.saveSnapshot(api.snapshot(store.snapshotTag()))
        } catch (error: IOException) {
            store.set("sync_error", error.message ?: "无法连接服务器")
            if (error.isTemporary()) retry = true
        }
        if (retry) Result.retry() else Result.success()
    }
}

private fun IOException.isTemporary() =
    this !is ServerError || status == 408 || status == 429 || status >= 500

private class ServerError(val status: Int, message: String) : IOException(message)

internal data class ServerSnapshot(val data: JSONObject?, val acceptsUploads: Boolean, val etag: String? = null)
private data class ApiResponse(val status: Int, val content: String, val etag: String?)

internal class VisitApi {
    suspend fun snapshot(etag: String): ServerSnapshot {
        val response = try {
            request("/api/mobile/snapshot", "GET", etag = etag)
        } catch (error: ServerError) {
            if (error.status != 404) throw error
            return ServerSnapshot(readWebData(), false)
        }
        if (response.status == 304) return ServerSnapshot(null, true)
        val data = json { JSONObject(response.content) }
        if (data.optJSONArray("communities") == null || data.optJSONArray("listings") == null ||
            data.optJSONObject("fields") == null || data.optJSONObject("questions") == null
        ) throw ServerError(422, "服务器返回的数据格式不兼容")
        return ServerSnapshot(data, true, response.etag)
    }

    private suspend fun readWebData(): JSONObject = coroutineScope {
        val communities = async(Dispatchers.IO) { arrayResponse("/api/community") }
        val listings = async(Dispatchers.IO) { arrayResponse("/api/listing") }
        val kinds = listOf("community", "listing")
        val fields = kinds.associateWith { kind ->
            async(Dispatchers.IO) { arrayResponse("/api/field-template?target_type=$kind") }
        }
        val questions = kinds.associateWith { kind ->
            async(Dispatchers.IO) { arrayResponse("/api/qa/questions?target_type=$kind") }
        }
        val fieldData = JSONObject()
        val questionData = JSONObject()
        for (kind in kinds) {
            fieldData.put(kind, fields.getValue(kind).await())
            questionData.put(kind, questions.getValue(kind).await())
        }
        JSONObject().put("communities", communities.await()).put("listings", listings.await())
            .put("fields", fieldData).put("questions", questionData)
    }

    fun detail(kind: String, id: String): JSONObject = objectResponse("/api/$kind/$id", "GET")

    fun save(visit: Visit) {
        val target = visit.editTarget.ifEmpty { visit.id }
        val path = if (visit.editTarget.isEmpty()) "/api/mobile/records/${visit.kind}/$target"
            else "/api/mobile/edits/${visit.kind}/$target/${visit.id}"
        val payload = if (visit.editTarget.isEmpty()) visit.payload else {
            val changedFields = visit.changedFields()
            val original = visit.payload.optJSONObject("base_fields")
            val baseFields = JSONObject()
            changedFields.keys().forEach { key -> baseFields.put(key, original?.opt(key) ?: JSONObject.NULL) }
            JSONObject().put("fields", changedFields).put("base_fields", baseFields)
                .put("base_updated_at", visit.payload.opt("base_updated_at") ?: JSONObject.NULL)
        }
        val data = payload.toString().toByteArray(Charsets.UTF_8)
        val result = objectResponse(path, "PUT") {
            setRequestProperty("Content-Type", "application/json")
            setFixedLengthStreamingMode(data.size)
            outputStream.use { it.write(data) }
        }
        if (result.string("id") != target) throw ServerError(422, "服务器未确认记录保存")
    }

    fun photo(visit: Visit, photo: Attachment, file: File) {
        if (!file.isFile) throw ServerError(422, "手机上的照片文件已丢失")
        val boundary = "visit-${UUID.randomUUID()}"
        val prefix = buildString {
            append("--$boundary\r\nContent-Disposition: form-data; name=\"target_type\"\r\n\r\n${visit.kind}\r\n")
            append("--$boundary\r\nContent-Disposition: form-data; name=\"target_id\"\r\n\r\n${visit.editTarget.ifEmpty { visit.id }}\r\n")
            append("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"photo.jpg\"\r\n")
            append("Content-Type: image/jpeg\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        val suffix = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val result = objectResponse("/api/mobile/photos/${photo.id}", "PUT") {
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setFixedLengthStreamingMode(prefix.size + file.length() + suffix.size)
            outputStream.use { output ->
                output.write(prefix)
                file.inputStream().use { it.copyTo(output) }
                output.write(suffix)
            }
        }
        if (result.string("id") != photo.id) throw ServerError(422, "服务器未确认照片上传")
    }

    private fun arrayResponse(path: String): JSONArray = json { JSONArray(request(path, "GET").content) }

    private fun objectResponse(
        path: String,
        method: String,
        body: (HttpURLConnection.() -> Unit)? = null,
    ): JSONObject = json { JSONObject(request(path, method, body = body).content) }

    private inline fun <T> json(parse: () -> T): T = try {
        parse()
    } catch (_: JSONException) {
        throw ServerError(422, "服务器返回的内容不是预期的 JSON 数据")
    }

    private fun request(
        path: String,
        method: String,
        etag: String = "",
        body: (HttpURLConnection.() -> Unit)? = null,
    ): ApiResponse {
        val connection = URL("$SERVER_ORIGIN$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 12_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            if (etag.isNotEmpty()) connection.setRequestProperty("If-None-Match", etag)
            if (body != null) {
                connection.doOutput = true
                connection.body()
            }
            val status = connection.responseCode
            val responseTag = connection.getHeaderField("ETag")
            if (status == 304 && etag.isNotEmpty()) return ApiResponse(status, "", responseTag)
            if (status !in 200..299) {
                val detail = connection.errorStream?.bufferedReader(Charsets.UTF_8)?.use { stream ->
                    val buffer = CharArray(1024)
                    val length = stream.read(buffer)
                    if (length > 0) {
                        runCatching { JSONObject(String(buffer, 0, length)).opt("detail") }
                            .getOrNull() as? String
                    } else null
                }
                throw ServerError(status, when (status) {
                    404 -> detail ?: "服务器找不到该资源（HTTP 404）"
                    401, 403 -> "服务器拒绝访问（HTTP $status）"
                    else -> detail ?: "同步失败（HTTP $status）"
                })
            }
            val content = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return ApiResponse(status, content, responseTag)
        } finally {
            connection.disconnect()
        }
    }
}
