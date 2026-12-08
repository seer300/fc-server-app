package com.fcserver.house

import android.app.DatePickerDialog
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate

private data class Choice(val label: String, val value: String)
private data class Field(val key: String, val label: String, val type: String = "text", val options: List<Choice> = emptyList())

@Composable
internal fun VisitEditor(
    state: VisitScreenState,
    visit: Visit,
    model: VisitModel,
    pendingWrites: Int,
    localError: Boolean,
    takePhoto: () -> Unit,
    choosePhotos: () -> Unit,
    modifier: Modifier,
) {
    val editing = visit.state == DRAFT
    val photos = state.photos.filter { it.visit == visit.id }
    val recent = if (visit.state == SENT) state.records(visit.kind)
        .firstOrNull { it.string("id") == visit.editTarget.ifEmpty { visit.id } } else null
    val fields = if (visit.photosOnly) emptyList() else editorFields(state, visit.kind)
    val questions = if (visit.editTarget.isEmpty()) state.questions(visit.kind) else emptyList()
    val reviewingFields = editing && visit.payload.optBoolean("review_conflict")
    val changedFields = if (reviewingFields) visit.changedFields() else null
    var expandedChecklist by remember(visit.id) { mutableStateOf(true) }
    var submitting by remember(visit.id) { mutableStateOf(false) }
    var discarding by remember(visit.id) { mutableStateOf(false) }
    var reviewing by remember(visit.id) { mutableStateOf(false) }
    var deleting by remember(visit.id) { mutableStateOf<Attachment?>(null) }

    LazyColumn(
        modifier, contentPadding = PagePadding,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            val parent = state.communityName(visit.parent)
            if (parent.isNotBlank()) Text(parent, style = MaterialTheme.typography.titleMedium)
            val status = when {
                editing && localError -> "有修改未能保存，请重新填写相应字段"
                editing && pendingWrites > 0 -> "正在保存到手机…"
                editing && photos.any { it.state == IMPORTING } -> "正在导入照片…"
                else -> statusText(visit, photos)
            }
            Text(
                status,
                style = MaterialTheme.typography.bodyMedium,
                color = if (editing && localError) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
            )
            visit.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
        items(fields, key = { "field:${visit.id}:${it.key}" }) { field ->
            val value = (recent ?: visit.fields).string(field.key)
            if (editing) {
                Column {
                    EditorField(field, value) { model.field(visit.id, field.key, it) }
                    if (changedFields?.has(field.key) == true) {
                        val serverValue = visit.payload.optJSONObject("base_fields")?.string(field.key).orEmpty()
                        Text(
                            "Web 当前值：${serverValue.ifBlank { "空" }}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(start = 12.dp, top = 4.dp),
                        )
                    }
                }
            } else if (value.isNotBlank()) {
                Column {
                    Text(field.label, style = MaterialTheme.typography.labelLarge)
                    Text(value)
                }
            }
        }
        if (visit.editTarget.isEmpty()) item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("看房检查表", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (questions.isNotEmpty()) {
                    TextButton(onClick = { expandedChecklist = !expandedChecklist }) {
                        Text(if (expandedChecklist) "收起" else "展开")
                    }
                }
            }
            if (editing && questions.isEmpty()) Text("同步后可使用 Web 端配置的检查表。")
        }
        if (expandedChecklist) items(questions, key = { "question:${visit.id}:${it.string("id")}" }) { question ->
            val id = question.string("id")
            val answer = visit.answers.objects().firstOrNull { it.string("question_id") == id }
            if (editing || answer != null) {
                Card(Modifier.fillMaxWidth(), shape = CardShape, colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(question.string("question_text"), style = MaterialTheme.typography.titleMedium)
                        val option = answer?.optJSONObject("option")
                        val note = answer?.string("note").orEmpty()
                        if (editing) {
                            val choices = choices(question)
                            if (choices.isNotEmpty()) {
                                ChoiceInput("选择答案", choices, option?.string("value").orEmpty()) { choice ->
                                    val value = JSONObject()
                                    if (choice != null) value.put("label", choice.label).put("value", choice.value)
                                    model.answer(visit.id, id, option = value)
                                }
                            }
                            TextInput("补充说明", note, multiline = true) { model.answer(visit.id, id, note = it) }
                        } else {
                            option?.let { Text(it.string("label")) }
                            if (note.isNotBlank()) Text(note)
                        }
                    }
                }
            }
        }

        item { SectionTitle("现场照片") }
        if (editing) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = takePhoto, modifier = Modifier.weight(1f)) { Text("拍照") }
                OutlinedButton(onClick = choosePhotos, modifier = Modifier.weight(1f)) { Text("选照片") }
            }
        }
        items(photos, key = { "photo:${it.id}" }) { photo ->
            val remove: (() -> Unit)? = if (photo.state == CAPTURING || (editing && photo.state != IMPORTING)) {
                { deleting = photo }
            } else null
            PhotoRow(photo, editing, model, remove)
        }
        item {
            if (editing) {
                Button(
                    onClick = { submitting = true },
                    enabled = (visit.kind == "listing" || visit.title.isNotBlank()) && pendingWrites == 0 && !localError &&
                        photos.none { it.state == CAPTURING || it.state == IMPORTING },
                    modifier = Modifier.fillMaxWidth(),
                    shape = ButtonShape,
                ) { Text("保存并同步") }
                Text("可离线提交，联网后自动发送。提交后可在电脑上继续整理。")
                TextButton(onClick = { discarding = true }) { Text("删除草稿") }
            } else if (visit.hasEditConflict) {
                Button(onClick = { reviewing = true }, modifier = Modifier.fillMaxWidth()) { Text("核对冲突并继续编辑") }
            } else if (visit.state == FAILED || photos.any { it.state == FAILED }) {
                Button(onClick = { model.retry(visit.id) }, modifier = Modifier.fillMaxWidth()) { Text("重试同步") }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
    if (submitting) AlertDialog(
        onDismissRequest = { submitting = false },
        title = { Text("提交这条记录？") },
        text = { Text("记录会保存在手机上，联网后同步到 Web。想继续现场填写，可以先留在草稿。") },
        confirmButton = {
            TextButton(onClick = { submitting = false; model.submit(visit.id) }) { Text("提交") }
        },
        dismissButton = { TextButton(onClick = { submitting = false }) { Text("继续填写") } },
    )
    if (discarding) AlertDialog(
        onDismissRequest = { discarding = false },
        title = { Text("删除这份草稿？") },
        text = { Text("这份草稿和关联照片将从手机移除。") },
        confirmButton = {
            TextButton(onClick = { discarding = false; model.discard(visit.id) }) { Text("删除") }
        },
        dismissButton = { TextButton(onClick = { discarding = false }) { Text("保留") } },
    )
    if (reviewing) AlertDialog(
        onDismissRequest = { reviewing = false },
        title = { Text("载入最新记录？") },
        text = { Text("联网载入 Web 最新数据，保留你改过的字段和拍摄的照片。你可以检查草稿后再提交。") },
        confirmButton = {
            TextButton(onClick = { reviewing = false; model.reviewConflict(visit.id) }) { Text("载入并核对") }
        },
        dismissButton = { TextButton(onClick = { reviewing = false }) { Text("取消") } },
    )
    deleting?.let { photo ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(if (photo.state == CAPTURING) "取消这次拍照？" else "移除这张照片？") },
            confirmButton = {
                TextButton(onClick = { deleting = null; model.deleteAttachment(photo) }) { Text("确认") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("返回") } },
        )
    }
}

private fun editorFields(state: VisitScreenState, kind: String): List<Field> {
    val basic = if (kind == "community") {
        listOf(Field("name", "小区名称"), Field("district", "区域"), Field("address", "地址"))
    } else {
        listOf(Field("title", "房源标题"), Field("share_url", "房源链接"))
    }
    val template = state.template(kind).map {
        Field(it.string("field_key"), it.string("field_label"), it.string("field_type"), choices(it))
    }.ifEmpty {
        if (kind == "listing") listOf(Field("price", "总价（万）", "number"), Field("area", "面积（㎡）", "number"), Field("rooms", "户型"))
        else emptyList()
    }
    val excluded = basic.map(Field::key).toSet() + setOf("notes", "community_id", "photos", "id", "created_at", "updated_at", "score_avg", "listings")
    return basic + template.filter { it.key.isNotEmpty() && it.key !in excluded }.distinctBy(Field::key) +
        Field("notes", "备注", "textarea")
}

private fun choices(container: JSONObject): List<Choice> = container.optJSONArray("options").objects().mapNotNull {
    val label = it.string("label").ifBlank { it.string("value") }
    val value = it.string("value").ifBlank { label }
    if (value.isBlank()) null else Choice(label, value)
}

@Composable
private fun EditorField(field: Field, value: String, edit: (String) -> Unit) {
    when {
        field.type == "select" && field.options.isNotEmpty() ->
            ChoiceInput(field.label, field.options, value) { edit(it?.value.orEmpty()) }
        field.type == "date" -> {
            val context = LocalContext.current
            OutlinedButton(onClick = {
                val date = runCatching { LocalDate.parse(value) }.getOrElse { LocalDate.now() }
                DatePickerDialog(context, { _, year, month, day ->
                    edit(LocalDate.of(year, month + 1, day).toString())
                }, date.year, date.monthValue - 1, date.dayOfMonth).show()
            }, modifier = Modifier.fillMaxWidth()) { Text(value.ifBlank { "选择${field.label}" }) }
        }
        else -> TextInput(
            field.label, value, multiline = field.type == "textarea",
            keyboard = if (field.type == "number") KeyboardType.Decimal else KeyboardType.Text,
            change = edit,
        )
    }
}

@Composable
private fun TextInput(
    label: String,
    saved: String,
    multiline: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    change: (String) -> Unit,
) {
    var text by remember { mutableStateOf(saved) }
    TextField(
        value = text, onValueChange = { text = it; change(it) },
        label = { Text(label) }, singleLine = !multiline, minLines = if (multiline) 2 else 1,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.White, unfocusedContainerColor = Color.White,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun ChoiceInput(label: String, options: List<Choice>, saved: String, select: (Choice?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            val value = options.firstOrNull { it.value == saved }?.label ?: saved
            Text(if (value.isEmpty()) label else "$label · $value")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option.label) }, onClick = { expanded = false; select(option) })
            }
            if (saved.isNotEmpty()) {
                DropdownMenuItem(text = { Text("清除") }, onClick = { expanded = false; select(null) })
            }
        }
    }
}

@Composable
internal fun PhotoRow(photo: Attachment, editing: Boolean, model: VisitModel, onRemove: (() -> Unit)?) {
    var bitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(photo.id, photo.state) {
        bitmap = if (photo.state in setOf(READY, FAILED, SENT)) withContext(Dispatchers.IO) {
            runCatching { model.files.thumbnail(photo.id) }.getOrNull()
        } else null
    }
    var preview by remember(photo.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            bitmap?.let {
                Image(
                    it.asImageBitmap(), contentDescription = "查看照片", contentScale = ContentScale.Crop,
                    modifier = Modifier.size(60.dp).clickable { preview = true },
                )
            }
            Column(Modifier.weight(1f)) {
                Text(when (photo.state) {
                    CAPTURING -> "拍照未确认"
                    IMPORTING -> "正在导入"
                    SENT -> "已上传"
                    FAILED -> "上传失败"
                    else -> if (editing) "已保存到手机" else "等待上传"
                })
                photo.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            if (photo.state == CAPTURING) {
                TextButton(onClick = { model.recoverCamera(photo.id) }) { Text("恢复") }
            }
            if (onRemove != null) {
                TextButton(onClick = onRemove) { Text(if (photo.state == CAPTURING) "取消" else "移除") }
            }
        }
    }
    if (preview) {
        var full by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(photo.id) {
            full = withContext(Dispatchers.IO) { runCatching { model.files.preview(photo.id) }.getOrNull() }
        }
        AlertDialog(
            onDismissRequest = { preview = false },
            text = {
                (full ?: bitmap)?.let {
                    Image(it.asImageBitmap(), contentDescription = "现场照片", modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { preview = false }) { Text("关闭") } },
        )
    }
}
