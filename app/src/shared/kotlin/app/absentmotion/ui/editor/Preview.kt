package app.absentmotion.ui.editor

import androidx.compose.ui.semantics.contentDescription
import app.absentmotion.ui.adaptive.deskLayout
import androidx.compose.ui.semantics.semantics
import app.absentmotion.ui.theme.pressShape
import android.graphics.Rect
import android.os.Build
import app.absentmotion.platform.SystemClock
import app.absentmotion.platform.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import app.absentmotion.editor.EditorPanel
import app.absentmotion.editor.EditorState
import app.absentmotion.editor.activeCropBox
import app.absentmotion.editor.cameraDragged
import app.absentmotion.editor.clearSelection
import app.absentmotion.editor.switchLayer
import app.absentmotion.editor.viewedCamera
import app.absentmotion.editor.MultiSelect
import app.absentmotion.editor.place
import app.absentmotion.editor.withWorldLocation
import app.absentmotion.editor.movedTogether
import app.absentmotion.editor.setCrop
import app.absentmotion.model.cropBox
import app.absentmotion.model.cropIndex
import app.absentmotion.model.cropRatio
import app.absentmotion.editor.inverseMap
import app.absentmotion.editor.LayerPoints
import app.absentmotion.editor.projected
import app.absentmotion.model.Pt
import app.absentmotion.platform.Matrix
import app.absentmotion.engine.PreviewView
import app.absentmotion.model.withGradient
import app.absentmotion.model.gradient
import app.absentmotion.model.PropRef
import app.absentmotion.ui.editor.panels.EyedropperLoupe
import app.absentmotion.ui.editor.panels.SnapScene
import app.absentmotion.ui.editor.panels.pivotFrame
import app.absentmotion.ui.editor.panels.previewSnapAxes
import app.absentmotion.ui.editor.panels.snapScene
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.presence
import app.absentmotion.ui.theme.Presence
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import app.absentmotion.R
import app.absentmotion.ui.HoldName
import app.absentmotion.ui.editor.selection.SelectionFrame
import app.absentmotion.ui.editor.selection.SelectionQuad
import app.absentmotion.ui.editor.selection.TransformController
import app.absentmotion.ui.editor.selection.TransformGestureCallbacks
import app.absentmotion.ui.editor.selection.TransformGestureProcessor
import app.absentmotion.ui.editor.selection.TransformMath
import app.absentmotion.ui.editor.selection.TransformState
import app.absentmotion.ui.editor.selection.runSelectionTransformGesture

internal val EditorState.livePanel get() = if (selectedId == null) EditorPanel.Tools else panel

internal fun previewFrame(width: Float, height: Float, reserve: Float, sceneW: Float, sceneH: Float, zoom: Float, pan: Offset): Triple<Float, Float, Float> {
    val free = width - reserve.coerceAtMost(width / 2f)
    val fit = if (width == 0f) 1f else min(free / sceneW, height / sceneH)
    val scale = fit * zoom
    val dx = min(width / 2f, free - sceneW * fit / 2f) - (sceneW / 2 - pan.x) * scale
    val dy = height / 2 - (sceneH / 2 - pan.y) * scale
    return Triple(scale, dx, dy)
}

private val SameFloats = object : androidx.compose.runtime.SnapshotMutationPolicy<FloatArray?> {
    override fun equivalent(a: FloatArray?, b: FloatArray?) = a contentEquals b
}

@Composable
fun Preview(state: EditorState, modifier: Modifier = Modifier, reserveEnd: Dp = 0.dp) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val scene = state.scene
    val editingText = state.livePanel == EditorPanel.EditText
    val mediaRevision by state.engine.mediaRevision.collectAsState()
    val fixedView = state.drawing is app.absentmotion.editor.TrackMode || state.drawing is app.absentmotion.editor.FaceMode
    val viewZoom = if (fixedView) 1f else state.canvasZoom
    val viewPan = if (fixedView) Offset.Zero else state.canvasPan
    val (scale, dx, dy) = previewFrame(size.width.toFloat(), size.height.toFloat(), with(LocalDensity.current) { reserveEnd.toPx() }, scene.width.toFloat(), scene.height.toFloat(), viewZoom, viewPan)
    val transformState = remember(state) { TransformState() }
    val transformController = remember(state, transformState) { TransformController(state, transformState) }
    var specialGestureActive by remember { mutableStateOf(false) }
    val divisor = 1
    val quality = 1f
    val selection = if (MultiSelect.ids.isNotEmpty()) MultiSelect.ids.toList() else listOfNotNull(state.selectedId)
    val refPx = if (LocalWide.current) LocalDensity.current.density * PhoneWidth.value / 1080f else 0f

    var tapGeneration by remember { mutableIntStateOf(0) }
    val handles = when {
        state.drawing != null -> state.drawing!!.handlesCode
        state.livePanel == EditorPanel.Crop -> HIDDEN
        specialGestureActive || transformState.isTransforming -> HIDDEN
        state.livePanel == EditorPanel.MoveTransform && state.keyTarget?.ref == PropRef.Location -> -2
        state.livePanel == EditorPanel.Effects -> -1
        state.livePanel != EditorPanel.Tools -> -1
        else -> -1
    }
    val shownId = state.selectedId?.takeIf { handles != HIDDEN && !editingText } ?: 0
    var blurSettled by remember { mutableStateOf(false) }
    val blurred = remember(state.scene) { state.scene.node.hasEffect(setOf("absent.motionblur", "absent.shutterblur")) }
    LaunchedEffect(state.scene, blurred) {
        snapshotFlow { state.timeMs to state.playing }.collectLatest { (_, playing) ->
            blurSettled = false
            if (!playing && blurred) { kotlinx.coroutines.delay(300); blurSettled = true }
        }
    }
    val baseView = if (size.width > 0) PreviewView(
        0, scale * quality, dx * quality, dy * quality, shownId, handles,
        pixels = state.pixelMode, divisor = divisor, gridSpacing = if (state.gridMode) state.gridSpacing.toFloat() else 0f,
        solo = state.soloMode, soloIds = selection, camera = state.cameraMode, guides = state.snapGuides, refPx = refPx * quality,
        accurateBlur = state.settings.fullMotionBlur || blurSettled,
    ) else null
    LaunchedEffect(baseView) {
        if (baseView != null) {
            snapshotFlow { if (state.playing) state.timeMs else state.sampleMs }.collect { timeMs ->
                state.engine.setView(baseView.copy(timeMs = timeMs).also { state.previewView = it })
            }
        }
    }

    var quad by remember { mutableStateOf<FloatArray?>(null, SameFloats) }
    var plane by remember { mutableStateOf<FloatArray?>(null, SameFloats) }
    var world by remember { mutableStateOf<FloatArray?>(null, SameFloats) }
    var quadFor by remember { mutableStateOf<Any?>(null) }
    val hasCamera = remember(state.scene) { state.scene.layers.any { it.kind == "camera" } }
    LaunchedEffect(hasCamera) { if (hasCamera) state.cameraMode = true }
    val cropping = state.livePanel == EditorPanel.Crop
    val shownChange = state.previewChange
    val realCropping = cropping && state.cropPage == 1
    LaunchedEffect(state.selectedId, scene, mediaRevision, state.cameraMode, cropping, shownChange, realCropping) {
        if (quadFor != listOf(state.selectedId, cropping, shownChange, realCropping)) {
            quadFor = listOf(state.selectedId, cropping, shownChange, realCropping)
            quad = null
            plane = null
            world = null
        }
        if (cropping && shownChange == null && !realCropping) return@LaunchedEffect
        snapshotFlow { state.sampleMs.takeUnless { state.playing } }.collectLatest { timeMs ->
            if (timeMs == null) return@collectLatest
            quad = state.selectedId?.let { state.engine.layerQuad(it, timeMs) }
            val matrices = state.selectedId?.let { state.engine.layerMatrix(it, timeMs) }
            plane = matrices?.copyOfRange(9, 18)
            world = matrices?.copyOfRange(0, 9)
        }
    }

    var multiBox by remember { mutableStateOf<FloatArray?>(null, SameFloats) }
    var multiMoving by remember { mutableStateOf(false) }
    val multiIds = MultiSelect.ids
    LaunchedEffect(multiIds, scene, mediaRevision) {
        if (multiIds.isEmpty()) { multiBox = null; return@LaunchedEffect }
        snapshotFlow { state.sampleMs.takeUnless { state.playing } }.collectLatest { timeMs ->
            if (timeMs == null) return@collectLatest
            val boxes = multiIds.mapNotNull { state.engine.layerBounds(it, timeMs) }
            multiBox = if (boxes.isEmpty()) null else floatArrayOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] })
        }
    }

    val adjust = state.pointAdjust.takeIf { state.livePanel == EditorPanel.Effects }
    var hint by remember { mutableStateOf(false) }
    var hintLabel by remember { mutableStateOf("") }
    adjust?.let { hintLabel = it.label }
    LaunchedEffect(adjust) {
        hint = adjust != null
        if (adjust != null) { delay(2500); hint = false }
    }

    val scope = rememberCoroutineScope()
    val snapScene by produceState<SnapScene?>(null, state.selectedId, state.scene.layers, state.playing) {
        val id = state.selectedId ?: return@produceState
        if (state.playing) return@produceState
        snapshotFlow { state.sampleMs }.collectLatest { delay(120); value = state.snapScene(id) }
    }
    val currentScale by rememberUpdatedState(scale)
    val currentOffset by rememberUpdatedState(Offset(dx, dy))
    val currentSnapScene by rememberUpdatedState(snapScene)
    val currentPlane by rememberUpdatedState(plane)

    val view = LocalView.current
    val screenDensity = LocalDensity.current.density
    val focusManager = LocalFocusManager.current
    var origin by remember { mutableStateOf(Offset.Zero) }
    val selectedLayer = state.selected
    val liveQuad = remember(scene, state.selectedId, state.sampleMs, state.playing) {
        val id = state.selectedId ?: return@remember null
        if (state.playing) return@remember null
        TransformMath.computeLayerQuad(scene, id, state.sampleMs)
    } ?: quad
    val edgeQuad = liveQuad.takeUnless { state.playing }
    val edgePoints = if (edgeQuad == null || state.selectedId == null) emptyList() else {
        val corners = List(4) { Offset(edgeQuad[2 * it], edgeQuad[2 * it + 1]) * scale + Offset(dx, dy) }
        if (state.livePanel == EditorPanel.Crop) state.activeCropBox(state.selected)?.let { cropHandles(corners, it) }.orEmpty() else corners
    }
    DisposableEffect(view, edgePoints, origin) {
        if (Build.VERSION.SDK_INT >= 29) {
            view.systemGestureExclusionRects = GestureEdges.bands(edgePoints.map { it + origin }, view.width.toFloat(), screenDensity).map { Rect(it.left.toInt(), it.top.toInt(), it.right.toInt(), it.bottom.toInt()) }
        }
        onDispose { if (Build.VERSION.SDK_INT >= 29) view.systemGestureExclusionRects = emptyList() }
    }

    var wheelEnd by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val wheelView = if (!deskLayout || fixedView) Modifier else app.absentmotion.platform.previewWheel { delta, at, zoom, alt, shift ->
        if (alt && !zoom && state.selectedId != null && !state.playing) {
            val amount = if (delta.y != 0f) delta.y else delta.x
            if (shift) state.editSelected(key = WHEEL_KEY) { it.withRotation(it.rotation + wheelTurn(amount)) }
            else wheelScaleLayer(state, at, wheelFactor(amount), plane, scale, Offset(dx, dy))
            wheelEnd?.cancel()
            val wheelNode = state.scene.node
            wheelEnd = scope.launch { delay(WHEEL_IDLE_MS); if (state.scene.node === wheelNode) state.endGesture() }
        } else if (zoom || alt) {
            val next = (state.canvasZoom * kotlin.math.exp(-delta.y * 0.1f)).coerceIn(0.01f, 64f)
            val about = (at - Offset(dx, dy)) / scale - Offset(state.scene.width / 2f, state.scene.height / 2f)
            state.canvasPan = pinchedPan(state.canvasPan, about, next / state.canvasZoom)
            state.canvasZoom = next
            state.zoomShown++
        } else {
            state.canvasPan -= delta * (40f / scale)
            state.zoomShown++
        }
    }
    val panScale by rememberUpdatedState(scale)
    val middlePan = if (!deskLayout || fixedView) Modifier else Modifier.pointerInput(state) {
        awaitPointerEventScope {
            var last: Offset? = null
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull() ?: continue
                val from = last
                if (from == null) {
                    if (event.type != PointerEventType.Press || !event.buttons.isTertiaryPressed) continue
                    app.absentmotion.platform.dragPastEdgeNow()
                    last = change.position
                    state.zoomShown++
                } else if (event.buttons.isTertiaryPressed) {
                    state.canvasPan += (change.position - from) / panScale
                    last = change.position
                } else last = null
                event.changes.forEach { it.consume() }
            }
        }
    }
    var touching by remember { mutableStateOf(false) }
    val touchWatch = Modifier.pointerInput(Unit) {
        awaitPointerEventScope { while (true) touching = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed } }
    }
    Box(modifier.background(Am.PreviewBg).onSizeChanged { size = it }.onGloballyPositioned { origin = it.positionInRoot() }.then(wheelView).then(middlePan).then(touchWatch)) {
        app.absentmotion.platform.SceneSurface(state.engine, divisor, size, Modifier.fillMaxSize(), stillKey = state) { state.previewSurface = it }
        if (state.countInRemaining > 0) Text(
            state.countInRemaining.toString(), Modifier.align(Alignment.Center), color = Color.White,
            fontSize = 96.sp, fontWeight = FontWeight.Bold, style = TextStyle(shadow = Shadow(Color.Black, Offset(2f, 2f), 8f)),
        )
        Box(
            Modifier.fillMaxSize().pointerInput(state) {
                var lastTwoFingerTap = -1_000_000L
                awaitEachGesture {
                    val down = awaitFirstDown()
                    tapGeneration++
                    if (deskLayout && app.absentmotion.platform.textFieldFocused()) focusManager.clearFocus()
                    val canvasGesture = (state.selectedId == null && MultiSelect.ids.isEmpty()) || state.panZoomMode || state.livePanel == EditorPanel.Crop
                    val multi = MultiSelect.ids.takeIf { it.isNotEmpty() && state.selectedId == null && !canvasGesture && !state.playing && state.drawing == null }
                    val multiFrom = multi?.let { state.scene }
                    val multiQuad = multi?.let { multiBox }?.let { b -> listOf(Offset(b[0], b[1]), Offset(b[2], b[1]), Offset(b[2], b[3]), Offset(b[0], b[3])).map { it * currentScale + currentOffset } }
                    val multiCorner = multiQuad?.let { HandleHit.at(it, down.position, HandleHit.reach(it, density)) } ?: -1
                    val multiGrab = if (multiCorner >= 0 && multiQuad != null) multiQuad[multiCorner] - down.position else Offset.Zero
                    var multiShift = Offset.Zero
                    var multiZoom = 1f
                    var fingers = 1
                    var drifted = false
                    val starts = HashMap<PointerId, Offset>()
                    val startLayer = state.selected
                    val shownQuad = startLayer?.let { TransformMath.computeLayerQuad(state.scene, it.id, state.sampleMs) } ?: quad
                    val cropPage = state.cropPage
                    val frameQuad = shownQuad?.let { q -> startLayer?.let { if (state.livePanel == EditorPanel.Crop && cropPage == 1) q else uncroppedQuad(q, it) } ?: q }
                    val startQuad = (if (state.livePanel == EditorPanel.ColorFill) frameQuad else shownQuad)?.takeUnless { state.playing }
                        ?.let { q -> List(4) { Offset(q[2 * it], q[2 * it + 1]) * currentScale + currentOffset } }
                    val adjusting = state.pointAdjust.takeIf { state.livePanel == EditorPanel.Effects }
                    val cropFrom = if (state.livePanel == EditorPanel.Crop && startQuad != null) state.activeCropBox(startLayer) else null
                    val cropGrab = if (cropFrom != null && startQuad != null) cropGrabAt(startQuad, cropFrom, down.position, density) else -1
                    val cropLock = state.cropAspect?.let { r -> startQuad?.let { q -> cropRatio(r, (q[1] - q[0]).getDistance(), (q[3] - q[0]).getDistance()) } }
                    val turning = state.turner
                    val points = state.layerPoints.takeIf { startLayer != null && !state.playing && !state.panZoomMode }
                    val worldView = world?.takeUnless { state.playing }?.let { v -> Matrix().apply { setValues(v) } }?.takeIf { it.invert(Matrix()) }
                    fun onScreen(p: Pt): Offset? = if (points?.scene == true) Offset(p.x, p.y).takeIf { it.x.isFinite() && it.y.isFinite() }?.let { it * currentScale + currentOffset }
                        else world?.takeIf { worldView != null }?.projected(p)?.let { Offset(it.x, it.y) * currentScale + currentOffset }
                    fun inLayer(at: Offset): Pt? = worldView?.inverseMap(((at - currentOffset) / currentScale).let { Pt(it.x, it.y) })
                    val adjustBox = if (adjusting != null && worldView != null) world?.let { pivotFrame(it, frameQuad).box } else null
                    val gradientMode = startLayer != null && startQuad != null && !state.panZoomMode && state.livePanel == EditorPanel.ColorFill && startLayer.fillType == "gradient"
                    val pointGrab = if (gradientMode) -1 else points?.points?.indices?.mapNotNull { i -> onScreen(points.points[i])?.let { i to (it - down.position).getDistance() } }
                        ?.filter { it.second < 24.dp.toPx() }?.minByOrNull { it.second }?.first ?: -1
                    val grabOffset = if (pointGrab >= 0) (onScreen(points!!.points[pointGrab]) ?: down.position) - down.position else Offset.Zero
                    if (pointGrab >= 0) points?.pick?.invoke(pointGrab)
                    val gradientHandle = if (pointGrab < 0 && gradientMode) nearestGradientHandle(startLayer, startQuad, down.position) else -1
                    val grab = if (gradientHandle >= 10 && startLayer != null && startQuad != null) startLayer.gradient.let { g ->
                        boxPoint(startQuad, if (gradientHandle == 10) g.x0 else g.x1, if (gradientHandle == 10) g.y0 else g.y1) - down.position
                    } else Offset.Zero

                    val useSpecialMode = multi != null ||
                        pointGrab >= 0 ||
                        gradientHandle >= 10 ||
                        adjusting != null ||
                        cropFrom != null ||
                        canvasGesture ||
                        turning != null ||
                        startLayer?.kind == "camera"

                    if (!useSpecialMode) {
                        val selectionBounds = SelectionQuad.fromSceneQuad(shownQuad, currentScale, currentOffset)
                        val transformBounds = selectionBounds?.takeIf {
                            startLayer != null &&
                                !state.playing &&
                                state.drawing == null &&
                                startLayer.kind != "camera" &&
                                startLayer.kind != "audio"
                        }
                        val twoFingerPaddingPx = 28.dp.toPx()
                        val processor = TransformGestureProcessor(
                            state = transformState,
                            callbacks = object : TransformGestureCallbacks {
                                override fun isOnCornerControl(position: Offset): Boolean = false

                                override fun isInsideCentralArea(position: Offset): Boolean =
                                    transformBounds?.contains(position) == true

                                override fun canStartTwoFinger(p1: Offset, p2: Offset): Boolean {
                                    val bounds = transformBounds ?: return false
                                    val mid = (p1 + p2) / 2f
                                    return bounds.contains(p1, twoFingerPaddingPx) ||
                                        bounds.contains(p2, twoFingerPaddingPx) ||
                                        bounds.contains(mid, twoFingerPaddingPx)
                                }

                                override fun onPositionBegin() {
                                    val layer = startLayer ?: return
                                    val axes = currentSnapScene
                                        ?.takeIf { it.id == layer.id && currentPlane.isFlat() && !state.playing }
                                        ?.let { state.scene.previewSnapAxes(layer, state.sampleMs, it, SnapReach.toPx() / currentScale) }
                                    transformController.beginPosition(axes)
                                }

                                override fun onPositionDrag(totalDelta: Offset) {
                                    transformController.updatePosition(totalDelta, currentScale)
                                }

                                override fun onTwoFingerBegin() {
                                    transformController.beginTwoFinger()
                                }

                                override fun onTwoFingerTransform(scaleFactor: Float, rotationDeltaDeg: Float) {
                                    transformController.updateTwoFinger(scaleFactor, rotationDeltaDeg)
                                }

                                override fun onCommitCurrentTransform() {
                                    transformController.commitActiveStep()
                                }

                                override fun onSessionComplete(cancelled: Boolean) {
                                    transformController.finishSession(cancelled)
                                }

                                override fun onSingleTap(position: Offset) {
                                    if (state.livePanel != EditorPanel.EditText && state.livePanel != EditorPanel.Crop) {
                                        val point = (position - currentOffset) / currentScale
                                        val generation = ++tapGeneration
                                        scope.launch {
                                            val hit = state.tapTarget(point.x, point.y)
                                            if (generation != tapGeneration) return@launch
                                            if (hit == 0L) {
                                                state.clearSelection()
                                            } else if (MultiSelect.active) {
                                                MultiSelect.toggle(hit)
                                            } else {
                                                state.switchLayer(hit)
                                            }
                                        }
                                    }
                                }
                            },
                        )
                        runSelectionTransformGesture(currentEvent, processor)
                        return@awaitEachGesture
                    }

                    var moved = false
                    var held = Offset.Zero
                    var cancelled = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed } && event.changes.any { it.isConsumed }) cancelled = true
                        val pan = event.calculatePan()
                        val zoom = event.calculateZoom()
                        val position = event.changes.first().position
                        fingers = maxOf(fingers, event.changes.size)
                        if (!drifted) drifted = event.changes.any { (it.position - starts.getOrPut(it.id) { it.position }).getDistance() > viewConfiguration.touchSlop }
                        if (!moved) {
                            moved = event.changes.size > 1 || (position - down.position).getDistance() > viewConfiguration.touchSlop
                            if (!moved) held += pan
                        }
                        if (moved && startLayer != null && state.selectedId != startLayer.id) {
                            held = Offset.Zero
                        } else if (moved && multi != null && multiFrom != null) {
                            multiMoving = true
                            val ms = state.sampleMs
                            if (multiCorner >= 0 && multiQuad != null) {
                                val centre = (multiQuad[0] + multiQuad[2]) / 2f
                                val factor = if (fingers == 1) multiCornerScale(multiCorner, multiQuad, centre, position + multiGrab, 8.dp.toPx()) else null
                                if (factor != null) {
                                    val about = (centre - currentOffset) / currentScale
                                    state.edit(MULTI_KEY) { multiFrom.movedTogether(multi, ms, about.x, about.y, factor, 0f, 0f) }
                                }
                            } else {
                                val centroid = event.calculateCentroid(useCurrent = false)
                                if (centroid.isSpecified && (zoom != 1f || pan + held != Offset.Zero)) {
                                    val about = (centroid - currentOffset) / currentScale
                                    multiShift = about + (multiShift - about) * zoom + (pan + held) / currentScale
                                    held = Offset.Zero
                                    multiZoom *= zoom
                                    state.edit(MULTI_KEY) { multiFrom.movedTogether(multi, ms, 0f, 0f, multiZoom, multiShift.x, multiShift.y) }
                                }
                            }
                        } else if (moved && pointGrab >= 0 && points != null && fingers == 1) {
                            specialGestureActive = true
                            inLayer(position + grabOffset)?.let { points.move(pointGrab, it) }
                        } else if (moved && startLayer != null && gradientHandle >= 10 && startQuad != null) {
                            if (fingers == 1) {
                                specialGestureActive = true
                                val (u, v) = boxFraction(startQuad, position + grab)
                                state.editSelected("gradient-handle") { l ->
                                    val g = l.gradient
                                    l.withGradient(if (gradientHandle == 10) g.copy(x0 = u, y0 = v) else g.copy(x1 = u, y1 = v))
                                }
                            }
                        } else if (moved && adjusting != null) {
                            hint = false
                            val step = pan + held
                            held = Offset.Zero
                            if (step != Offset.Zero) {
                                val from = inLayer(position - step)
                                val to = inLayer(position)
                                val width = adjustBox?.let { it[2] - it[0] } ?: 0f
                                val height = adjustBox?.let { it[3] - it[1] } ?: 0f
                                if (!adjusting.scene && from != null && to != null && width > 0f && height > 0f) adjusting.move(to.x - from.x, to.y - from.y, width, height)
                                else (step / currentScale).let { adjusting.move(it.x, it.y, state.scene.width.toFloat(), state.scene.height.toFloat()) }
                            }
                        } else if (moved && cropFrom != null && startQuad != null && cropGrab >= 0 && fingers == 1) {
                            val d = boxFraction(startQuad, position) - boxFraction(startQuad, down.position)
                            val next = if (cropGrab == CROP_INSIDE) cropFrom.moved(d.x, d.y) else cropFrom.dragged(cropGrab, d.x, d.y, cropLock)
                            if (cropPage == 1) state.realCropBox = next else state.setCrop(next, "crop-drag")
                        } else if (moved && canvasGesture && (event.changes.size > 1 || deskLayout)) {
                            val move = (pan + held) / currentScale
                            held = Offset.Zero
                            val next = (state.canvasZoom * zoom).coerceIn(0.01f, 64f)
                            val centroid = event.calculateCentroid(useCurrent = false)
                            val about = if (centroid.isSpecified) (centroid - currentOffset) / currentScale - Offset(state.scene.width / 2f, state.scene.height / 2f) else Offset.Zero
                            state.canvasPan = pinchedPan(state.canvasPan + move, about, next / state.canvasZoom)
                            state.canvasZoom = next
                            state.zoomShown++
                        } else if (moved && state.livePanel == EditorPanel.Crop) {
                            held = Offset.Zero
                        } else if (moved && startLayer?.kind == "camera" && !(canvasGesture && fingers > 1)) {
                            specialGestureActive = true
                            val move = (pan + held) / currentScale
                            held = Offset.Zero
                            val lens = state.cameraMode && state.scene.viewedCamera(state.sampleMs)?.id == startLayer.id
                            state.editSelected(key = "preview-gesture") { state.scene.cameraDragged(it, state.sampleMs, move.x, move.y, zoom, lens) }
                        } else if (moved && turning != null && !(canvasGesture && fingers > 1)) {
                            specialGestureActive = true
                            turning(if (fingers > 1) Offset.Zero else (pan + held) / density, if (fingers > 1) event.calculateRotation() else 0f)
                            held = Offset.Zero
                        }
                        if (moved) event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } while (event.changes.any { it.pressed })
                    specialGestureActive = false
                    multiMoving = false
                    if (canvasGesture && fingers == 2 && !drifted) {
                        if (down.uptimeMillis - lastTwoFingerTap < viewConfiguration.doubleTapTimeoutMillis) {
                            state.resetCanvasView()
                            lastTwoFingerTap = -1_000_000L
                        } else if (SystemClock.uptimeMillis() - down.uptimeMillis < viewConfiguration.doubleTapTimeoutMillis) {
                            lastTwoFingerTap = SystemClock.uptimeMillis()
                        }
                    }
                    val tapped = if (!moved && pointGrab < 0 && fingers == 1 && points?.tap != null && startQuad != null) {
                        inLayer(down.position)?.takeIf { v -> points.source(v).let(::onScreen)?.let { inside(startQuad, it) } == true }
                    } else null
                    if (cancelled) {
                        if (moved) {
                            listOf<Any>("preview-gesture", "gradient-handle", "crop-drag", "turn", MULTI_KEY).forEach { state.cancelGesture(it) }
                        }
                        state.endGesture()
                    } else if (moved) {
                        state.endGesture()
                    } else if (pointGrab >= 0) {
                        state.endGesture()
                    } else if (tapped != null) {
                        points?.tap?.invoke(tapped)
                    } else if (gradientHandle < 0 && state.livePanel != EditorPanel.EditText && state.livePanel != EditorPanel.Crop) {
                        val point = (down.position - currentOffset) / currentScale
                        val generation = ++tapGeneration
                        scope.launch {
                            val hit = state.tapTarget(point.x, point.y)
                            if (generation != tapGeneration) return@launch
                            if (hit == 0L) {
                                state.clearSelection()
                            } else if (MultiSelect.active) {
                                MultiSelect.toggle(hit)
                            } else {
                                state.switchLayer(hit)
                            }
                        }
                    }
                }
            },
        )
        if (selectedLayer != null && selectedLayer.kind != "camera" && selectedLayer.kind != "audio" && !state.playing && state.drawing == null && state.livePanel != EditorPanel.Crop && !state.panZoomMode && state.pointAdjust == null) {
            val frameSource = if (editingText || state.panel == EditorPanel.ColorFill) {
                liveQuad?.let { uncroppedQuad(it, selectedLayer) }
            } else {
                liveQuad
            }
            val selectionQuad = SelectionQuad.fromSceneQuad(frameSource, scale, Offset(dx, dy))
            SelectionFrame(
                quad = selectionQuad,
                outlineColor = if (editingText) Am.Accent else Color.White,
            )
        }
        if (multiIds.isNotEmpty() && state.selectedId == null && !multiMoving && !state.playing && state.drawing == null) multiBox?.let { b ->
            MultiSelectionBox(b, scale, Offset(dx, dy), if (refPx > 0f) refPx else size.width / 1080f)
        }
        Presence(hint) { SwipeHint(hintLabel, Modifier.align(Alignment.Center).presence()) }
        if (state.drawing == null) CanvasZoomHud(state, Modifier.align(Alignment.TopStart))
        Presence(state.cameraTip && !LocalWide.current) { CameraTip(state, Modifier.align(Alignment.BottomEnd).presence()) }
        EyedropperLoupe(state, Modifier.fillMaxSize())
        val frame = liveQuad.takeUnless { state.playing }?.takeIf { editingText || state.panel == EditorPanel.ColorFill }?.let { q -> state.selected?.let { uncroppedQuad(q, it) } ?: q }
        GradientHandles(state, frame, scale, Offset(dx, dy))
        CropOverlay(state, liveQuad.takeUnless { state.playing }, scale, Offset(dx, dy))
        CropAutoView(state, liveQuad.takeUnless { state.playing }, size, with(LocalDensity.current) { reserveEnd.toPx() }, touching)
        state.layerPoints?.let { points -> (world ?: FlatPlane.takeIf { points.scene })?.takeUnless { state.playing }?.let { LayerPointsOverlay(points, it, scale, Offset(dx, dy)) } }
    }
}

@Composable
private fun CanvasZoomHud(state: EditorState, modifier: Modifier) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(state.zoomShown) {
        if (state.zoomShown == 0) return@LaunchedEffect
        shown.snapTo(1f)
        delay(100)
        shown.animateTo(0f, tween(2000))
    }
    val selected = state.selectedId != null || MultiSelect.ids.isNotEmpty()
    Column(modifier.padding(start = 10.dp, top = 10.dp).width(50.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val press = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
        val zoomLabel = stringResource(R.string.camerapanel_zoom)
        Box(
            Modifier.size(40.dp).alpha(if (selected) 1f else shown.value)
                .then(if (selected) Modifier.semantics { contentDescription = zoomLabel }.clickable(press, null, role = androidx.compose.ui.semantics.Role.Button) { state.panZoomMode = !state.panZoomMode } else Modifier),
            Alignment.Center,
        ) {
            Box(Modifier.pressShape(press, RoundedCornerShape(3.dp))) { CanvasZoomIcon(on = state.panZoomMode, guide = !selected) }
            if (selected) HoldName(zoomLabel)
        }
        Text(
            "${(state.canvasZoom * 100).toInt()}%", Modifier.alpha(shown.value), color = Am.Caption.copy(alpha = 0.6f), fontSize = 12.sp,
            fontWeight = FontWeight.Bold, maxLines = 1,
            style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 3f), fontFamily = androidx.compose.material3.LocalTextStyle.current.fontFamily),
        )
    }
}

@Composable
private fun SwipeHint(label: String, modifier: Modifier) {
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.size(175.dp, 110.dp).clip(shape).background(Color(0xB3222222)).border(0.7.dp, Am.PreviewBg.copy(alpha = 0.8f), shape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val length = 21.dp.toPx()
            val head = 6.dp.toPx()
            val width = 1.2.dp.toPx()
            val tips = listOf(
                Offset(0f, -1f) to Offset(size.width / 2, 10.dp.toPx()), Offset(0f, 1f) to Offset(size.width / 2, size.height - 10.dp.toPx()),
                Offset(-1f, 0f) to Offset(15.dp.toPx(), size.height / 2), Offset(1f, 0f) to Offset(size.width - 15.dp.toPx(), size.height / 2),
            )
            for ((dir, tip) in tips) {
                val side = Offset(dir.y, dir.x)
                drawLine(Color.White, tip, tip - dir * length, width, StrokeCap.Round)
                drawLine(Color.White, tip, tip - dir * head + side * head, width, StrokeCap.Round)
                drawLine(Color.White, tip, tip - dir * head - side * head, width, StrokeCap.Round)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.drag_to_adjust), color = Color.White, fontSize = deskSp(11f), lineHeight = 14.sp, maxLines = 1)
            Text(label, color = Am.Accent, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

private val SnapReach = 16.dp
private val FlatPlane = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

internal fun FloatArray?.isFlat(): Boolean = this == null || size == 9 && indices.all { abs(this[it] - FlatPlane[it]) < 1e-3f }
private const val HIDDEN = -11

private fun multiCornerScale(corner: Int, corners: List<Offset>, pivot: Offset, now: Offset, reach: Float): Float? {
    if (corner !in 0..3) return null
    val grabbed = corners[corner] - pivot
    if (grabbed.getDistance() < reach) return null
    return ((now - pivot).getDistance() / grabbed.getDistance()).coerceAtLeast(0.01f)
}

internal const val MULTI_KEY = "preview-multi"

@Composable
private fun MultiSelectionBox(box: FloatArray, scale: Float, offset: Offset, px: Float) {
    Canvas(Modifier.fillMaxSize().clipToBounds()) {
        val corners = listOf(Offset(box[0], box[1]), Offset(box[2], box[1]), Offset(box[2], box[3]), Offset(box[0], box[3])).map { it * scale + offset }
        val outline = Path().apply { moveTo(corners[0].x, corners[0].y); corners.drop(1).forEach { lineTo(it.x, it.y) }; close() }
        drawPath(outline, Color.Black, style = Stroke(7.3f * px))
        drawPath(outline, Color.White, style = Stroke(5.3f * px))
        for (corner in corners) {
            drawCircle(Color.Black, 15.5f * px, corner)
            drawCircle(Color.White, 12.5f * px, corner)
        }
    }
}

internal const val WHEEL_KEY = "preview-wheel"
internal const val WHEEL_IDLE_MS = 500L

internal fun wheelFactor(amount: Float): Float = kotlin.math.exp(-amount * 0.06f).coerceIn(0.5f, 2f)

internal fun wheelTurn(amount: Float): Float = (-amount * 5f).coerceIn(-45f, 45f)

private fun wheelScaleLayer(state: EditorState, at: Offset, factor: Float, plane: FloatArray?, scale: Float, offset: Offset) {
    val planeView = plane?.let { v -> Matrix().apply { setValues(v) } }
    val about = ((at - offset) / scale).let { Pt(it.x, it.y) }.let { planeView?.inverseMap(it) ?: it }
    state.editSelected(key = WHEEL_KEY) { layer ->
        state.scene.withWorldLocation(layer, state.sampleMs) { x, y -> about.x + (x - about.x) * factor to about.y + (y - about.y) * factor }
            .withTransform("scale", layer.scale[0] * factor, layer.scale[1] * factor)
    }
}

internal fun pinchedPan(pan: Offset, about: Offset, factor: Float): Offset = pan / factor + about * (1 / factor - 1)

internal fun EditorState.zoomCanvasAbout(at: Offset, factor: Float, move: Offset, scale: Float, offset: Offset) {
    val next = (canvasZoom * factor).coerceIn(0.01f, 64f)
    val about = (at - offset) / scale - Offset(scene.width / 2f, scene.height / 2f)
    canvasPan = pinchedPan(canvasPan + move / scale, about, next / canvasZoom)
    canvasZoom = next
    zoomShown++
}

internal fun Modifier.canvasNavigation(state: EditorState, frame: () -> Triple<Float, Float, Float>, onTap: ((Int) -> Unit)? = null): Modifier = composed {
    val view by rememberUpdatedState(frame)
    val tap by rememberUpdatedState(onTap)
    (if (deskLayout) app.absentmotion.platform.previewWheel { delta, at, zoom, alt, _ ->
        val (s, ox, oy) = view()
        if (zoom || alt) state.zoomCanvasAbout(at, kotlin.math.exp(-delta.y * 0.1f), Offset.Zero, s, Offset(ox, oy))
        else { state.canvasPan -= delta * (40f / s); state.zoomShown++ }
    } else Modifier).pointerInput(state) {
        awaitEachGesture {
            var first = awaitPointerEvent(PointerEventPass.Initial)
            while (first.type != PointerEventType.Press) first = awaitPointerEvent(PointerEventPass.Initial)
            var navigating = first.buttons.isTertiaryPressed || DrawingKeys.space && first.buttons.isPrimaryPressed
            if (navigating) first.changes.forEach { it.consume() }
            val began = first.changes.first().uptimeMillis
            val origins = HashMap<PointerId, Offset>()
            first.changes.forEach { origins[it.id] = it.position }
            var before: Pair<Float, Offset>? = null
            var fingers = 0
            var moved = false
            var ended = began
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.filter { it.pressed }
                val was = navigating
                navigating = navigating || event.buttons.isTertiaryPressed ||
                    pressed.none { it.type == PointerType.Stylus } && pressed.count { it.type == PointerType.Touch } > 1
                if (navigating && !was) before = state.canvasZoom to state.canvasPan
                fingers = maxOf(fingers, pressed.count { it.type == PointerType.Touch })
                event.changes.forEach { c -> if ((c.position - origins.getOrPut(c.id) { c.position }).getDistance() > viewConfiguration.touchSlop) moved = true }
                ended = event.changes.maxOf { it.uptimeMillis }
                if (navigating) {
                    val (s, ox, oy) = view()
                    val centroid = event.calculateCentroid(useCurrent = false)
                    if (centroid.isSpecified) state.zoomCanvasAbout(centroid, event.calculateZoom(), event.calculatePan(), s, Offset(ox, oy))
                    event.changes.forEach { it.consume() }
                }
            } while (pressed.isNotEmpty())
            val onTap = tap
            if (onTap != null && fingers >= 2 && !moved && ended - began < 350) {
                before?.let { (zoom, pan) -> state.canvasZoom = zoom; state.canvasPan = pan }
                onTap(fingers)
            }
        }
    }
}

internal suspend fun EditorState.tapTarget(x: Float, y: Float): Long =
    engine.hitTest(x, y, timeMs)

private fun inside(quad: List<Offset>, at: Offset): Boolean {
    var sign = 0
    for (i in 0..3) {
        val a = quad[i]
        val b = quad[(i + 1) % 4]
        val cross = (b.x - a.x) * (at.y - a.y) - (b.y - a.y) * (at.x - a.x)
        val s = if (cross > 0) 1 else if (cross < 0) -1 else 0
        if (s != 0) { if (sign != 0 && s != sign) return false; sign = s }
    }
    return true
}

@Composable
private fun LayerPointsOverlay(points: LayerPoints, world: FloatArray, scale: Float, offset: Offset) {
    Canvas(Modifier.fillMaxSize()) {
        val shown = points.points.map { p -> (if (points.scene) Offset(p.x, p.y).takeIf { it.x.isFinite() && it.y.isFinite() } else world.projected(p)?.let { Offset(it.x, it.y) })?.let { it * scale + offset } }
        val line = 1.2.dp.toPx()
        val guide = points.guide.map { p -> world.projected(p)?.let { Offset(it.x, it.y) * scale + offset } }
        for (i in 1 until guide.size) {
            val from = guide[i - 1] ?: continue
            val to = guide[i] ?: continue
            drawLine(Color.Black.copy(alpha = 0.35f), from, to, line * 2.5f)
            drawLine(Color.White.copy(alpha = 0.8f), from, to, line)
        }
        for ((a, b) in points.lines) {
            val from = shown.getOrNull(a) ?: continue
            val to = shown.getOrNull(b) ?: continue
            drawLine(Color.Black.copy(alpha = 0.5f), from, to, line * 2.5f)
            drawLine(Am.Accent, from, to, line)
        }
        shown.forEachIndexed { i, at ->
            if (at == null) return@forEachIndexed
            val chosen = i == points.selected
            if (points.pivot) {
                val r = 9.dp.toPx()
                drawCircle(Color.Black.copy(alpha = 0.5f), r + line, at, style = androidx.compose.ui.graphics.drawscope.Stroke(line * 3))
                drawCircle(Color.White, r, at, style = androidx.compose.ui.graphics.drawscope.Stroke(line * 1.5f))
                for (d in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))) drawLine(Color.White, at + d * (r * 0.45f), at + d * (r * 1.6f), line * 1.5f)
                drawCircle(Am.Accent, 2.5.dp.toPx(), at)
            } else {
                val r = (if (chosen) 8 else 6).dp.toPx()
                drawCircle(Color.Black.copy(alpha = 0.55f), r + 1.5.dp.toPx(), at)
                drawCircle(if (chosen) Am.Accent else Am.Gold, r, at)
                drawCircle(Color.White, r * 0.35f, at)
            }
        }
    }
}

private fun app.absentmotion.model.XmlNode.hasEffect(ids: Set<String>): Boolean =
    (name == "effect" && this["id"] in ids && this["hidden"] != "true") || children.any { it.hasEffect(ids) }
