package com.fcserver.house

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.WorkInfo
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal val PagePadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 24.dp)

@Composable
internal fun Dashboard(
    state: VisitScreenState,
    modifier: Modifier,
    open: (JSONObject) -> Unit,
    list: () -> Unit,
    create: () -> Unit,
) {
    val communities = state.visibleRecords("community")
    val listings = state.visibleRecords("listing")
    LazyColumn(modifier, contentPadding = PagePadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Metric(communities.size, "小区", Modifier.weight(1f).clickable(onClick = list))
                Metric(listings.size, "房源", Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Metric(communities.count { !it.isNull("score_avg") }, "已评分小区", Modifier.weight(1f))
                Metric(communities.sumOf { it.optInt("photo_count") }, "照片", Modifier.weight(1f))
            }
        }
        item {
            SectionTitle("最近添加的小区")
            Surface(color = Color.White, shape = CardShape, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Column {
                    if (communities.isEmpty()) EmptyMessage(if (state.lastPull == null) "暂无离线小区，联网后会自动获取" else "还没有小区")
                    communities.take(5).forEachIndexed { index, item ->
                        if (index > 0) RowDivider()
                        SiteRow(
                            item.string("name").ifBlank { "未命名小区" },
                            item.string("district").ifBlank { item.string("address") },
                            item.string("score_avg").withScore(), onClick = { open(item) },
                        )
                    }
                }
            }
        }
        item { Button(onClick = create, modifier = Modifier.fillMaxWidth(), shape = ButtonShape) { Text("＋ 新建小区") } }
    }
}

@Composable
private fun Metric(value: Int, label: String, modifier: Modifier) {
    Surface(modifier.height(94.dp), shape = CardShape, color = Color.White) {
        Column(verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value.toString(), color = LinkBlue, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(label, color = SecondaryText, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun Communities(
    state: VisitScreenState,
    modifier: Modifier,
    open: (JSONObject) -> Unit,
    create: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val records = state.visibleRecords("community").filter { item ->
        listOf("name", "district", "address").any { item.string(it).contains(query.trim(), ignoreCase = true) }
    }
    Box(modifier) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 84.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true, shape = CardShape,
                    placeholder = { Text("搜索小区名称/区域") }, modifier = Modifier.fillMaxWidth(),
                    trailingIcon = { if (query.isNotEmpty()) TextButton(onClick = { query = "" }) { Text("清空") } },
                )
            }
            if (records.isEmpty()) item { EmptyMessage(if (query.isBlank()) "暂无小区" else "没有匹配的小区") }
            items(records, key = { it.string("id") }) { record ->
                Surface(color = Color.White, shape = CardShape, modifier = Modifier.fillMaxWidth()) {
                    Column {
                        SiteRow(
                            record.string("name").ifBlank { "未命名小区" },
                            record.string("district").ifBlank { record.string("address") },
                            record.string("score_avg").withScore(), onClick = { open(record) },
                        )
                        val local = state.visits.firstOrNull { it.id == record.string("id") }
                        val listingCount = state.visibleRecords("listing").count { it.string("community_id") == record.string("id") }
                        val suffix = if (local != null && local.state != SENT) "  ·  ${statusText(local, emptyList())}" else ""
                        Text(
                            "照片 ${record.optInt("photo_count")}   ·   $listingCount 套房源$suffix",
                            color = SecondaryText, fontSize = 12.sp,
                            modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                        )
                    }
                }
            }
        }
        Button(
            onClick = create, shape = RoundedCornerShape(40.dp),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 20.dp, bottom = 18.dp),
        ) { Text("＋ 添加小区") }
    }
}

@Composable
internal fun Compare(state: VisitScreenState, modifier: Modifier) {
    var chosen by rememberSaveable(stateSaver = listSaver<List<String>, String>(
        save = { it }, restore = { it.toList() },
    )) { mutableStateOf(emptyList<String>()) }
    val communities = state.visibleRecords("community").filter { it.string("name").isNotBlank() }
    val selected = communities.filter { it.string("id") in chosen }
    val toggle: (String) -> Unit = { id ->
        chosen = if (id in chosen) chosen - id else chosen + id
    }
    LazyColumn(modifier, contentPadding = PagePadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("选择要对比的小区（可多选）", color = SecondaryText, fontSize = 13.sp) }
        item {
            Surface(color = Color.White, shape = CardShape) {
                Column {
                    communities.forEachIndexed { index, item ->
                        if (index > 0) RowDivider()
                        val id = item.string("id")
                        Row(
                            Modifier.fillMaxWidth().clickable { toggle(id) }.padding(start = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(item.string("name"), Modifier.weight(1f), fontSize = 14.sp)
                            Checkbox(checked = id in chosen, onCheckedChange = { toggle(id) })
                        }
                    }
                    if (communities.isEmpty()) EmptyMessage("暂无可对比的小区")
                }
            }
        }
        if (selected.isEmpty()) item { EmptyMessage("选择小区后查看字段对比") }
        else item {
            val headings = linkedMapOf("score_avg" to "综合评分", "district" to "区域")
            state.template("community").forEach { headings[it.string("field_key")] = it.string("field_label") }
            val reserved = setOf("id", "name", "photos", "listings", "created_at", "updated_at", "score_detail", "photo_count", "listing_count")
            selected.forEach { record -> record.keys().forEach { if (it !in reserved) headings.putIfAbsent(it, it) } }
            Surface(color = Color.White, shape = CardShape, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    Column(Modifier.width(114.dp)) {
                        TableCell("维度", true)
                        headings.values.forEach { TableCell(it, false) }
                    }
                    selected.forEach { record ->
                        Column(Modifier.width(132.dp)) {
                            TableCell(record.string("name"), true)
                            headings.keys.forEach { TableCell(record.string(it).ifBlank { "—" }, false) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TableCell(text: String, header: Boolean) {
    Surface(color = if (header) PageBackground else Color.White) {
        Column {
            Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp,
                    fontWeight = if (header) FontWeight.SemiBold else FontWeight.Normal)
            }
            HorizontalDivider(color = DividerColor)
        }
    }
}

@Composable
internal fun Maintenance(modifier: Modifier, open: (String, String) -> Unit) {
    LazyColumn(modifier, contentPadding = PagePadding) {
        item { SectionTitle("系统维护") }
        item {
            Surface(color = Color.White, shape = CardShape, modifier = Modifier.padding(top = 8.dp)) {
                Column {
                    SiteRow("字段维护", "小区和房源的基本信息字段模板", onClick = { open("/admin/fields", "字段维护") })
                    RowDivider()
                    SiteRow("评分问题维护", "评分的类别、问题和选项", onClick = { open("/admin/questions", "评分问题维护") })
                    RowDivider()
                    SiteRow("问答问题维护", "看房问答的分类、问题和选项", onClick = { open("/admin/qa", "问答问题维护") })
                }
            }
        }
    }
}

@Composable
internal fun SyncPage(
    state: VisitScreenState, work: List<WorkInfo>, model: VisitModel, modifier: Modifier,
) {
    val running = work.any { it.state == WorkInfo.State.RUNNING }
    val scheduled = work.any { !it.state.isFinished }
    val drafts = state.visits.count { it.state == DRAFT }
    val queued = state.visits.count { it.state == QUEUED }
    val awaitingPhotos = state.photos.filter { photo ->
        photo.state != SENT && state.visits.any { it.id == photo.visit && it.state != DRAFT }
    }
    val failed = state.visits.count { it.state == FAILED } + awaitingPhotos.count { it.state == FAILED }
    val visible = state.visits.filter { visit -> !visit.photosOnly || state.photos.any { it.visit == visit.id } }
    val previous = visible.filter { visit ->
        visit.state == SENT && awaitingPhotos.none { it.visit == visit.id }
    }
    val outstanding = visible - previous.toSet()
    LazyColumn(modifier, contentPadding = PagePadding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Surface(color = Color.White, shape = CardShape, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionTitle(when {
                        running -> "正在同步"
                        scheduled -> "等待网络或重试"
                        state.pendingDeployment -> "可读取 Web 数据，待上线上传接口"
                        state.syncError.isNotBlank() -> "同步遇到问题"
                        state.lastPull != null -> "服务器已连接"
                        else -> "尚未同步"
                    })
                    Text(SERVER_ORIGIN, color = SecondaryText, fontSize = 13.sp)
                    Text("最近检查缓存  ${timeLabel(state.lastPull)}", fontSize = 13.sp)
                    Text("最近上传  ${timeLabel(state.lastUpload)}", fontSize = 13.sp)
                    if (state.pendingDeployment) Text("线上站点尚未提供离线写入接口。已提交的记录和照片保留在手机。", fontSize = 13.sp)
                    if (state.syncError.isNotBlank()) Text(state.syncError, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    Button(onClick = model::syncNow, enabled = !running, shape = ButtonShape, modifier = Modifier.fillMaxWidth()) {
                        Text("立即同步")
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Metric(drafts, "本机草稿", Modifier.weight(1f))
                Metric(queued, "待传记录", Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Metric(awaitingPhotos.size, "待传照片", Modifier.weight(1f))
                Metric(failed, "失败项", Modifier.weight(1f))
            }
        }
        item { SectionTitle("本机与待同步记录") }
        if (outstanding.isEmpty()) item { EmptyMessage("暂无草稿或待同步记录") }
        items(outstanding, key = Visit::id) { visit ->
            val photos = state.photos.filter { it.visit == visit.id }
            val hasError = visit.state == FAILED || photos.any { it.state == FAILED }
            Surface(color = Color.White, shape = CardShape) {
                Column {
                    val parent = state.visits.firstOrNull { it.id == visit.parent }
                    val waitingOnParent = visit.state == QUEUED && parent != null && parent.state != SENT
                    val status = if (waitingOnParent) "等待所属小区同步" else statusText(visit, photos)
                    SiteRow(
                        visit.title.ifBlank { if (visit.kind == "community") "未命名小区" else "未命名房源" },
                        status + if (photos.isEmpty()) "" else " · 照片 ${photos.count { it.state == SENT }}/${photos.size}",
                        onClick = { model.open(visit.id) },
                    )
                    val errors = listOfNotNull(visit.error) + photos.mapNotNull(Attachment::error)
                    errors.distinct().forEach {
                        Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 14.dp), fontSize = 13.sp)
                    }
                    if (hasError) TextButton(
                        onClick = { if (visit.hasEditConflict) model.open(visit.id) else model.retry(visit.id) },
                        modifier = Modifier.padding(start = 6.dp),
                    ) {
                        Text(if (visit.hasEditConflict) "查看冲突" else "重试")
                    }
                }
            }
        }
        if (previous.isNotEmpty()) item { SectionTitle("已完成同步") }
        items(previous, key = Visit::id) { visit ->
            Surface(color = Color.White, shape = CardShape) {
                SiteRow(
                    visit.title.ifBlank { if (visit.kind == "community") "小区" else "房源" },
                    if (visit.photosOnly) "照片已同步" else "记录与照片已同步",
                    onClick = { model.open(visit.id) },
                )
            }
        }
    }
}

@Composable
internal fun SiteRow(title: String, subtitle: String = "", value: String = "", onClick: (() -> Unit)? = null) {
    val action = if (onClick == null) Modifier else Modifier.clickable(onClick = onClick)
    Row(
        Modifier.fillMaxWidth().then(action).padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp)
            if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = SecondaryText, modifier = Modifier.padding(top = 3.dp))
        }
        if (value.isNotBlank()) Text(value, fontSize = 13.sp, color = SecondaryText, modifier = Modifier.weight(.65f, fill = false))
        if (onClick != null) Text("›", fontSize = 20.sp, color = SecondaryText)
    }
}

@Composable
internal fun RowDivider() = HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = DividerColor)

@Composable
internal fun SectionTitle(text: String) =
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

@Composable
internal fun EmptyMessage(text: String) {
    Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 14.sp, color = SecondaryText)
    }
}

internal fun statusText(visit: Visit, attachments: List<Attachment>) = when (visit.state) {
    DRAFT -> "草稿 · 已保存到手机"
    QUEUED -> "已保存到手机 · 等待同步"
    FAILED -> "记录同步失败"
    else -> when {
        attachments.any { it.state == FAILED } -> "记录已同步 · 有照片上传失败"
        attachments.any { it.state != SENT } -> "记录已同步 · 照片待上传"
        else -> "已同步到服务器"
    }
}

private fun String.withScore() = if (isBlank()) "" else "$this 分"

private fun timeLabel(epoch: Long?): String = epoch?.let {
    DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(it))
} ?: "暂无"
