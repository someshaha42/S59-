package app.absentmotion.ui.home

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.zIndex
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.gestures.scrollBy
import kotlin.math.abs
import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.absentmotion.R
import app.absentmotion.library.AppSettings
import app.absentmotion.library.ProjectStore
import app.absentmotion.model.MediaDeclaration
import app.absentmotion.model.Scene
import app.absentmotion.platform.Hint
import app.absentmotion.platform.PlatformFeatures
import app.absentmotion.ui.editor.LocalWide
import app.absentmotion.ui.editor.PanelIcons
import app.absentmotion.ui.editor.effects.EffectIcons
import app.absentmotion.platform.DialogStatusBarIcons
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.ui.editor.PhoneScreen
import app.absentmotion.ui.export.ExportIcons
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Motion
import app.absentmotion.ui.theme.animatedColor
import kotlin.math.roundToInt
import app.absentmotion.ui.HoldName

internal val DefaultToolOrder = listOf("compress", "trim", "extract", "gif", "merge", "enhance", "convert")

internal val DefaultHiddenTools = setOf("gif", "merge", "enhance", "convert")

internal fun toolOrder(saved: List<String>): List<String> {
    val valid = DefaultToolOrder.toSet()
    val kept = saved.asSequence().map { it.trim() }.filter { it in valid }.distinct().toList()
    return kept + DefaultToolOrder.filterNot { it in kept }
}

internal fun movedToolOrder(order: List<String>, from: Int, to: Int): List<String> {
    if (from !in order.indices || to !in order.indices || from == to) return order
    return order.toMutableList().apply { add(to, removeAt(from)) }
}

internal fun toolSet(saved: Collection<String>): Set<String> = saved.map { it.trim() }.filterTo(LinkedHashSet()) { it in DefaultToolOrder }

internal class ToolInfo(val icon: ImageVector, val title: Int, val about: Int, val open: Int)

internal fun toolInfo(id: String): ToolInfo = when (id) {
    "compress" -> ToolInfo(HomeIcons.Compress, R.string.tools_compress, R.string.tools_compress_about, 1)
    "trim" -> ToolInfo(HomeIcons.Trim, R.string.tools_trim, R.string.tools_trim_about, 3)
    "extract" -> ToolInfo(HomeIcons.Audio, R.string.tools_extract, R.string.tools_extract_about, 4)
    "gif" -> ToolInfo(HomeIcons.Gif, R.string.tools_gif, R.string.tools_gif_about, 5)
    "merge" -> ToolInfo(HomeIcons.Merge, R.string.tools_merge, R.string.tools_merge_about, 9)
    "enhance" -> ToolInfo(HomeIcons.Compress, R.string.tools_enhance_image, R.string.tools_enhance_image_about, 6)
    "convert" -> ToolInfo(HomeIcons.ImageConvert, R.string.tools_convert_image, R.string.tools_convert_image_about, 8)
    else -> ToolInfo(HomeIcons.Compress, R.string.tools_compress, R.string.tools_compress_about, 1)
}

internal fun projectTools(settings: AppSettings): List<String> = settings.projectToolOrder.filter {
    it !in settings.projectToolsHidden
}

@Composable
internal fun ToolsCustomizeButton(onCustomize: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.tools_customize)
    val trigger: @Composable () -> Unit = {
        Box(
            modifier.size(if (PlatformFeatures.desktop) 36.dp else 50.dp)
                .then(if (PlatformFeatures.desktop) Modifier.clip(RoundedCornerShape(10.dp)).deskPress(10.dp) else Modifier)
                .clickable(role = Role.Button, onClick = onCustomize),
            contentAlignment = Alignment.Center,
        ) {
            Icon(app.absentmotion.ui.editor.DrawingIcons.Tune, label, Modifier.size(if (PlatformFeatures.desktop) 20.dp else 24.dp), tint = Am.Navy)
            HoldName(label)
        }
    }
    if (PlatformFeatures.desktop) Hint(label, trigger) else trigger()
}

@Composable
internal fun ToolsTab(modifier: Modifier, store: ProjectStore, settings: AppSettings, customizing: Boolean = false, onCustomizing: (Boolean) -> Unit = {}, onOpen: (String) -> Unit) {
    var open by rememberSaveable { mutableIntStateOf(0) }
    var compressFrom by remember { mutableStateOf<Uri?>(null) }
    var adding by remember { mutableStateOf(false) }
    var userOpen by remember { mutableStateOf<app.absentmotion.tools.custom.InstalledTool?>(null) }
    val order = settings.toolOrder.filterNot { it in settings.toolsHidden }
    val more = settings.toolOrder.filter { it in settings.toolsHidden }
    val cardFor: @Composable (String, Modifier) -> Unit = { id, m ->
        val tool = toolInfo(id)
        ToolCard(tool.icon, stringResource(tool.title), stringResource(tool.about), modifier = m) {
            compressFrom = null
            open = tool.open
        }
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (PlatformFeatures.desktop) 28.dp else 16.dp)) {
        if (PlatformFeatures.desktop) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                ToolsCustomizeButton({ onCustomizing(true) })
            }
        } else {
            Spacer(Modifier.height(24.dp))
        }
        if (PlatformFeatures.desktop || LocalWide.current || app.absentmotion.ui.editor.LocalTablet.current) ToolGrid(order, cardFor)
        else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            order.forEach { id -> key(id) { cardFor(id, Modifier) } }
        }
        if (more.isNotEmpty()) {
            Spacer(Modifier.height(if (order.isEmpty()) 0.dp else 12.dp))
            AddMoreTools { adding = true }
        }
        Spacer(Modifier.height(16.dp))
        AddedToolsSection { userOpen = it }
        Spacer(Modifier.height(28.dp))
    }
    when (open) {
        1 -> CompressScreen(compressFrom) { open = 0; compressFrom = null }
        3 -> TrimScreen { open = 0 }
        4 -> ExtractAudioScreen { open = 0 }
        5 -> GifScreen { open = 0 }
        6 -> EnhanceImageScreen { open = 0 }
        8 -> ConvertImageScreen { open = 0 }
        9 -> MergeScreen { open = 0 }
    }
    if (customizing) CustomizeToolsSheet(settings) { onCustomizing(false) }
    if (adding) AddToolsSheet(settings) { adding = false }
    userOpen?.let { tool -> ToolPage(tool) { userOpen = null } }
}

@Composable
private fun AddMoreTools(onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(shape).background(Am.HomeAccent.copy(alpha = 0.1f)).border(1.5.dp, Am.HomeAccent.copy(alpha = 0.55f), shape)
            .deskPress(12.dp).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(HomeIcons.Plus, null, Modifier.size(22.dp), tint = Am.HomeAccent)
        Spacer(Modifier.width(10.dp))
        Text(stringResource(R.string.tools_add_more), color = Am.HomeAccent, fontSize = 17.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AddToolsSheet(settings: AppSettings, onClose: () -> Unit) {
    val hidden = settings.toolOrder.filter { it in settings.toolsHidden }
    LaunchedEffect(hidden.isEmpty()) { if (hidden.isEmpty()) onClose() }
    ToolSheet(stringResource(R.string.tools_add_more), onClose, closeButton = true) {
        Spacer(Modifier.height(16.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            hidden.forEach { id ->
                key(id) {
                    val tool = toolInfo(id)
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Am.Card).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(44.dp).background(Am.Navy, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(tool.icon, null, Modifier.size(22.dp), tint = Am.OnNavy)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(tool.title), color = Am.Navy, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Text(stringResource(tool.about), color = Am.HomeDim, fontSize = 14.sp, lineHeight = 18.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        BigButton(stringResource(R.string.community_add), Modifier.widthIn(min = 72.dp)) { settings.toolsHidden = settings.toolsHidden - id }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ToolGrid(order: List<String>, card: @Composable (String, Modifier) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val columns = ((maxWidth + 16.dp) / 336.dp).toInt().coerceIn(1, 3)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        order.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { id -> key(id) { card(id, Modifier.weight(1f).fillMaxHeight()) } }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ToolCard(
    icon: ImageVector,
    title: String,
    about: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 104.dp).clip(RoundedCornerShape(12.dp)).background(Am.Card)
            .deskPress(12.dp).clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(56.dp).background(Am.Navy, CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(28.dp), tint = Am.OnNavy)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = Am.Navy, fontSize = 19.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(about, color = Am.HomeDim, fontSize = 15.sp, lineHeight = 20.sp)
        }
        Icon(HomeIcons.ChevronRight, null, Modifier.size(24.dp), tint = Am.HomeMid)
    }
}

@Composable
internal fun ToolSheet(
    title: String, onBack: () -> Unit, bounded: Boolean = false, closeButton: Boolean = false, bottom: @Composable ColumnScope.() -> Unit = {},
    side: (@Composable ColumnScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onBack, sheetDialogProperties()) {
        app.absentmotion.platform.InstantSheet()
        val body: @Composable (Boolean) -> Unit = { twoColumns ->
            DialogStatusBarIcons(darkIcons = Am.Card.luminance() > 0.5f)
            Column(Modifier.fillMaxSize().background(Am.SheetBg).navigationBarsPadding()) {
                TitleBar(title, if (closeButton) HomeIcons.Close else ExportIcons.Back, stringResource(if (closeButton) R.string.action_close else R.string.home_back), onBack)
                if (twoColumns && side != null) Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 16.dp), content = content)
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(end = 16.dp), content = side)
                        bottom()
                    }
                } else {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                        content()
                        side?.invoke(this)
                    }
                    bottom()
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            if (maxWidth > maxHeight && maxWidth - 48.dp >= app.absentmotion.ui.adaptive.WideFrom) {
                val twoColumns = side != null && maxWidth - 48.dp >= FramedTwoColumns
                app.absentmotion.ui.adaptive.AdaptiveWindow(
                    maxCardWidth = if (twoColumns) 1040.dp else 560.dp, maxCardHeight = 720.dp,
                    heightRatio = if (twoColumns) 0.7f else null, corner = 12.dp,
                ) {
                    body(side != null && app.absentmotion.ui.adaptive.LocalAdaptiveSpace.current?.wide == true)
                }
            } else if (PlatformFeatures.desktop || app.absentmotion.ui.editor.LocalTablet.current) BoxWithConstraints(
                Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f))
                    .pointerInput(Unit) { detectTapGestures { } }.systemBarsPadding().padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                val twoColumns = side != null && maxWidth >= FramedTwoColumns
                val width = minOf(maxWidth, if (twoColumns) 1040.dp else 560.dp)
                val height = minOf(maxHeight, 720.dp, if (twoColumns) width * 0.7f else 720.dp)
                Box(Modifier.size(width, height).shadow(24.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalWide provides false) { body(twoColumns) }
                }
            } else if (bounded || LocalWide.current) BoxWithConstraints(Modifier.fillMaxSize().background(Am.SheetBg), contentAlignment = Alignment.Center) {
                val twoColumns = side != null && maxWidth >= WideToolSheet && maxWidth > maxHeight
                Box(Modifier.widthIn(max = if (twoColumns) 1040.dp else 560.dp).fillMaxSize()) { body(twoColumns) }
            } else PhoneScreen { body(false) }
        }
    }
}

private val WideToolSheet = 840.dp
private val FramedTwoColumns = 720.dp

@Composable
private fun TitleBar(title: String, icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().background(Am.Card).windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.captionBar)).height(49.dp)) {
        Box(Modifier.size(44.dp).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Icon(icon, description, Modifier.size(24.dp), tint = Am.Navy)
            HoldName(description)
        }
        Text(title, Modifier.align(Alignment.Center), color = Am.Navy, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(0.7.dp).background(Am.HomeLine))
    }
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 20.dp, bottom = 10.dp), color = Am.Navy, fontSize = 17.sp, fontWeight = FontWeight.Bold)
}

@Composable
internal fun ChoiceRow(title: String, about: String?, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).heightIn(min = if (about == null) 52.dp else 64.dp).alpha(if (enabled) 1f else 0.5f)
            .clip(RoundedCornerShape(12.dp)).background(animatedColor(if (selected) Am.Navy else Am.Card))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(22.dp).clip(CircleShape).background(if (selected) Am.OnNavy else Am.HomeLine), contentAlignment = Alignment.Center) {
            Box(Modifier.size(if (selected) 10.dp else 16.dp).clip(CircleShape).background(if (selected) Am.Navy else Am.Card))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = if (selected) Am.OnNavy else Am.Navy, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            if (about != null) Text(about, color = if (selected) Am.OnNavy.copy(alpha = 0.8f) else Am.HomeDim, fontSize = 14.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
internal fun BigButton(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, primary: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 52.dp).alpha(if (enabled) 1f else 0.45f).clip(RoundedCornerShape(14.dp)).background(if (primary) Am.Accent else Am.HomeLine)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        val tint = if (primary) Am.OnAccent else Am.Navy
        if (icon != null) {
            Icon(icon, null, Modifier.size(20.dp), tint = tint)
            Spacer(Modifier.width(8.dp))
        }
        Text(label, color = tint, fontSize = 17.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

internal fun mediaProject(title: String, media: MediaDeclaration): Scene {
    val turned = media.orientation % 180 != 0
    val width = if (turned) media.height else media.width
    val height = if (turned) media.width else media.height
    check(width > 0 && height > 0)
    val scale = minOf(1.0, 3840.0 / maxOf(width, height))
    val w = ((width * scale).roundToInt() / 2 * 2).coerceAtLeast(32)
    val h = ((height * scale).roundToInt() / 2 * 2).coerceAtLeast(32)
    val fps = (media.fps ?: 30f).roundToInt().coerceIn(12, 60)
    return Scene.create(title, w, h, fps, 0xFF000000.toInt())
}
