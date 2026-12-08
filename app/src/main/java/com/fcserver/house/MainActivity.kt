package com.fcserver.house

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelProvider
import org.json.JSONObject

internal val PageBackground = Color(0xFFF7F8FA)
internal val LinkBlue = Color(0xFF1989FA)
internal val SecondaryText = Color(0xFF646566)
internal val DividerColor = Color(0xFFEBEDF0)
internal val CardShape = RoundedCornerShape(8.dp)
internal val ButtonShape = RoundedCornerShape(5.dp)

class MainActivity : ComponentActivity() {
    private val model by lazy { ViewModelProvider(this)[VisitModel::class.java] }
    private val camera = registerForActivityResult(object : ActivityResultContracts.TakePicture() {
        override fun createIntent(context: Context, input: Uri): Intent =
            super.createIntent(context, input).apply {
                clipData = ClipData.newRawUri("capture", input)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
    }) { model.cameraResult(it) }
    private val gallery = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(12)) {
        model.galleryResult(it)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.BLACK),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.WHITE, android.graphics.Color.BLACK),
        )
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(
                primary = LinkBlue, onPrimary = Color.White, primaryContainer = Color(0xFFE8F3FF),
                onPrimaryContainer = Color(0xFF125997), surface = Color.White, background = PageBackground,
                surfaceVariant = PageBackground, onSurface = Color(0xFF242527), outlineVariant = DividerColor,
            )) {
                VisitApp(
                    model,
                    launchCamera = { camera.launch(it) },
                    launchPicker = {
                        gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                )
            }
        }
    }
}

private enum class Page(val label: String, val heading: String = label) {
    HOME("首页"), COMMUNITY("小区"), COMPARE("对比", "横向对比"), ADMIN("维护"), SYNC("同步", "同步状态")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VisitApp(model: VisitModel, launchCamera: (Uri) -> Unit, launchPicker: () -> Unit) {
    val state by model.state.collectAsState()
    val pendingWrites by model.pendingWrites.collectAsState()
    val failedWrites by model.failedWrites.collectAsState()
    val work by model.syncWork.collectAsState(emptyList())
    val snackbar = remember { SnackbarHostState() }
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    var community by rememberSaveable { mutableStateOf("") }
    var listing by rememberSaveable { mutableStateOf("") }
    var webPath by rememberSaveable { mutableStateOf("") }
    var webTitle by rememberSaveable { mutableStateOf("") }
    val visit = state.visits.firstOrNull { it.id == state.active }
    val communityData = state.visibleRecords("community").firstOrNull { it.string("id") == community }
    val listingData = state.visibleRecords("listing").firstOrNull { it.string("id") == listing }
    LaunchedEffect(model) { for (message in model.messages) snackbar.showSnackbar(message) }

    fun showCommunity(item: JSONObject) {
        page = Page.COMMUNITY
        community = item.string("id")
        listing = ""
    }
    fun goBack() {
        when {
            webPath.isNotEmpty() -> { webPath = ""; model.syncNow() }
            visit != null -> model.close()
            listing.isNotEmpty() -> listing = ""
            community.isNotEmpty() -> community = ""
            else -> page = Page.HOME
        }
    }
    fun openWeb(path: String, title: String) {
        webPath = path
        webTitle = title
    }
    val canGoBack = visit != null || listing.isNotEmpty() || community.isNotEmpty() || webPath.isNotEmpty()
    BackHandler(webPath.isEmpty() && (canGoBack || page != Page.HOME)) { goBack() }
    val title = when {
        webPath.isNotEmpty() -> webTitle
        visit != null -> when {
            visit.state != DRAFT -> visit.title.ifBlank { "看房管家" }
            visit.editTarget.isNotEmpty() -> if (visit.kind == "community") "编辑小区" else "编辑房源"
            visit.kind == "community" -> "新建小区"
            else -> "新增房源"
        }
        listingData != null -> listingData.string("title").ifBlank { "房源详情" }
        communityData != null -> communityData.string("name").ifBlank { "小区详情" }
        else -> page.heading
    }
    val queued = state.visits.count { it.state == QUEUED || it.state == FAILED }
    val queuedPhotos = state.photos.count { photo ->
        photo.state in setOf(READY, FAILED) && state.visits.any { it.id == photo.visit && it.state != DRAFT }
    }

    Scaffold(
        containerColor = PageBackground,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            CenterAlignedTopAppBar(
                title = { Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) },
                navigationIcon = { if (canGoBack) TextButton(onClick = ::goBack) { Text("‹ 返回") } },
                colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = Color.White),
            )
        },
        bottomBar = {
            if (webPath.isEmpty() && visit == null) SiteNavigation(page, queued + queuedPhotos) {
                page = it
                community = ""
                listing = ""
            }
        },
    ) { padding ->
        val frame = Modifier.fillMaxSize().padding(padding).imePadding()
        when {
            !state.loaded -> Box(frame, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            webPath.isNotEmpty() -> OnlinePage(webPath, ::goBack, frame)
            visit != null -> VisitEditor(
                state, visit, model, pendingWrites, failedWrites.any { it.first == visit.id },
                { model.camera(visit.id, launchCamera) }, { model.choosePhotos(visit.id, launchPicker) }, frame,
            )
            listingData != null -> {
                val id = listingData.string("id")
                RemoteDetail(
                    "listing", listingData, state, model, frame,
                    openListing = { listing = it },
                    openCommunity = {
                        val parent = listingData.string("community_id")
                        if (parent.isNotEmpty()) { community = parent; listing = "" }
                    },
                    openWeb = ::openWeb, edit = { model.editExisting("listing", it) },
                    localRecord = { model.open(id) },
                    addListing = {},
                    takePhoto = { model.quickCamera("listing", id, listingData.string("title"), launchCamera) },
                    pickPhotos = { model.quickChoosePhotos("listing", id, listingData.string("title"), launchPicker) },
                )
            }
            communityData != null -> {
                val id = communityData.string("id")
                RemoteDetail(
                    "community", communityData, state, model, frame,
                    openListing = { listing = it }, openCommunity = {},
                    openWeb = ::openWeb, edit = { model.editExisting("community", it) }, localRecord = { model.open(id) },
                    addListing = { model.create("listing", id) },
                    takePhoto = { model.quickCamera("community", id, communityData.string("name"), launchCamera) },
                    pickPhotos = { model.quickChoosePhotos("community", id, communityData.string("name"), launchPicker) },
                )
            }
            else -> when (page) {
                Page.HOME -> Dashboard(state, frame, ::showCommunity, { page = Page.COMMUNITY }) {
                    page = Page.COMMUNITY
                    model.create("community")
                }
                Page.COMMUNITY -> Communities(state, frame, ::showCommunity) { model.create("community") }
                Page.COMPARE -> Compare(state, frame)
                Page.ADMIN -> Maintenance(frame, ::openWeb)
                Page.SYNC -> SyncPage(state, work, model, frame)
            }
        }
    }
}

@Composable
private fun SiteNavigation(selected: Page, queued: Int, change: (Page) -> Unit) {
    Surface(color = Color.White) {
        Column {
            HorizontalDivider(color = DividerColor)
            Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)) {
                Page.entries.forEach { page ->
                    val color = if (selected == page) LinkBlue else Color(0xFF323233)
                    Column(
                        Modifier.weight(1f).height(55.dp)
                            .selectable(selected == page, role = Role.Tab, onClick = { change(page) }),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BadgedBox(badge = { if (page == Page.SYNC && queued > 0) Badge { Text("$queued") } }) {
                            NavigationIcon(page, color)
                        }
                        Text(page.label, fontSize = 12.sp, color = color, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun NavigationIcon(page: Page, color: Color) {
    Canvas(Modifier.size(22.dp)) {
        val u = size.width / 24
        val pen = 1.6f * u
        fun line(x1: Int, y1: Int, x2: Int, y2: Int) =
            drawLine(color, Offset(x1 * u, y1 * u), Offset(x2 * u, y2 * u), pen)
        fun circle(r: Float, x: Int = 12, y: Int = 12) =
            drawCircle(color, r * u, Offset(x * u, y * u), style = Stroke(pen))
        when (page) {
            Page.HOME -> {
                line(3, 11, 12, 3); line(12, 3, 21, 11)
                line(5, 10, 5, 21); line(5, 21, 19, 21); line(19, 21, 19, 10)
                line(10, 20, 10, 15); line(10, 15, 14, 15); line(14, 15, 14, 20)
            }
            Page.COMMUNITY -> {
                val pin = Path().apply {
                    moveTo(12 * u, 22 * u)
                    cubicTo(8 * u, 17 * u, 5 * u, 13 * u, 5 * u, 9 * u)
                    cubicTo(5 * u, 0f, 19 * u, 0f, 19 * u, 9 * u)
                    cubicTo(19 * u, 13 * u, 16 * u, 17 * u, 12 * u, 22 * u)
                    close()
                }
                drawPath(pin, color, style = Stroke(pen))
                circle(2.5f, y = 9)
            }
            Page.COMPARE -> {
                line(3, 21, 22, 21)
                line(6, 19, 6, 13); line(12, 19, 12, 10); line(18, 19, 18, 6)
                line(5, 9, 12, 5); line(12, 5, 18, 3)
            }
            Page.ADMIN -> {
                circle(7f); circle(2.6f)
                line(12, 2, 12, 5); line(12, 19, 12, 22); line(2, 12, 5, 12); line(19, 12, 22, 12)
                line(5, 5, 7, 7); line(17, 17, 19, 19); line(5, 19, 7, 17); line(17, 7, 19, 5)
            }
            Page.SYNC -> {
                drawArc(color, 196f, 150f, false, Offset(4 * u, 4 * u), Size(16 * u, 16 * u), style = Stroke(pen))
                drawArc(color, 16f, 150f, false, Offset(4 * u, 4 * u), Size(16 * u, 16 * u), style = Stroke(pen))
                line(20, 4, 20, 9); line(20, 9, 15, 9)
                line(4, 20, 4, 15); line(4, 15, 9, 15)
            }
        }
    }
}
