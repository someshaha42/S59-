package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.KeypadField
import app.absentmotion.editor.MultiSelect
import app.absentmotion.ui.HoldName
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.editor.panels.TypedValue
import app.absentmotion.ui.theme.Am
import kotlin.math.roundToInt

internal val SheetShape: RoundedCornerShape
    get() = if (deskLayout) RoundedCornerShape(16.dp) else RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)

internal val Warning: Color
    get() = Am.Warning

internal val SourcePickBarHeight = 48.dp

private val SheetButtonShape = RoundedCornerShape(8.dp)
private val StepShape = RoundedCornerShape(6.dp)

@Composable
internal fun Action(
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .height(44.dp)
            .alpha(if (enabled) 1f else DimAlpha)
            .clip(SheetButtonShape)
            .background(if (primary) Am.Accent else Am.Button)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (primary) Am.OnAccent else Am.OnDark,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun Line(
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .then(modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.weight(1f).padding(end = 12.dp),
            color = Am.OnDark,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }
}

@Composable
internal fun Steps(
    value: Int,
    range: IntRange,
    step: Int,
    text: String,
    unit: String = "",
    onChange: (Int) -> Unit,
) {
    Row(
        Modifier
            .height(34.dp)
            .clip(StepShape)
            .background(Am.Field),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val canDown = value > range.first
        val canUp = value < range.last
        Box(
            Modifier
                .size(34.dp)
                .alpha(if (canDown) 1f else DimAlpha)
                .clickable(enabled = canDown) { onChange((value - step).coerceIn(range)) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(ChromeIcons.Minus, null, Modifier.size(16.dp), tint = Am.OnDark)
        }
        TypedValue(
            KeypadField("", value.toFloat(), unit, range.first.toFloat(), range.last.toFloat()),
            Modifier.width(56.dp),
            onDone = { onChange(it.roundToInt().coerceIn(range)) },
        ) {
            Text(
                text,
                color = Am.OnDark,
                fontSize = 13.sp,
                maxLines = 1,
                textAlign = TextAlign.Center,
            )
        }
        Box(
            Modifier
                .size(34.dp)
                .alpha(if (canUp) 1f else DimAlpha)
                .clickable(enabled = canUp) { onChange((value + step).coerceIn(range)) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(ChromeIcons.Plus, null, Modifier.size(16.dp), tint = Am.OnDark)
        }
    }
}

@Composable
internal fun Choices(labels: List<String>, chosen: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clip(StepShape)
            .background(Am.PanelInset),
    ) {
        labels.forEachIndexed { index, text ->
            val on = index == chosen
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(2.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (on) Am.FieldHi else Color.Transparent)
                    .clickable(enabled = !on) { onPick(index) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text,
                    Modifier.padding(horizontal = 4.dp),
                    color = if (on) Am.Accent else Am.OnDark,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
internal fun SourcePickBar(state: EditorState, modifier: Modifier = Modifier) {
    val pick = state.sourcePick ?: return
    val chosen = MultiSelect.ids.filter { it in pick.usable }.ifEmpty {
        listOfNotNull(state.selectedId?.takeIf { it in pick.usable })
    }
    Row(
        modifier
            .height(SourcePickBarHeight)
            .background(Am.Panel)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.caption_pick_hint),
            Modifier.weight(1f),
            color = Am.OnDarkDim,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            Modifier
                .height(32.dp)
                .clip(StepShape)
                .background(Am.Button)
                .clickable {
                    state.sourcePick = null
                    pick.done(null)
                }
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.cancel), color = Am.OnDark, fontSize = 12.sp, maxLines = 1)
            HoldName(stringResource(R.string.cancel))
        }
        Box(
            Modifier
                .height(32.dp)
                .alpha(if (chosen.isNotEmpty()) 1f else DimAlpha)
                .clip(StepShape)
                .background(Am.Accent)
                .clickable(enabled = chosen.isNotEmpty()) {
                    state.sourcePick = null
                    pick.done(chosen)
                }
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.done), color = Am.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            HoldName(stringResource(R.string.done))
        }
    }
}
