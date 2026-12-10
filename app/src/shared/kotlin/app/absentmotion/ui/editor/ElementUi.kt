package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.unlinkElement
import app.absentmotion.ui.HoldName
import app.absentmotion.ui.theme.Am

internal val PrecomposeOptions = listOf("dynamicResolution" to R.string.element_adaptive_resolution, "fixedResolution" to R.string.element_locked_resolution)
internal val RetimingOptions = listOf(
    "freeze" to R.string.element_retime_freeze, "stretch" to R.string.element_retime_stretch, "loop" to R.string.element_retime_loop,
    "loop-stretch" to R.string.element_retime_repeat_stretch, "blank" to R.string.element_retime_blank,
)

@Composable
internal fun ElementProperties(state: EditorState, onBack: () -> Unit, modifier: Modifier) {
    val layer = state.selected ?: return
    val link = layer.link
    Column(modifier.background(Am.Panel)) {
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clickable(onClick = onBack), Alignment.Center) { Icon(ChromeIcons.Back, stringResource(R.string.topbar_back), Modifier.size(24.dp), tint = Am.OnDark); HoldName(stringResource(R.string.topbar_back)) }
            Text(stringResource(R.string.asset_properties), color = Am.OnDark, fontSize = 15.sp, maxLines = 1)
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PropertyButton(stringResource(R.string.element_unlink), Modifier.weight(1f), enabled = link != null) {
                state.unlinkElement()
                onBack()
            }
        }
    }
}

@Composable
private fun PropertyButton(label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.height(40.dp).alpha(if (enabled) 1f else DimAlpha).clip(RoundedCornerShape(5.dp)).background(Am.Button)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier).padding(5.dp),
        Alignment.Center,
    ) { Text(label, color = Am.OnDark, fontSize = 12.sp, maxLines = 2, lineHeight = 14.sp, textAlign = TextAlign.Center) }
}
