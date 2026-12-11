package app.absentmotion.ui.home

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.export.ExportKind
import app.absentmotion.export.formatBytes
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.Toast
import app.absentmotion.platform.rememberMediaPicker
import app.absentmotion.platform.rememberStorageAccess
import app.absentmotion.tools.Compressed
import app.absentmotion.tools.PickedMedia
import app.absentmotion.tools.clearCompressed
import app.absentmotion.tools.readPicked
import app.absentmotion.tools.saveToGallery
import app.absentmotion.tools.shareCompressed
import app.absentmotion.ui.export.ExportIcons
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.animatedColor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalAddToProject = androidx.compose.runtime.staticCompositionLocalOf<((Uri) -> Unit)?> { null }

internal sealed interface ToolStep {
    data object Ready : ToolStep
    data class Running(val percent: Int) : ToolStep
    data class Done(val result: Compressed, val bytes: Long, val saved: Boolean = false) : ToolStep
    data class Failed(val message: String) : ToolStep
}

internal class ToolWork(private val scope: CoroutineScope, private val context: android.content.Context, private val storage: app.absentmotion.platform.StorageAccess) {
    var step by mutableStateOf<ToolStep>(ToolStep.Ready)
        private set
    private var job: Job? = null
    var saving by mutableStateOf(false)
        private set
    val running: Boolean get() = step is ToolStep.Running

    fun start(block: suspend (progress: (Float) -> Unit) -> Compressed) {
        if (running) return
        step = ToolStep.Running(0)
        job = scope.launch {
            try {
                val result = block { fraction ->
                    val percent = (fraction * 100).toInt().coerceIn(0, 100)
                    if (step != ToolStep.Running(percent)) step = ToolStep.Running(percent)
                }
                step = ToolStep.Done(result, result.file.length())
            } catch (e: CancellationException) {
                step = ToolStep.Ready
                throw e
            } catch (e: Exception) {
                step = ToolStep.Failed(e.message ?: e.javaClass.simpleName)
            } catch (e: OutOfMemoryError) {
                step = ToolStep.Failed(context.getString(R.string.tools_too_big))
            }
        }
    }

    fun cancel() { job?.cancel() }

    fun reset() { if (!running) step = ToolStep.Ready }

    fun change(block: () -> Unit) {
        if (running) return
        block()
        step = ToolStep.Ready
    }

    fun save(done: ToolStep.Done) {
        fun write() {
            if (saving) return
            saving = true
            scope.launch {
                try {
                    val where = saveToGallery(context, done.result)
                    if (step == done) step = done.copy(saved = true)
                    Toast.makeText(context, context.getString(R.string.compress_saved_to, where), Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Toast.makeText(context, context.getString(R.string.compress_save_failed, e.message.orEmpty()), Toast.LENGTH_LONG).show()
                } finally {
                    saving = false
                }
            }
        }
        if (storage.ready { write() }) write()
    }

    fun saveTo(done: ToolStep.Done, uri: Uri) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val output = checkNotNull(context.contentResolver.openOutputStream(uri))
                    output.use { out -> done.result.file.inputStream().use { it.copyTo(out) } }
                }
                if (step == done) step = done.copy(saved = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, context.getString(R.string.compress_save_failed, e.message.orEmpty()), Toast.LENGTH_LONG).show()
            } finally { saving = false }
        }
    }

    fun share(done: ToolStep.Done) { runCatching { shareCompressed(context, done.result) } }
}

@Composable
internal fun rememberToolWork(): ToolWork {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = rememberStorageAccess()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { clearCompressed(context) } }
    return remember { ToolWork(scope, context, storage) }
}

internal class VideoPick {
    var picked by mutableStateOf<PickedMedia?>(null)
    var problem by mutableStateOf<Int?>(null)
    var launch: () -> Unit = {}
}

@Composable
internal fun rememberVideoPick(initial: Uri?, onNew: () -> Unit): VideoPick {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pick = remember { VideoPick() }
    val latest by rememberUpdatedState(onNew)
    suspend fun read(uri: Uri) {
        val found = readPicked(context, uri)
        pick.picked = found?.takeIf { it.source.video && it.source.durationUs > 0 }
        pick.problem = if (found == null || found.source.video && found.source.durationUs <= 0) R.string.compress_unreadable else if (!found.source.video) R.string.tools_pick_video else null
    }
    LaunchedEffect(initial) { if (initial != null) read(initial) }
    val picker = rememberMediaPicker(videoOnly = true) { uri ->
        if (uri != null) scope.launch {
            latest()
            read(uri)
        }
    }
    pick.launch = { picker.launch() }
    return pick
}

@Composable
internal fun ToolBar(
    work: ToolWork, hint: String?, warn: Boolean, doneText: String, @StringRes running: Int, startLabel: String, startIcon: ImageVector, canStart: Boolean,
    onSave: ((ToolStep.Done) -> Unit)? = null, share: Boolean = true, onStart: () -> Unit,
) {
    val step = work.step
    val view = LocalView.current
    app.absentmotion.ui.theme.ThemeFade.Hold(work.running)
    DisposableEffect(work.running) {
        view.keepScreenOn = work.running
        onDispose { view.keepScreenOn = false }
    }
    Column(Modifier.fillMaxWidth().background(Am.Card).padding(16.dp)) {
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.CenterStart) {
            when (step) {
                is ToolStep.Running -> Column(Modifier.fillMaxWidth()) {
                    Text(stringResource(running, step.percent), color = Am.Navy, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LinearProgressIndicator(
                        progress = { step.percent / 100f }, Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(4.dp)),
                        color = Am.Accent, trackColor = Am.Navy.copy(alpha = 0.12f),
                    )
                }
                is ToolStep.Done -> BarText(doneText, Am.Navy)
                is ToolStep.Failed -> BarText(stringResource(R.string.tools_failed, step.message), Am.Accent)
                ToolStep.Ready -> if (hint != null) BarText(hint, if (warn) Am.Accent else Am.Navy)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            when (step) {
                is ToolStep.Running -> BigButton(stringResource(R.string.cancel), Modifier.weight(1f), primary = false) { work.cancel() }
                is ToolStep.Done -> {
                    val add = LocalAddToProject.current
                    if (add != null) BigButton(stringResource(R.string.tools_add_to_project), Modifier.weight(1f).fillMaxHeight(), HomeIcons.Plus) { add(Uri.fromFile(step.result.file)) }
                    BigButton(stringResource(if (step.saved) R.string.compress_saved else R.string.tools_save), Modifier.weight(1f).fillMaxHeight(), HomeIcons.Download, enabled = !step.saved && !work.saving, primary = add == null) { if (onSave != null) onSave(step) else work.save(step) }
                    if (add == null && share) BigButton(stringResource(R.string.compress_share), Modifier.weight(1f).fillMaxHeight(), ExportIcons.Share, primary = false) { work.share(step) }
                }
                is ToolStep.Failed, ToolStep.Ready -> BigButton(startLabel, Modifier.weight(1f), startIcon, enabled = canStart, onClick = onStart)
            }
        }
    }
}

@Composable
internal fun ToolResult(result: Compressed, kind: ExportKind) {
    SectionTitle(stringResource(R.string.compress_result))
    Box(Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(12.dp)).background(Am.Scrim)) {
        androidx.compose.runtime.key(result) { app.absentmotion.platform.ExportMediaPreview(kind, listOf(android.net.Uri.fromFile(result.file))) }
    }
}

@Composable
internal fun SoundResult(result: Compressed, facts: String) {
    SectionTitle(stringResource(R.string.compress_result))
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.Card).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).background(Am.Navy, CircleShape), contentAlignment = Alignment.Center) {
            Icon(HomeIcons.Audio, null, Modifier.size(24.dp), tint = Am.OnNavy)
        }
        Spacer(Modifier.size(14.dp))
        Column(Modifier.weight(1f)) {
            Text(result.file.name, color = Am.Navy, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(facts, color = Am.HomeDim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun BarText(text: String, color: Color) {
    Text(text, color = color, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun Label(text: String) {
    Text(text, Modifier.padding(top = 14.dp, bottom = 6.dp), color = Am.Navy, fontSize = 15.sp, fontWeight = FontWeight.Bold)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Chips(labels: List<String>, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { index, label ->
            val on = index == selected
            Box(
                Modifier.heightIn(min = 38.dp).clip(RoundedCornerShape(10.dp))
                    .background(animatedColor(if (on) Am.Navy else Am.Card))
                    .border(1.dp, if (on) Am.Navy else Am.HomeLine, RoundedCornerShape(10.dp))
                    .clickable(enabled = enabled) { onSelect(index) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = if (on) Am.OnNavy else Am.Navy, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun PickCard(
    picked: PickedMedia?,
    unreadable: Boolean,
    enabled: Boolean,
    @StringRes emptyLabel: Int = R.string.compress_pick,
    @StringRes unreadableLabel: Int = R.string.compress_unreadable,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 72.dp).alpha(if (enabled) 1f else 0.5f).clip(RoundedCornerShape(12.dp))
            .background(Am.Card).clickable(enabled = enabled, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).background(Am.Navy, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (picked == null) HomeIcons.ImportFile else HomeIcons.ProjectsTab, null, Modifier.size(22.dp), tint = Am.OnNavy)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (picked == null) {
                Text(stringResource(emptyLabel), color = Am.Navy, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                if (unreadable) Text(stringResource(unreadableLabel), color = Am.Accent, fontSize = 13.sp)
            } else {
                Text(picked.name, color = Am.Navy, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val info = "${picked.source.width}×${picked.source.height} · ${formatBytes(picked.source.bytes)}"
                Text(info, color = Am.HomeDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            stringResource(if (picked == null) R.string.compress_pick else R.string.compress_change),
            color = Am.HomeAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold,
        )
    }
}
