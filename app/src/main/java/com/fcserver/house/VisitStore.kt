package com.fcserver.house

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.getStringOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal const val DRAFT = "draft"
internal const val QUEUED = "queued"
internal const val SENT = "sent"
internal const val FAILED = "failed"
internal const val CAPTURING = "capturing"
internal const val IMPORTING = "importing"
internal const val READY = "ready"
private const val EDIT_CONFLICT = "服务器记录已有更新，本机修改已保留"

internal fun newId() = UUID.randomUUID().toString().replace("-", "").take(24)
internal fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key)
internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal data class Visit(
    val id: String,
    val kind: String,
    val parent: String?,
    val payload: JSONObject,
    val state: String,
    val error: String?,
) {
    val fields: JSONObject get() = payload.getJSONObject("fields")
    val title: String get() = fields.string(if (kind == "community") "name" else "title")
    val answers: JSONArray get() = payload.getJSONArray("answers")
    val editTarget: String get() = payload.string("edit_target")
    val photosOnly: Boolean get() = payload.optBoolean("photos_only")
    val canAddPhotos: Boolean get() = photosOnly || editTarget.isEmpty() || state == DRAFT
    val hasEditConflict: Boolean get() = state == FAILED && editTarget.isNotEmpty() && error == EDIT_CONFLICT

    fun changedFields(): JSONObject {
        val original = payload.optJSONObject("base_fields") ?: JSONObject()
        val changes = JSONObject()
        fields.keys().forEach { key ->
            if (key != "community_id" && fields.opt(key) != original.opt(key)) changes.put(key, fields.opt(key))
        }
        return changes
    }
}

internal data class Attachment(
    val id: String,
    val visit: String,
    val state: String,
    val error: String?,
)

internal class VisitStore private constructor(context: Context) :
    SQLiteOpenHelper(context, "visits.db", null, 1) {
    val changes = MutableStateFlow(0)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        db.execSQL(
            """CREATE TABLE visit (id TEXT PRIMARY KEY, kind TEXT NOT NULL, parent TEXT,
                payload TEXT NOT NULL, state TEXT NOT NULL, error TEXT, changed INTEGER NOT NULL)"""
        )
        db.execSQL(
            """CREATE TABLE photo (id TEXT PRIMARY KEY, visit TEXT NOT NULL REFERENCES visit(id),
                state TEXT NOT NULL, error TEXT, created INTEGER NOT NULL)"""
        )
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Missing migration from ${oldVersion} to ${newVersion}")

    private fun changed() = changes.update { it + 1 }

    fun setting(key: String): String = readableDatabase.query(
        "settings", arrayOf("value"), "key=?", arrayOf(key), null, null, null
    ).use { if (it.moveToFirst()) it.getString(0) else "" }

    fun set(key: String, value: String) {
        writableDatabase.insertWithOnConflict("settings", null, ContentValues().apply {
            put("key", key)
            put("value", value)
        }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
        changed()
    }

    fun snapshotTag(): String = if (setting("snapshot").isNotEmpty()) setting("snapshot_etag") else ""

    @Synchronized
    fun activateServer() {
        if (setting("server") == SERVER_ORIGIN) return
        set("snapshot", "")
        set("snapshot_etag", "")
        set("sync_error", "")
        set("last_pull", "")
        set("last_upload", "")
        set("upload_access", "")
        set("server", SERVER_ORIGIN)
    }

    fun saveSnapshot(snapshot: ServerSnapshot) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            snapshot.data?.let {
                set("snapshot", it.toString())
                set("snapshot_etag", snapshot.etag.orEmpty())
            }
            set("last_pull", System.currentTimeMillis().toString())
            set("upload_access", if (snapshot.acceptsUploads) "available" else "pending_deploy")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
    }

    fun bindServer(): Boolean {
        val origin = setting("bound_server")
        if (origin.isNotEmpty() && origin != SERVER_ORIGIN) return false
        if (origin.isEmpty()) set("bound_server", SERVER_ORIGIN)
        return true
    }

    fun visits(): List<Visit> = queryVisits(null, null, "changed DESC")

    fun queued(): List<Visit> = queryVisits(
        "state=?", arrayOf(QUEUED), "CASE kind WHEN 'community' THEN 0 ELSE 1 END, changed"
    )

    fun visit(id: String): Visit? = queryVisits("id=?", arrayOf(id), null).firstOrNull()

    fun photoVisit(kind: String, target: String, title: String): String {
        visit(target)?.let { return it.id }
        val existing = visits().firstOrNull { it.kind == kind && it.photosOnly && it.editTarget == target }
        if (existing != null) return existing.id
        val id = newId()
        val fields = JSONObject().put(if (kind == "community") "name" else "title", title)
        val payload = JSONObject().put("fields", fields).put("answers", JSONArray())
            .put("edit_target", target).put("photos_only", true)
        writableDatabase.insertOrThrow("visit", null, ContentValues().apply {
            put("id", id)
            put("kind", kind)
            put("payload", payload.toString())
            put("state", SENT)
            put("changed", System.currentTimeMillis())
        })
        changed()
        return id
    }

    private fun queryVisits(where: String?, args: Array<String>?, order: String?): List<Visit> =
        readableDatabase.query(
            "visit", arrayOf("id", "kind", "parent", "payload", "state", "error"),
            where, args, null, null, order
        ).use { cursor ->
            cursor.readAll {
                Visit(getString(0), getString(1), getStringOrNull(2), JSONObject(getString(3)),
                    getString(4), getStringOrNull(5))
            }
        }

    fun create(kind: String, parent: String?, source: JSONObject? = null): String {
        val id = newId()
        val fields = source?.let(::editableFields) ?: JSONObject()
        if (parent != null) fields.put("community_id", parent)
        val payload = JSONObject().put("fields", fields).put("answers", JSONArray())
        if (source != null) {
            payload.put("edit_target", source.string("id"))
                .put("base_updated_at", source.opt("updated_at") ?: JSONObject.NULL)
                .put("base_fields", JSONObject(fields.toString()))
        }
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.insertOrThrow("visit", null, ContentValues().apply {
                put("id", id)
                put("kind", kind)
                put("parent", parent)
                put("payload", payload.toString())
                put("state", DRAFT)
                put("changed", System.currentTimeMillis())
            })
            set("active", id)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
        return id
    }

    fun rebaseEdit(id: String, latest: JSONObject) {
        val visit = checkNotNull(visit(id))
        check(visit.hasEditConflict && visit.editTarget == latest.string("id"))
        val fields = editableFields(latest)
        val original = JSONObject(fields.toString())
        val changes = visit.changedFields()
        changes.keys().forEach { key -> fields.put(key, changes.opt(key)) }
        visit.payload.put("fields", fields).put("base_fields", original)
            .put("base_updated_at", latest.opt("updated_at") ?: JSONObject.NULL)
            .put("review_conflict", true)
        val db = writableDatabase
        db.beginTransaction()
        try {
            check(db.update("visit", ContentValues().apply {
                put("payload", visit.payload.toString())
                put("parent", latest.string("community_id").ifBlank { null })
                put("state", DRAFT)
                putNull("error")
                put("changed", System.currentTimeMillis())
            }, "id=? AND state=?", arrayOf(id, FAILED)) == 1)
            set("active", id)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
    }

    private fun editableFields(source: JSONObject): JSONObject {
        val fields = JSONObject()
        val reserved = setOf("id", "created_at", "updated_at", "photos", "listings", "score_avg", "score_detail", "photo_count", "listing_count")
        source.keys().forEach { key ->
            val value = source.opt(key)
            if (key !in reserved && !key.startsWith("_") &&
                (value is String || value is Number || value is Boolean)
            ) fields.put(key, value)
        }
        return fields
    }

    fun edit(id: String, change: (Visit) -> Unit) {
        val draft = checkNotNull(visit(id))
        check(draft.state == DRAFT)
        change(draft)
        check(writableDatabase.update("visit", ContentValues().apply {
            put("payload", draft.payload.toString())
            put("changed", System.currentTimeMillis())
        }, "id=? AND state=?", arrayOf(id, DRAFT)) == 1)
        changed()
    }

    fun queue(id: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            visitState(id, QUEUED)
            if (setting("active") == id) set("active", "")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
    }

    fun discard(id: String): List<Attachment> {
        val db = writableDatabase
        val attachments: List<Attachment>
        db.beginTransaction()
        try {
            check(queryVisits("parent=?", arrayOf(id), null).isEmpty()) { "请先处理此小区下的房源草稿" }
            attachments = photos(id)
            db.delete("photo", "visit=?", arrayOf(id))
            check(db.delete("visit", "id=? AND state=?", arrayOf(id, DRAFT)) == 1)
            if (setting("active") == id) set("active", "")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        changed()
        return attachments
    }

    fun visitState(id: String, state: String, error: String? = null) =
        updateState("visit", id, state, error)

    fun photoState(id: String, state: String, error: String? = null) =
        updateState("photo", id, state, error)

    private fun updateState(table: String, id: String, state: String, error: String?) {
        check(writableDatabase.update(table, ContentValues().apply {
            put("state", state)
            put("error", error)
        }, "id=?", arrayOf(id)) == 1)
        changed()
    }

    fun addPhoto(id: String, visit: String, state: String) {
        writableDatabase.insertOrThrow("photo", null, ContentValues().apply {
            put("id", id)
            put("visit", visit)
            put("state", state)
            put("created", System.currentTimeMillis())
        })
        changed()
    }

    fun deletePhoto(id: String) {
        writableDatabase.delete("photo", "id=?", arrayOf(id))
        changed()
    }

    fun photos(visit: String? = null): List<Attachment> = readableDatabase.query(
        "photo", arrayOf("id", "visit", "state", "error"),
        visit?.let { "visit=?" }, visit?.let { arrayOf(it) }, null, null, "created"
    ).use { cursor ->
        cursor.readAll { Attachment(getString(0), getString(1), getString(2), getStringOrNull(3)) }
    }

    private inline fun <T> Cursor.readAll(row: Cursor.() -> T): List<T> = buildList {
        while (moveToNext()) add(row())
    }

    companion object {
        @Volatile private var instance: VisitStore? = null

        fun get(context: Context): VisitStore = instance ?: synchronized(this) {
            instance ?: VisitStore(context.applicationContext).also { instance = it }
        }
    }
}
