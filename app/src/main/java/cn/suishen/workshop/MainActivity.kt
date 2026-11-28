package cn.suishen.workshop

import android.graphics.BitmapFactory
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cn.suishen.workshop.library.*
import cn.suishen.workshop.live.LiveScreen
import cn.suishen.workshop.motion.RehearsalScreen
import cn.suishen.workshop.sound.SoundScreen
import cn.suishen.workshop.vision.StillScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val store = StudioStore.get(this)
        setContent { WorkshopTheme { WorkshopApp(store) } }
    }
}

internal fun toolIcon(id: String): ImageVector =
    when (id) {
        "rehearsal" -> Icons.Outlined.MovieCreation
        "idphoto" -> Icons.Outlined.Portrait
        "count" -> Icons.Outlined.GridOn
        "sticker" -> Icons.Outlined.ContentCut
        "prompt" -> Icons.Outlined.FrontHand
        "squat" -> Icons.Outlined.DirectionsRun
        "face" -> Icons.Outlined.Face
        "draw" -> Icons.Outlined.Gesture
        "env" -> Icons.Outlined.Hearing
        "tts" -> Icons.Outlined.RecordVoiceOver
        "asr" -> Icons.Outlined.Subtitles
        "media" -> Icons.Outlined.ImageSearch
        "manual" -> Icons.Outlined.FindInPage
        "notes" -> Icons.Outlined.Notes
        else -> Icons.Outlined.ConfirmationNumber
    }

@Composable
private fun ToolTile(id: String, modifier: Modifier = Modifier) {
    Surface(
        modifier.size(43.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(toolIcon(id), null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@Composable
private fun WorkRow(w: Work, open: () -> Unit) {
    OutlinedCard(onClick = open, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ToolTile(w.tool)
            Column(Modifier.weight(1f)) {
                Text(w.title, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                Text(
                    w.summary.ifBlank { toolById[w.tool]?.name.orEmpty() },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                )
            }
            Icon(Icons.Outlined.ChevronRight, "打开作品")
        }
    }
}

@Composable
private fun Workbench(
    store: StudioStore,
    works: List<Work>,
    open: (String) -> Unit,
    start: (String) -> Unit,
    item: (Work) -> Unit,
    tools: () -> Unit,
    library: () -> Unit,
) {
    val poster = remember {
        store.context.assets
            .open("demo/desk.webp")
            .use { BitmapFactory.decodeStream(it) }
            .asImageBitmap()
    }
    var brief by remember { mutableStateOf(store.draft("home-brief").orEmpty()) }
    ScreenColumn {
        Box(
            Modifier.fillMaxWidth()
                .height(172.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xffd5dfce))
                .clickable { open("rehearsal") }
        ) {
            Image(
                poster,
                "桌边动作排练",
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alignment = Alignment.CenterEnd,
            )
            Box(
                Modifier.fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0f to Color(0xff193f32),
                            .4f to Color(0xf21c4234),
                            .72f to Color(0x101a3c32),
                            1f to Color.Transparent,
                        )
                    )
            )
            Column(
                Modifier.align(Alignment.CenterStart).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Outlined.MovieCreation,
                        null,
                        Modifier.size(18.dp),
                        tint = Color(0xffd3eed8),
                    )
                    Text(
                        "人物动作",
                        color = Color(0xffd3eed8),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Text(
                    "AI 动作排练",
                    color = Color.White,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "按动作要求拍摄，逐步回看",
                    color = Color(0xffe1eee4),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(3.dp))
                Surface(color = Color(0xffe3efd6), shape = RoundedCornerShape(16.dp)) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (store.draft("rehearsal") != null) "继续排练" else "输入动作要求",
                            color = Color(0xff19412c),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowForward,
                            null,
                            Modifier.padding(start = 4.dp).size(16.dp),
                            tint = Color(0xff19412c),
                        )
                    }
                }
            }
        }
        FormField(
            "输入动作要求",
            brief,
            {
                brief = it
                store.setDraft("home-brief", it)
            },
            2,
        )
        if (brief.isNotBlank()) Primary("拆分这组动作") { start(brief) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("常用工具", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(tools) { Text("全部工具") }
        }
        for (pair in listOf(listOf("rehearsal", "asr"), listOf("count", "notes"))) {
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                pair.forEach { id ->
                    val t = toolById.getValue(id)
                    OutlinedCard(onClick = { open(id) }, modifier = Modifier.weight(1f)) {
                        Column(
                            Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            ToolTile(id)
                            Text(t.name, style = MaterialTheme.typography.titleSmall)
                            Text(t.use, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("最近作品", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(library) { Text("查看全部") }
        }
        if (works.isEmpty())
            Text(
                "保存一次排练、字幕或图片后，就可以在这里继续。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        works.take(4).forEach { w -> WorkRow(w) { item(w) } }
    }
}

@Composable
private fun Tools(open: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf("全部") }
    ScreenColumn {
        FormField("搜索工具", query, { query = it })
        Chips(toolGroups, group) { group = it }
        val found =
            catalog.filter {
                (group == "全部" || it.group == group) &&
                    (it.name + it.use + it.group).contains(query.trim(), ignoreCase = true)
            }
        if (found.isEmpty()) Text("没有匹配的工具。")
        for (g in toolGroups.drop(1)) {
            val rows = found.filter { it.group == g }
            if (rows.isNotEmpty()) {
                Text(
                    g + " · " + rows.size,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                rows.forEach { t ->
                    OutlinedCard(onClick = { open(t.id) }, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ToolTile(t.id)
                            Column(Modifier.weight(1f)) {
                                Text(t.name, style = MaterialTheme.typography.titleSmall)
                                Text(t.use, style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(Icons.Outlined.ChevronRight, null)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkshopApp(store: StudioStore) {
    val works by store.works.collectAsState(initial = emptyList())
    var page by rememberSaveable { mutableStateOf("home") }
    var origin by rememberSaveable { mutableStateOf("home") }
    var modelOrigin by rememberSaveable { mutableStateOf("home") }
    var tool by rememberSaveable { mutableStateOf("rehearsal") }
    var record by rememberSaveable { mutableStateOf("") }
    var editId by rememberSaveable { mutableStateOf("") }
    var upstreamId by rememberSaveable { mutableStateOf("") }
    var initial by rememberSaveable { mutableStateOf("") }
    fun open(id: String, edit: String = "", up: String = "", prefill: String = "") {
        origin = page
        tool = id
        editId = edit
        upstreamId = up
        initial = prefill
        page = "tool"
    }
    fun item(w: Work) {
        record = w.id
        page = "item"
    }
    fun back() {
        page =
            when (page) {
                "settings" -> "models"
                "models" -> modelOrigin
                "item" -> "library"
                "tool" -> origin
                else -> "home"
            }
    }
    val main = page in listOf("home", "tools", "library")
    val ownBar = page == "tool" && tool == "rehearsal"
    BackHandler(!ownBar && page != "home") { back() }
    Scaffold(
        topBar = {
            if (!ownBar)
                TopAppBar(
                    title = {
                        Text(
                            when (page) {
                                "home" -> "随身工坊"
                                "tools" -> "全部工具"
                                "library" -> "资料库"
                                "item" -> "作品详情"
                                "models" -> "模型管理"
                                "settings" -> "服务设置"
                                else -> toolById[tool]?.name.orEmpty()
                            }
                        )
                    },
                    navigationIcon = {
                        if (!main)
                            IconButton({ back() }) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回")
                            }
                    },
                    actions = {
                        if (main)
                            TextButton({
                                modelOrigin = page
                                page = "models"
                            }) {
                                Icon(Icons.Outlined.Memory, null)
                                Text("模型")
                            }
                    },
                )
        },
        bottomBar = {
            if (main)
                NavigationBar {
                    listOf(
                            Triple("home", "工作台", Icons.Outlined.Dashboard),
                            Triple("tools", "工具", Icons.Outlined.GridView),
                            Triple("library", "资料库", Icons.Outlined.FolderOpen),
                        )
                        .forEach { (id, title, icon) ->
                            NavigationBarItem(
                                selected = page == id,
                                onClick = { page = id },
                                icon = { Icon(icon, null) },
                                label = { Text(title) },
                            )
                        }
                }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (page) {
                "home" ->
                    Workbench(
                        store,
                        works,
                        { open(it) },
                        { open("rehearsal", prefill = it) },
                        { item(it) },
                        { page = "tools" },
                        { page = "library" },
                    )
                "tools" -> Tools { open(it) }
                "library" ->
                    LibraryPage(store, works, { item(it) }, { id, q -> open(id, prefill = q) })
                "models" -> ModelScreen(store) { page = "settings" }
                "settings" -> SettingsScreen(store)
                "item" -> {
                    val selected by
                        remember(record) { store.watch(record) }.collectAsState(initial = null)
                    val w = selected
                    if (w == null) Text("正在读取作品…", Modifier.padding(18.dp))
                    else
                        ItemPage(
                            store,
                            w,
                            { open(w.tool, w.id) },
                            { id, prefill -> open(id, up = w.id, prefill = prefill) },
                            { page = "library" },
                        )
                }
                "tool" ->
                    key(tool, editId, upstreamId) {
                        val existing by
                            remember(editId) { store.watch(editId) }.collectAsState(initial = null)
                        val up by
                            remember(upstreamId) { store.watch(upstreamId) }
                                .collectAsState(initial = null)
                        if (
                            (editId.isNotEmpty() && existing == null) ||
                                (upstreamId.isNotEmpty() && up == null)
                        )
                            CircularProgressIndicator()
                        else
                            when (tool) {
                                "rehearsal" ->
                                    RehearsalScreen(
                                        store,
                                        existing,
                                        initial.takeIf { it.isNotBlank() },
                                        { back() },
                                        { item(it) },
                                    )
                                "count",
                                "idphoto",
                                "sticker" -> StillScreen(tool, store, existing, up) { item(it) }
                                "env",
                                "asr",
                                "tts" ->
                                    SoundScreen(tool, store, existing, up, { back() }, { item(it) })
                                "squat",
                                "face",
                                "draw",
                                "prompt" ->
                                    LiveScreen(tool, store, existing, up, { back() }, { item(it) })
                                "notes",
                                "ticket" -> WritingScreen(tool, store, existing, up) { item(it) }
                                "manual",
                                "media" ->
                                    SearchScreen(
                                        tool,
                                        store,
                                        existing,
                                        initial.takeIf { it.isNotBlank() },
                                    ) {
                                        item(it)
                                    }
                            }
                    }
            }
        }
    }
}
