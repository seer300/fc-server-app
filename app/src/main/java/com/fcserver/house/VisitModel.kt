package com.fcserver.house

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class VisitScreenState(
    val loaded: Boolean = false,
    val visits: List<Visit> = emptyList(),
    val photos: List<Attachment> = emptyList(),
    val active: String = "",
    val syncError: String = "",
    val lastPull: Long? = null,
    val lastUpload: Long? = null,
    val pendingDeployment: Boolean = false,
    val snapshot: JSONObject = JSONObject(),
) {
    fun records(kind: String) = snapshot.optJSONArray(if (kind == "community") "communities" else "listings").objects()
    fun visibleRecords(kind: String): List<JSONObject> {
        val remote = records(kind)
        val remoteIds = remote.mapTo(hashSetOf()) { it.string("id") }
        val local = visits.filter { it.kind == kind && it.editTarget.isEmpty() && it.id !in remoteIds && it.state != SENT }
        return local.map { visit ->
            JSONObject(visit.fields.toString()).put("id", visit.id)
                .put("photo_count", photos.count { it.visit == visit.id && it.state !in setOf(CAPTURING, IMPORTING) })
                .put("listing_count", visits.count { it.parent == visit.id })
        } + remote
    }
    fun template(kind: String) = snapshot.optJSONObject("fields")?.optJSONArray(kind).objects()
    fun questions(kind: String) = snapshot.optJSONObject("questions")?.optJSONArray(kind).objects()
    fun communityName(id: String?) = records("community").firstOrNull { it.string("id") == id }?.string("name")
        ?: visits.firstOrNull { it.id == id }?.title.orEmpty()
}

internal class VisitModel(application: Application) : AndroidViewModel(application) {
    private val store = VisitStore.get(application)
    val files = VisitPhotos(application)
    val state = MutableStateFlow(VisitScreenState())
    val pendingWrites = MutableStateFlow(0)
    val failedWrites = MutableStateFlow<Set<Pair<String, String>>>(emptySet())
    val messages = Channel<String>(Channel.BUFFERED)
    val syncWork = WorkManager.getInstance(application).getWorkInfosForUniqueWorkFlow(SYNC_WORK)
    private val commands = Channel<() -> Unit>(Channel.UNLIMITED)
    private var pickerOpen = false
    private var cachedSnapshot = ""
    private var snapshot = JSONObject()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            store.activateServer()
            store.changes.collect {
                val raw = store.setting("snapshot")
                if (raw != cachedSnapshot) {
                    cachedSnapshot = raw
                    snapshot = if (raw.isEmpty()) JSONObject() else JSONObject(raw)
                }
                state.value = VisitScreenState(
                    loaded = true, visits = store.visits(), photos = store.photos(), active = store.setting("active"),
                    syncError = store.setting("sync_error"), lastPull = store.setting("last_pull").toLongOrNull(),
                    lastUpload = store.setting("last_upload").toLongOrNull(),
                    pendingDeployment = store.setting("upload_access") == "pending_deploy", snapshot = snapshot
                )
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            for (command in commands) {
                try {
                    command()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    messages.trySend(error.message ?: "操作失败，请重试")
                }
            }
        }
        act {
            store.photos().filter { it.state == IMPORTING }.forEach { photo ->
                if (files.photo(photo.id).isFile) store.photoState(photo.id, READY)
                else {
                    files.clearImport(photo.id)
                    store.deletePhoto(photo.id)
                    messages.trySend("有照片未导入完成，请重新选择")
                }
            }
            sync()
        }
    }

    private fun act(command: () -> Unit) {
        commands.trySend(command)
    }

    fun create(kind: String, parent: String? = null) = act { store.create(kind, parent) }

    fun editExisting(kind: String, source: JSONObject) = act {
        val target = source.string("id")
        val previous = store.visits().firstOrNull { it.kind == kind && it.editTarget == target && it.state != SENT }
        if (previous != null) store.set("active", previous.id)
        else store.create(kind, source.string("community_id").ifBlank { null }, source)
    }

    fun open(id: String) = act { store.set("active", id) }

    fun close() = open("")

    fun discard(id: String) = act {
        store.discard(id).forEach { photos -> clearAttachmentFiles(photos.id) }
        failedWrites.update { failures -> failures.filterNot { it.first == id }.toSet() }
    }

    private fun saveEdit(id: String, field: String, command: () -> Unit) {
        val key = id to field
        pendingWrites.update { it + 1 }
        act {
            try {
                command()
                failedWrites.update { it - key }
            } catch (error: Exception) {
                failedWrites.update { it + key }
                throw error
            } finally {
                pendingWrites.update { it - 1 }
            }
        }
    }

    fun field(id: String, key: String, value: Any) = saveEdit(id, "field:$key") {
        store.edit(id) { it.fields.put(key, value) }
    }

    fun answer(id: String, question: String, option: JSONObject? = null, note: String? = null) =
        saveEdit(id, "answer:$question:${if (note != null) "note" else "option"}") {
            store.edit(id) { visit ->
                val answers = visit.answers
                val answer = answers.objects().firstOrNull { it.string("question_id") == question }
                    ?: JSONObject().put("question_id", question).also { answers.put(it) }
                if (option != null) answer.put("option", if (option.length() == 0) JSONObject.NULL else option)
                if (note != null) answer.put("note", note)
            }
        }

    fun submit(id: String) = act {
        val visit = checkNotNull(store.visit(id))
        check(visit.state == DRAFT)
        check(failedWrites.value.none { it.first == id }) { "有修改未能保存，请重新填写相应字段" }
        check(visit.kind == "listing" || visit.title.isNotBlank()) { "请先填写小区名称" }
        val parent = visit.parent?.let(store::visit)
        check(parent?.state != DRAFT) { "请先提交所属小区" }
        check(store.photos(id).none { it.state == CAPTURING || it.state == IMPORTING }) {
            "请先完成或取消照片导入"
        }
        store.queue(id)
        sync()
        messages.trySend("已保存到手机，已加入同步队列")
    }

    fun syncNow() = act { sync() }

    suspend fun cachedDetail(kind: String, id: String): JSONObject? = withContext(Dispatchers.IO) {
        store.setting("detail:$kind:$id").takeIf(String::isNotEmpty)?.let(::JSONObject)
    }

    suspend fun refreshDetail(kind: String, id: String): JSONObject? = withContext(Dispatchers.IO) {
        try {
            VisitApi().detail(kind, id).also { store.set("detail:$kind:$id", it.toString()) }
        } catch (_: java.io.IOException) {
            null
        }
    }

    fun retry(id: String) = act {
        val visit = checkNotNull(store.visit(id))
        if (visit.state == FAILED && !visit.hasEditConflict) store.visitState(id, QUEUED)
        store.photos(id).filter { it.state == FAILED }.forEach { store.photoState(it.id, READY) }
        sync()
    }

    fun reviewConflict(id: String) = act {
        val visit = checkNotNull(store.visit(id))
        check(visit.hasEditConflict)
        val latest = VisitApi().detail(visit.kind, visit.editTarget)
        store.rebaseEdit(id, latest)
        messages.trySend("已载入服务器最新数据并保留你的修改，请核对后重新保存")
    }

    private fun sync() = requestSync(getApplication())

    fun camera(visit: String, launch: (Uri) -> Unit) = act {
        startCamera(visit, launch)
    }

    fun quickCamera(kind: String, target: String, title: String, launch: (Uri) -> Unit) = act {
        startCamera(store.photoVisit(kind, target, title), launch)
    }

    private fun startCamera(visit: String, launch: (Uri) -> Unit) {
        check(store.visit(visit)?.canAddPhotos == true)
        check(store.photos().none { it.state == CAPTURING }) { "请先处理上一次拍照" }
        val id = newId()
        store.addPhoto(id, visit, CAPTURING)
        try {
            val uri = files.startCapture(id)
            viewModelScope.launch {
                try {
                    launch(uri)
                } catch (_: android.content.ActivityNotFoundException) {
                    cameraResult(false)
                    messages.trySend("手机上没有可用的系统相机，可改用选照片")
                } catch (_: SecurityException) {
                    cameraResult(false)
                    messages.trySend("无法打开系统相机")
                }
            }
        } catch (error: Exception) {
            removePhoto(id)
            throw error
        }
    }

    fun cameraResult(success: Boolean) = act {
        val item = store.photos().firstOrNull { it.state == CAPTURING } ?: return@act
        if (success) finishCamera(item.id, item.visit) else removePhoto(item.id)
    }

    fun recoverCamera(id: String) = act {
        val item = store.photos().firstOrNull { it.id == id && it.state == CAPTURING } ?: return@act
        finishCamera(item.id, item.visit)
    }

    private fun finishCamera(id: String, visit: String) {
        files.finishCapture(id)
        store.photoState(id, READY)
        files.clearCapture(id)
        photosSaved(visit)
    }

    fun choosePhotos(visit: String, launch: () -> Unit) = act {
        startPicker(visit, launch)
    }

    fun quickChoosePhotos(kind: String, target: String, title: String, launch: () -> Unit) = act {
        startPicker(store.photoVisit(kind, target, title), launch)
    }

    private fun startPicker(visit: String, launch: () -> Unit) {
        check(store.visit(visit)?.canAddPhotos == true)
        if (pickerOpen) return
        store.set("picking", visit)
        pickerOpen = true
        viewModelScope.launch {
            try {
                launch()
            } catch (_: android.content.ActivityNotFoundException) {
                galleryResult(emptyList())
                messages.trySend("手机上没有可用的照片选择器")
            }
        }
    }

    fun galleryResult(uris: List<Uri>) = act {
        pickerOpen = false
        val visit = store.setting("picking")
        store.set("picking", "")
        if (uris.isEmpty() || visit.isEmpty()) return@act
        check(store.visit(visit)?.canAddPhotos == true)
        if (uris.size > 12) messages.trySend("一次最多导入 12 张照片")
        var failed = 0
        for (uri in uris.take(12)) {
            val id = newId()
            store.addPhoto(id, visit, IMPORTING)
            try {
                files.import(id, uri)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                store.deletePhoto(id)
                failed++
                continue
            }
            store.photoState(id, READY)
        }
        if (failed < minOf(uris.size, 12)) photosSaved(visit)
        if (failed > 0) messages.trySend("$failed 张照片未导入，请确认照片已下载到手机后重试")
    }

    private fun photosSaved(visit: String) {
        if (store.visit(visit)?.state != DRAFT) {
            sync()
            messages.trySend("照片已保存在手机，将随记录同步")
        }
    }

    fun deleteAttachment(item: Attachment) = act {
        val current = store.photos(item.visit).firstOrNull { it.id == item.id } ?: return@act
        check(store.visit(item.visit)?.state == DRAFT || current.state == CAPTURING)
        removePhoto(item.id)
    }

    private fun removePhoto(id: String) {
        store.deletePhoto(id)
        clearAttachmentFiles(id)
    }

    private fun clearAttachmentFiles(id: String) {
        files.clearCapture(id)
        files.clearImport(id)
        files.photo(id).delete()
    }
}
