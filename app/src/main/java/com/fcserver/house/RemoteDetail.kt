package com.fcserver.house

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

@Composable
internal fun RemoteDetail(
    kind: String,
    summary: JSONObject,
    state: VisitScreenState,
    model: VisitModel,
    modifier: Modifier,
    openListing: (String) -> Unit,
    openCommunity: () -> Unit,
    openWeb: (String, String) -> Unit,
    edit: (JSONObject) -> Unit,
    localRecord: () -> Unit,
    addListing: () -> Unit,
    takePhoto: () -> Unit,
    pickPhotos: () -> Unit,
) {
    val id = summary.string("id")
    val community = kind == "community"
    val remote = state.records(kind).any { it.string("id") == id }
    val draft = state.visits.firstOrNull { it.id == id }
    val path = "/$kind/$id"
    var detail by remember(kind, id) { mutableStateOf<JSONObject?>(null) }
    LaunchedEffect(kind, id, remote, state.lastPull) {
        if (remote) {
            detail = detail ?: model.cachedDetail(kind, id)
            detail = model.refreshDetail(kind, id) ?: detail
        } else detail = null
    }
    val data = detail ?: summary
    val photos = data.optJSONArray("photos").objects()
    val relatedVisits = state.visits.filter { it.kind == kind && (it.id == id || it.editTarget == id) }
        .associateBy(Visit::id)
    val localPhotos = state.photos.filter { it.visit in relatedVisits && it.state != SENT }
    var removing by remember(id) { mutableStateOf<Attachment?>(null) }
    val listings = if (community) state.visibleRecords("listing").filter { it.string("community_id") == id } else emptyList()
    val context = LocalContext.current
    val fieldNames = linkedMapOf<String, String>()
    if (community) {
        fieldNames["district"] = "区域"
        fieldNames["address"] = "地址"
    }
    state.template(kind).forEach { fieldNames[it.string("field_key")] = it.string("field_label") }
    val reserved = setOf(
        "id", "name", "title", "score_avg", "score_detail", "created_at", "updated_at",
        "notes", "share_url", "photos", "listings", "listing_count", "photo_count", "community_id",
    )
    data.keys().forEach { if (it !in reserved) fieldNames.putIfAbsent(it, it) }
    val visibleFields = fieldNames.filter { (key, _) -> key == "district" || data.string(key).isNotBlank() }
    LazyColumn(modifier, contentPadding = PagePadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!remote && draft != null) item {
            Surface(color = Color.White, shape = CardShape) {
                SiteRow(statusText(draft, state.photos.filter { it.visit == id }), onClick = localRecord)
            }
        }
        if (community) item {
            Surface(color = Color.White, shape = CardShape) {
                Column {
                    val score = data.string("score_avg").let { if (it.isEmpty()) "未评分" else "$it 分" }
                    val scoreAction: (() -> Unit)? = if (remote) ({ openWeb("$path/score", "评分") }) else null
                    SiteRow("综合评分", value = score, onClick = scoreAction)
                    val scores = data.optJSONObject("score_detail")
                    scores?.keys()?.forEach { key ->
                        RowDivider()
                        SiteRow(key, value = "${scores.string(key)} 分")
                    }
                }
            }
        }
        val sharing = data.string("share_url")
        if (!community && sharing.isNotBlank()) item {
            Surface(color = Color.White, shape = CardShape) {
                SiteRow("APP 分享链接", sharing, "复制", onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("房源分享链接", sharing))
                })
            }
        }
        if (visibleFields.isNotEmpty()) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionTitle("基本信息")
                Surface(color = Color.White, shape = CardShape) {
                    Column {
                        visibleFields.entries.forEachIndexed { index, (key, label) ->
                            if (index > 0) RowDivider()
                            SiteRow(label, value = data.string(key).ifBlank { "—" })
                        }
                    }
                }
            }
        }
        if (data.string("notes").isNotBlank()) item {
            Surface(color = Color.White, shape = CardShape) { SiteRow("备注", data.string("notes")) }
        }
        item { SectionTitle(if (community) "小区照片" else "房屋照片") }
        if (photos.isNotEmpty()) item { RemoteGallery(photos, model.files) }
        else if (localPhotos.isEmpty()) item {
            Surface(color = Color.White, shape = CardShape) {
                EmptyMessage(if (data.optInt("photo_count") > 0) "联网后可查看服务器照片" else "暂无照片")
            }
        }
        items(localPhotos, key = { "photo:${it.id}" }) { photo ->
            val owner = relatedVisits.getValue(photo.visit)
            val editable = owner.state == DRAFT
            val remove: (() -> Unit)? = if (photo.state == CAPTURING || (editable && photo.state != IMPORTING)) {
                { removing = photo }
            } else null
            PhotoRow(photo, editable, model, remove)
            if (photo.state == FAILED) TextButton(onClick = { model.retry(owner.id) }) { Text("重试上传") }
        }

        if (community) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    SectionTitle("房源（${listings.size}）")
                    Button(onClick = addListing, shape = ButtonShape) { Text("＋ 添加房源") }
                }
            }
            if (listings.isEmpty()) item { EmptyMessage("暂无房源") }
            items(listings, key = { it.string("id") }) { listing ->
                Surface(color = Color.White, shape = CardShape) {
                    val info = listOf(
                        listing.string("price").takeIf { it.isNotBlank() }?.let { "$it 万" }.orEmpty(),
                        listing.string("area").takeIf { it.isNotBlank() }?.let { "$it ㎡" }.orEmpty(),
                        listing.string("rooms"),
                    ).filter(String::isNotBlank).joinToString(" · ")
                    SiteRow(listing.string("title").ifBlank { "房源" }, info, onClick = { openListing(listing.string("id")) })
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = takePhoto, shape = ButtonShape, modifier = Modifier.weight(1f)) { Text("拍照") }
                Button(onClick = pickPhotos, shape = ButtonShape, modifier = Modifier.weight(1f)) { Text("上传图片") }
            }
        }
        if (remote) item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (community) Button(
                    onClick = { openWeb("$path/score", "评分") }, shape = ButtonShape, modifier = Modifier.fillMaxWidth(),
                ) { Text("评分") }
                Button(
                    onClick = { openWeb("$path/qa", "看房问答") }, shape = ButtonShape, modifier = Modifier.fillMaxWidth(),
                ) { Text("看房问答") }
                OutlinedButton(
                    onClick = { edit(data) },
                    shape = ButtonShape, modifier = Modifier.fillMaxWidth(),
                ) { Text("编辑") }
                if (!community) OutlinedButton(
                    onClick = openCommunity, shape = ButtonShape, modifier = Modifier.fillMaxWidth(),
                ) { Text("所属小区") }
                TextButton(
                    onClick = { openWeb(path, if (community) "小区管理" else "房源管理") },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("管理服务器照片和记录", fontSize = 14.sp) }
            }
        }
    }
    removing?.let { photo ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(if (photo.state == CAPTURING) "取消这次拍照？" else "移除这张照片？") },
            confirmButton = {
                TextButton(onClick = { removing = null; model.deleteAttachment(photo) }) { Text("确认") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("返回") } },
        )
    }
}

@Composable
private fun RemoteGallery(photos: List<JSONObject>, files: VisitPhotos) {
    var selected by remember { mutableStateOf("") }
    val current = photos.firstOrNull { it.string("id") == selected } ?: photos.first()
    var expand by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        NetworkImage(
            current.string("url"), files, 1100, Modifier.fillMaxWidth().height(210.dp).clip(CardShape).clickable { expand = true }
        )
        if (photos.size > 1) Row(
            Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            photos.forEach { photo ->
                val thumbnail = photo.string("thumb_url").ifBlank { photo.string("url") }
                NetworkImage(
                    thumbnail, files, 180, Modifier.size(60.dp).clip(CardShape)
                        .clickable { selected = photo.string("id") },
                )
            }
        }
    }
    if (expand) AlertDialog(
        onDismissRequest = { expand = false },
        text = { NetworkImage(current.string("url"), files, 1400, Modifier.fillMaxWidth().height(330.dp), ContentScale.Fit) },
        confirmButton = { TextButton(onClick = { expand = false }) { Text("关闭") } },
    )
}

@Composable
private fun NetworkImage(path: String, files: VisitPhotos, pixels: Int, modifier: Modifier, scale: ContentScale = ContentScale.Crop) {
    var bitmap by remember(path, pixels) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(path, pixels) {
        bitmap = withContext(Dispatchers.IO) { runCatching { files.serverPhoto(path, pixels) }.getOrNull() }
    }
    val image = bitmap
    if (image == null) Surface(modifier, color = Color.White) {
        Box(contentAlignment = Alignment.Center) { Text("照片", color = SecondaryText, fontSize = 12.sp) }
    } else Image(image.asImageBitmap(), "服务器照片", modifier, contentScale = scale)
}
