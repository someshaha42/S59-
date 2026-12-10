package app.absentmotion.ui.home

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.library.AppSettings
import app.absentmotion.platform.BackHandler
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.delay

private val iconPaths = mapOf(
    "palette" to "M12.5,6.5a1.0,1.0 0 1,0 2.0,0a1.0,1.0 0 1,0 -2.0,0 M16.5,10.5a1.0,1.0 0 1,0 2.0,0a1.0,1.0 0 1,0 -2.0,0 M7.5,7.5a1.0,1.0 0 1,0 2.0,0a1.0,1.0 0 1,0 -2.0,0 M5.5,12.5a1.0,1.0 0 1,0 2.0,0a1.0,1.0 0 1,0 -2.0,0 M12 2a10 10 0 0 0 0 20c1.1 0 2-.9 2-2 0-.5-.2-1-.5-1.3-.3-.4-.5-.8-.5-1.3 0-1.1.9-2 2-2h2.4a4.6 4.6 0 0 0 4.6-4.6C22 6 17.5 2 12 2z",
    "editor" to "M3.0,6.0a3.0,3.0 0 1,0 6.0,0a3.0,3.0 0 1,0 -6.0,0 M3.0,18.0a3.0,3.0 0 1,0 6.0,0a3.0,3.0 0 1,0 -6.0,0 M20 4 8.1 15.9M14.5 14.5 20 20M8.1 8.1 12 12",
    "tools" to "M4.5,3.0h4.0a1.5,1.5 0 0 1 1.5,1.5v4.0a1.5,1.5 0 0 1 -1.5,1.5h-4.0a1.5,1.5 0 0 1 -1.5,-1.5v-4.0a1.5,1.5 0 0 1 1.5,-1.5z M15.5,3.0h4.0a1.5,1.5 0 0 1 1.5,1.5v4.0a1.5,1.5 0 0 1 -1.5,1.5h-4.0a1.5,1.5 0 0 1 -1.5,-1.5v-4.0a1.5,1.5 0 0 1 1.5,-1.5z M4.5,14.0h4.0a1.5,1.5 0 0 1 1.5,1.5v4.0a1.5,1.5 0 0 1 -1.5,1.5h-4.0a1.5,1.5 0 0 1 -1.5,-1.5v-4.0a1.5,1.5 0 0 1 1.5,-1.5z M15.5,14.0h4.0a1.5,1.5 0 0 1 1.5,1.5v4.0a1.5,1.5 0 0 1 -1.5,1.5h-4.0a1.5,1.5 0 0 1 -1.5,-1.5v-4.0a1.5,1.5 0 0 1 1.5,-1.5z",
    "chev" to "M9 6l6 6-6 6",
    "back" to "M19 12H5M11 6l-6 6 6 6",
)

private val icons = HashMap<String, ImageVector>()

private fun icon(name: String): ImageVector = icons.getOrPut(name) {
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = addPathNodes(iconPaths.getValue(name)), fill = null, stroke = SolidColor(Color.White),
        strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()
}

internal enum class SettingsSection(@StringRes val title: Int, @StringRes val summary: Int, val icon: String, val tint: Color) {
    Customization(R.string.settings_section_customization, R.string.settings_summary_customization, "palette", Color(0xFFDB5322)),
    Editor(R.string.settings_group_editor, R.string.settings_summary_editor, "editor", Color(0xFF3B82F6)),
    Tools(R.string.home_tab_tools, R.string.settings_summary_tools, "tools", Color(0xFF0EA5A5)),
}

private val Ease = tween<Float>(280, easing = FastOutSlowInEasing)

@Composable
internal fun SettingsPage(settings: AppSettings, onClose: () -> Unit) {
    var open by remember { mutableStateOf<SettingsSection?>(null) }
    var tools by remember { mutableStateOf(false) }
    val mainScroll = rememberScrollState()
    BackHandler { if (open != null) open = null else onClose() }
    fun choose(section: SettingsSection) {
        if (section == SettingsSection.Tools) tools = true else open = section
    }
    Box(Modifier.fillMaxSize().background(Am.HomeBg).clickable(interactionSource = null, indication = null) {}.systemBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            AnimatedContent(open, transitionSpec = {
                val forward = targetState != null
                (slideInHorizontally(tween(300, easing = FastOutSlowInEasing)) { if (forward) it / 5 else -it / 5 } + fadeIn(tween(240, 60))) togetherWith
                    (slideOutHorizontally(tween(300, easing = FastOutSlowInEasing)) { if (forward) -it / 5 else it / 5 } + fadeOut(tween(160)))
            }, label = "settings") { page ->
                if (page == null) Main(mainScroll, ::choose, onClose)
                else Page(page, settings) { open = null }
            }
        }
    }
    if (tools) CustomizeToolsSheet(settings) { tools = false }
}

@Composable
private fun Header(title: String, scroll: ScrollState, onBack: () -> Unit) {
    val lined by animateFloatAsState(if (scroll.value > 4) 1f else 0f, Ease, label = "line")
    Column {
        Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(icon("back"), stringResource(R.string.home_back), Modifier.size(24.dp), tint = Am.HomeInk)
            }
            Spacer(Modifier.width(4.dp))
            Text(title, color = Am.HomeInk, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).graphicsLayer { alpha = lined }.background(Am.HomeLine))
    }
}

@Composable
private fun Modifier.pressable(onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(dampingRatio = 0.7f, stiffness = 900f), label = "press")
    return this.graphicsLayer { scaleX = scale; scaleY = scale }.clickable(source, androidx.compose.foundation.LocalIndication.current, onClick = onClick)
}

@Composable
private fun Appear(index: Int, content: @Composable () -> Unit) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { delay(25L * index); shown.animateTo(1f, tween(320, easing = FastOutSlowInEasing)) }
    Box(Modifier.graphicsLayer { alpha = shown.value; translationY = (1f - shown.value) * 24.dp.toPx() }) { content() }
}

@Composable
private fun Badge(name: String, tint: Color, size: Int) {
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.3f).dp)).background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        Icon(icon(name), null, Modifier.size((size * 0.52f).dp), tint = tint)
    }
}

@Composable
private fun summary(section: SettingsSection): String = stringResource(section.summary)

@Composable
private fun Main(scroll: ScrollState, onOpen: (SettingsSection) -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Header(stringResource(R.string.settings), scroll, onClose)
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            var i = 0
            Appear(i++) { WideTile(SettingsSection.Customization, swatches = true) { onOpen(SettingsSection.Customization) } }
            Appear(i++) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Tile(SettingsSection.Editor, Modifier.weight(1f)) { onOpen(SettingsSection.Editor) }
                    Tile(SettingsSection.Tools, Modifier.weight(1f)) { onOpen(SettingsSection.Tools) }
                }
            }
        }
    }
}

@Composable
private fun WideTile(section: SettingsSection, swatches: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Am.Card).pressable(onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Badge(section.icon, section.tint, 44)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(section.title), color = Am.HomeInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            Text(summary(section), color = Am.HomeDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (swatches) Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
            listOf(Am.Accent, Am.HomeAccent, Am.Navy, Am.TopBar).forEach { Box(Modifier.size(20.dp).clip(CircleShape).border(2.dp, Am.Card, CircleShape).background(it)) }
        } else Icon(icon("chev"), null, Modifier.size(18.dp), tint = Am.HomeMid)
    }
}

@Composable
private fun Tile(section: SettingsSection, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.height(132.dp).clip(RoundedCornerShape(20.dp)).background(Am.Card).pressable(onClick).padding(14.dp)) {
        Badge(section.icon, section.tint, 38)
        Spacer(Modifier.weight(1f))
        Text(stringResource(section.title), color = Am.HomeInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(summary(section), color = Am.HomeDim, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Page(
    section: SettingsSection, settings: AppSettings, onBack: () -> Unit,
) {
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize()) {
        Header(stringResource(section.title), scroll, onBack)
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Appear(0) {
                Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Badge(section.icon, section.tint, 40)
                    Spacer(Modifier.width(12.dp))
                    Text(summary(section), color = Am.HomeMid, fontSize = 14.sp)
                }
            }
            Appear(1) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(OpenColor).padding(vertical = 6.dp)) {
                    when (section) {
                        SettingsSection.Customization -> CustomizationRows(settings)
                        SettingsSection.Editor -> EditorRows(settings)
                        SettingsSection.Tools -> Unit
                    }
                }
            }
        }
    }
}
