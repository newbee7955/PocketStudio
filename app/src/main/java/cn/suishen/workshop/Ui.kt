package cn.suishen.workshop

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val light =
    lightColorScheme(
        primary = Color(0xff235742),
        onPrimary = Color.White,
        primaryContainer = Color(0xffdcebd2),
        onPrimaryContainer = Color(0xff1c3826),
        background = Color(0xfff8f8f3),
        surface = Color(0xfff8f8f3),
        surfaceContainer = Color(0xffecefe6),
        onSurface = Color(0xff1c3029),
        secondary = Color(0xff526855),
        outline = Color(0xff788579),
    )
private val dark =
    darkColorScheme(
        primary = Color(0xffa0d4b1),
        onPrimary = Color(0xff123c28),
        primaryContainer = Color(0xff244a36),
        onPrimaryContainer = Color(0xffd5ebd6),
        background = Color(0xff141c18),
        surface = Color(0xff141c18),
        surfaceContainer = Color(0xff202b23),
        onSurface = Color(0xffe0e8dd),
    )

@Composable
fun WorkshopTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
}

@Composable
fun ScreenColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
fun PageHeading(title: String, detail: String = "") {
    Text(title, style = MaterialTheme.typography.headlineSmall)
    if (detail.isNotEmpty())
        Text(
            detail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
}

@Composable
fun FormField(label: String, value: String, onChange: (String) -> Unit, lines: Int = 1) {
    OutlinedTextField(
        value,
        onChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        minLines = lines,
        singleLine = lines == 1,
        shape = RoundedCornerShape(12.dp),
    )
}

@Composable
fun Primary(label: String, enabled: Boolean = true, run: () -> Unit) {
    Button(
        onClick = run,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp),
    ) {
        Text(label)
    }
}

@Composable
fun Chips(items: List<String>, selected: String, change: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        items.forEach { FilterChip(selected == it, { change(it) }, { Text(it) }) }
    }
}

class JobUi(private val scope: kotlinx.coroutines.CoroutineScope) {
    var busy by mutableStateOf(false)
        private set

    var message by mutableStateOf("")
        private set

    fun clear() {
        message = ""
    }

    fun report(s: String) {
        message = s
    }

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.localizedMessage ?: "处理失败，请重试"
            } catch (e: LinkageError) {
                message = "此设备无法加载本机模型运行库"
            } finally {
                busy = false
            }
        }
    }
}

@Composable
fun rememberJobUi(): JobUi {
    val scope = rememberCoroutineScope()
    return remember(scope) { JobUi(scope) }
}

@Composable
fun JobNotice(job: JobUi) {
    if (job.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (job.message.isNotEmpty()) Text(job.message, color = MaterialTheme.colorScheme.error)
}

fun displayName(context: Context, uri: Uri): String =
    runCatching {
            context.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }
        .getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "导入素材"

fun clockText(ms: Long): String =
    java.lang.String.format(
        java.util.Locale.ROOT,
        "%02d:%02d.%01d",
        ms.coerceAtLeast(0) / 60000,
        ms.coerceAtLeast(0) / 1000 % 60,
        ms.coerceAtLeast(0) / 100 % 10,
    )
