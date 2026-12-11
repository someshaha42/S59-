package app.absentmotion.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.absentmotion.R
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.KeyTarget
import app.absentmotion.editor.keyframedRefs
import app.absentmotion.editor.openEasing
import app.absentmotion.editor.switchLayer
import app.absentmotion.model.Animations
import app.absentmotion.model.KeyScope
import app.absentmotion.model.LOOP_MAX_MS
import app.absentmotion.model.LOOP_MIN_MS
import app.absentmotion.model.Layer
import app.absentmotion.model.MOTION_MAX_MS
import app.absentmotion.model.MOTION_MIN_MS
import app.absentmotion.model.MotionRecord
import app.absentmotion.model.MotionSlot
import app.absentmotion.model.PropRef
import app.absentmotion.model.TransitionKind
import app.absentmotion.model.TransitionMode
import app.absentmotion.model.effects
import app.absentmotion.model.motion
import app.absentmotion.model.shownName
import app.absentmotion.model.withAnimation
import app.absentmotion.model.withKeyframesMoved
import app.absentmotion.model.withTransition
import app.absentmotion.model.withoutMotion
import app.absentmotion.platform.sheetDialogProperties
import app.absentmotion.ui.adaptive.deskLayout
import app.absentmotion.ui.editor.panels.RampChip
import app.absentmotion.ui.theme.Am
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

private enum class KeyframeHubFilter { All, Motion, Transform, Effects }

private val CardShape = RoundedCornerShape(10.dp)
private val PillShape = RoundedCornerShape(6.dp)

@Composable
internal fun KeyframeHubSheet(state: EditorState, onClose: () -> Unit) {
    val scene = state.scene
    val layers = scene.layers.filter { !it.hidden }.ifEmpty { scene.layers }
    val initialId = remember(layers.map { it.id }, state.selectedId) {
        val selected = state.selectedId?.takeIf { id -> layers.any { it.id == id } }
        selected
            ?: layers.lastOrNull { it.activeAt(state.sampleMs) && (hasMotion(it) || it.keyframedRefs().isNotEmpty()) }?.id
            ?: layers.lastOrNull { hasMotion(it) || it.keyframedRefs().isNotEmpty() }?.id
            ?: layers.lastOrNull { it.activeAt(state.sampleMs) }?.id
            ?: layers.lastOrNull()?.id
    }
    var targetId by remember(initialId) { mutableStateOf(initialId) }
    val layer = layers.firstOrNull { it.id == targetId } ?: layers.firstOrNull()
    var filter by remember { mutableStateOf(KeyframeHubFilter.All) }
    val scope = LocalEditorScope.current

    Dialog(onClose, sheetDialogProperties()) {
        PhoneScreen(onDismiss = onClose, sheet = true) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(interactionSource = null, indication = null, onClick = onClose)
                    .systemBarsPadding(),
                if (deskLayout) Alignment.Center else Alignment.BottomCenter,
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .clip(SheetShape)
                        .background(Am.Panel)
                        .clickable(interactionSource = null, indication = null) {}
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.keyframe_hub_title),
                            Modifier.weight(1f),
                            color = Am.OnDark,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                        BarButton(ChromeIcons.Close, stringResource(R.string.action_close), Modifier.size(40.dp), onClick = onClose)
                    }
                    Text(
                        stringResource(R.string.keyframe_timeline_hint),
                        Modifier.padding(bottom = 8.dp),
                        color = Am.OnDarkDim,
                        fontSize = 12.sp,
                        maxLines = 2,
                    )
                    if (layers.size > 1) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(36.dp)
                                .horizontalScroll(rememberScrollState())
                                .padding(bottom = 4.dp),
                            Arrangement.spacedBy(6.dp),
                            Alignment.CenterVertically,
                        ) {
                            layers.forEach { item ->
                                val active = item.id == layer?.id
                                RampChip(item.shownName(), true, active) {
                                    targetId = item.id
                                    state.switchLayer(item.id)
                                }
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).testTag("keyframe_filter_tabs")) {
                        Choices(
                            listOf(
                                stringResource(R.string.keyframe_filter_all),
                                stringResource(R.string.keyframe_filter_motion),
                                stringResource(R.string.keyframe_filter_transform),
                                stringResource(R.string.keyframe_filter_effects),
                            ),
                            filter.ordinal,
                        ) { filter = KeyframeHubFilter.entries[it] }
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (layer == null) {
                            Text(
                                stringResource(R.string.keyframe_hub_empty),
                                Modifier.padding(vertical = 20.dp),
                                color = Am.OnDarkDim,
                                fontSize = 13.sp,
                            )
                        } else {
                            val showMotion = filter == KeyframeHubFilter.All || filter == KeyframeHubFilter.Motion
                            val motions = if (showMotion) MotionSlot.entries.mapNotNull { slot -> layer.motion(slot)?.let { slot to it } } else emptyList()
                            if (motions.isNotEmpty()) {
                                Text(
                                    stringResource(R.string.keyframe_motion_section),
                                    color = Am.OnDarkDim,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                                motions.forEach { (slot, record) ->
                                    MotionSlotCard(state, layer, slot, record)
                                }
                            }
                            val refs = layer.keyframedRefs().filter { ref ->
                                when (filter) {
                                    KeyframeHubFilter.All -> true
                                    KeyframeHubFilter.Motion -> layer.keyframes(ref).any { it.gen != null }
                                    KeyframeHubFilter.Transform -> ref.kind == PropRef.Kind.Transform || ref.kind == PropRef.Kind.Property
                                    KeyframeHubFilter.Effects -> ref.kind == PropRef.Kind.Effect
                                }
                            }
                            Text(
                                stringResource(R.string.keyframe_tracks_section),
                                color = Am.OnDarkDim,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            if (refs.isEmpty()) {
                                Text(
                                    stringResource(R.string.keyframe_hub_tracks_empty),
                                    Modifier.padding(vertical = 12.dp),
                                    color = Am.OnDarkDim,
                                    fontSize = 13.sp,
                                )
                            } else {
                                refs.forEach { ref ->
                                    KeyframeTrackCard(
                                        state = state,
                                        layer = layer,
                                        ref = ref,
                                        onOpenEasing = {
                                            val keys = layer.keyframes(ref)
                                            if (keys.size >= 2) {
                                                val fallback = layer.element(ref)?.get("value") ?: keys.first().v
                                                val targetPanel = if (ref.kind == PropRef.Kind.Effect) EditorPanel.Effects else EditorPanel.MoveTransform
                                                state.keyframeHubOpen = false
                                                scope.launch {
                                                    if (state.selectedId != layer.id) state.switchLayer(layer.id)
                                                    if (ref.kind == PropRef.Kind.Effect) state.effectIndex = ref.effectIndex
                                                    if (state.panel != targetPanel) state.panel = targetPanel
                                                    withFrameNanos {}
                                                    state.keyTarget = KeyTarget(ref, fallback)
                                                    state.openEasing(layer, ref)
                                                }
                                            } else {
                                                state.openEasing(layer, ref)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
    }
}

private fun hasMotion(layer: Layer): Boolean = MotionSlot.entries.any { layer.motion(it) != null }

@Composable
private fun MotionSlotCard(state: EditorState, layer: Layer, slot: MotionSlot, record: MotionRecord) {
    val slotLabel = when (slot) {
        MotionSlot.In -> stringResource(R.string.animation_in)
        MotionSlot.Out -> stringResource(R.string.animation_out)
        MotionSlot.Loop -> stringResource(R.string.animation_loop)
    }
    val titleRes = when {
        record.transition -> TransitionKind.of(record.id)?.label
        slot == MotionSlot.Loop -> Animations.Loops.firstOrNull { it.first == record.id }?.second
        else -> Animations.find(record.id)?.label
    }
    val motionName = titleRes?.let { stringResource(it) } ?: record.id
    val badge = if (record.transition) {
        val dirLabel = if (TransitionMode.of(record.dir) == TransitionMode.Out) stringResource(R.string.animation_out) else stringResource(R.string.animation_in)
        "${stringResource(R.string.transition_title)} · $dirLabel"
    } else {
        "${stringResource(R.string.a11y_animate)} · $slotLabel"
    }
    val loop = slot == MotionSlot.Loop
    var ms by remember(layer.id, slot, record.id, record.ms) { mutableIntStateOf(record.ms) }
    val minMs = if (loop) LOOP_MIN_MS else MOTION_MIN_MS
    val maxMs = if (loop) LOOP_MAX_MS else MOTION_MAX_MS

    fun updateDuration(nextMs: Int, key: Any? = null) {
        ms = nextMs
        if (record.transition) {
            val kind = TransitionKind.of(record.id) ?: return
            val mode = TransitionMode.of(record.dir)
            val partner = record.partner.takeIf { it > 0L && state.scene.layer(it) != null } ?: layer.id
            state.edit(key) { s -> s.withTransition(partner, layer.id, kind, nextMs, mode).scene }
        } else {
            state.edit(key) { s -> s.withAnimation(layer.id, slot, record.id, nextMs) }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(Am.Field)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(motionName, color = Am.OnDark, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(badge, color = Am.Accent, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            SmallActionPill(
                label = stringResource(R.string.timing_start),
                modifier = Modifier.testTag("keyframe_jump_motion_${slot.xml}"),
                onClick = {
                    val targetMs = if (slot == MotionSlot.Out) {
                        max(layer.startTime, layer.endTime - min(record.ms, max(1, layer.endTime - layer.startTime)))
                    } else {
                        layer.startTime
                    }
                    state.frame = state.scene.frameAt(targetMs)
                },
            )
            SmallActionPill(
                label = stringResource(R.string.keyframe_clear_motion),
                modifier = Modifier.testTag("keyframe_clear_motion_${slot.xml}"),
                onClick = { state.edit { it.withoutMotion(layer.id, slot) } },
            )
        }
        DurationLine(
            ms = ms,
            min = minMs,
            max = maxMs,
            onChange = { next -> updateDuration(next, "hub-motion-${layer.id}-${slot.xml}") },
            onDone = state::endGesture,
        )
    }
}

@Composable
private fun KeyframeTrackCard(
    state: EditorState,
    layer: Layer,
    ref: PropRef,
    onOpenEasing: () -> Unit,
) {
    val keys = layer.keyframes(ref)
    if (keys.isEmpty()) return
    val fps = state.scene.fps
    val playheadFrame = state.frame
    val keyFrames = remember(keys, layer.startTime, layer.endTime, fps) {
        keys.map { kf ->
            val ms = layer.timeOf(kf.t)
            val f = state.scene.frameAt(ms)
            Triple(kf, ms, f)
        }
    }
    var selectedFrame by remember(layer.id, ref, keyFrames.size) {
        mutableIntStateOf(
            keyFrames.firstOrNull { it.third == playheadFrame }?.third
                ?: keyFrames.minByOrNull { kotlin.math.abs(it.third - playheadFrame) }?.third
                ?: playheadFrame,
        )
    }
    val hasGen = keys.any { it.gen != null }
    val minFrame = state.scene.frameAt(layer.startTime)
    val maxFrame = state.scene.frameAt(layer.endTime)
    val activeFrame = keyFrames.firstOrNull { it.third == playheadFrame }?.third
        ?: keyFrames.firstOrNull { it.third == selectedFrame }?.third
        ?: keyFrames.first().third

    Column(
        Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(Am.Field)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                refHubLabel(state, layer, ref),
                Modifier.weight(1f),
                color = Am.OnDark,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hasGen) {
                Box(
                    Modifier
                        .clip(PillShape)
                        .background(Am.Accent.copy(alpha = 0.16f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(stringResource(R.string.keyframe_generated_tag), color = Am.Accent, fontSize = 10.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            keyFrames.forEach { (kf, ms, f) ->
                val active = f == playheadFrame || f == activeFrame
                Box(
                    Modifier
                        .height(32.dp)
                        .clip(PillShape)
                        .background(if (active) Am.Accent.copy(alpha = 0.18f) else Am.PanelInset)
                        .then(if (active) Modifier.border(1.dp, Am.Accent, PillShape) else Modifier)
                        .clickable {
                            selectedFrame = f
                            state.frame = f
                        }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val label = stringResource(R.string.keyframe_frame_label, f)
                    val time = TimelineMath.timecode(ms, fps)
                    Text(
                        if (kf.gen != null) "$label · $time*" else "$label · $time",
                        color = if (active) Am.Accent else Am.OnDark,
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            val canEarlier = activeFrame > minFrame
            val canLater = activeFrame < maxFrame
            SmallActionPill(
                label = stringResource(R.string.keyframe_nudge_earlier),
                enabled = canEarlier,
                modifier = Modifier.weight(1f).testTag("keyframe_nudge_earlier"),
                onClick = {
                    val nextFrame = (activeFrame - 1).coerceAtLeast(minFrame)
                    state.edit { s -> s.update(layer.id) { cur -> cur.withKeyframesMoved(activeFrame, nextFrame, s, KeyScope(ref)) } }
                    selectedFrame = nextFrame
                    state.frame = nextFrame
                },
            )
            SmallActionPill(
                label = stringResource(R.string.keyframe_nudge_later),
                enabled = canLater,
                modifier = Modifier.weight(1f).testTag("keyframe_nudge_later"),
                onClick = {
                    val nextFrame = (activeFrame + 1).coerceAtMost(maxFrame)
                    state.edit { s -> s.update(layer.id) { cur -> cur.withKeyframesMoved(activeFrame, nextFrame, s, KeyScope(ref)) } }
                    selectedFrame = nextFrame
                    state.frame = nextFrame
                },
            )
            val scopedAtPlayhead = layer.at(state.sampleMs, fps)
            val onKey = scopedAtPlayhead.onKeyframe(ref)
            SmallActionPill(
                label = stringResource(if (onKey) R.string.a11y_remove_keyframe else R.string.a11y_add_keyframe),
                modifier = Modifier.weight(1.4f).testTag("keyframe_toggle_button"),
                onClick = {
                    val fallback = layer.element(ref)?.get("value") ?: keys.first().v
                    state.edit { s -> s.update(layer.id, state.sampleMs) { cur -> cur.withKeyframeToggled(ref, fallback) } }
                },
            )
            SmallActionPill(
                label = stringResource(R.string.a11y_easing),
                enabled = keys.size >= 2,
                modifier = Modifier.weight(1f).testTag("keyframe_easing_button"),
                onClick = onOpenEasing,
            )
        }
    }
}

@Composable
private fun SmallActionPill(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .height(36.dp)
            .alpha(if (enabled) 1f else DimAlpha)
            .clip(PillShape)
            .background(Am.Button)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = Am.OnDark, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun refHubLabel(state: EditorState, layer: Layer, ref: PropRef): String {
    if (ref.kind == PropRef.Kind.Effect) {
        val effectNode = layer.effects.getOrNull(ref.effectIndex)
        val effectId = effectNode?.get("id")
        val fxName = effectId?.let { state.engine.effects.value.find(it)?.name }
        return if (!fxName.isNullOrBlank()) "$fxName · ${ref.name}" else "${ref.effectIndex + 1} · ${ref.name}"
    }
    return when (ref.name) {
        "location" -> stringResource(R.string.history_position)
        "scale" -> stringResource(R.string.history_size)
        "rotation" -> stringResource(R.string.history_rotation)
        "opacity" -> stringResource(R.string.history_opacity)
        "skew" -> stringResource(R.string.a11y_tab_skew)
        "tilt" -> stringResource(R.string.a11y_tab_tilt)
        "pivot" -> stringResource(R.string.a11y_tab_pivot)
        else -> ref.name
    }
}
