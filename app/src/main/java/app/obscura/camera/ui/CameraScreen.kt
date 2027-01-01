package app.obscura.camera.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import app.obscura.camera.ui.components.BottomBar
import app.obscura.camera.ui.components.CamerasPanel
import app.obscura.camera.ui.components.LookChip
import app.obscura.camera.ui.components.BusyChip
import app.obscura.camera.ui.components.Ltr
import app.obscura.camera.ui.components.ModeStrip
import app.obscura.camera.ui.components.TimePanel
import app.obscura.camera.ui.components.SelfiePanel
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.animateContentSize
import app.obscura.camera.ui.components.StudioPanel
import app.obscura.camera.ui.components.GalleryPanel
import app.obscura.camera.ui.components.ProPanel
import app.obscura.camera.ui.components.SettingsPanel
import app.obscura.camera.ui.components.PortraitPanel
import androidx.compose.runtime.remember
import app.obscura.camera.ui.components.CoachToast
import app.obscura.camera.ui.components.CoachTarget
import app.obscura.camera.ui.components.FlipButton
import app.obscura.camera.ui.components.formatZoom
import app.obscura.camera.ui.components.DialPanel
import app.obscura.camera.ui.components.FocusReticle
import app.obscura.camera.ui.components.GridOverlay
import app.obscura.camera.ui.components.HistogramPlate
import app.obscura.camera.ui.components.LensSelector
import app.obscura.camera.ui.components.LevelOverlay
import app.obscura.camera.ui.components.MessageBar
import app.obscura.camera.ui.components.SensorPanel
import app.obscura.camera.ui.components.ShutterFlash
import app.obscura.camera.ui.components.TopBar

@Composable
fun CameraScreen(s: CameraUiState, a: CameraActions, preview: @Composable (Modifier) -> Unit) {
    Box(Modifier.fillMaxSize().background(Ob.Ink)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(s, a, Modifier.statusBarsPadding())
            Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Viewfinder(s, a, preview, Modifier.weight(1f, fill = false).aspectRatio(3f / 4f, matchHeightConstraintsFirst = true))
                ContextPanel(s, a)
            }
            ModeStrip(s, a)
            BottomBar(s, a, Modifier.navigationBarsPadding())
        }

        AnimatedVisibility(
            visible = s.sensorOpen,
            enter = fadeIn(tween(220)) + slideInVertically(tween(320)) { it / 12 },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(220)) { it / 12 },
        ) {
            SensorPanel(s.report, s.hardware, s.activeLens?.cameraId, a)
        }

        AnimatedVisibility(visible = s.looksOpen, enter = fadeIn(tween(200)) + slideInVertically(tween(300)) { it / 10 }, exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 10 }) {
            CamerasPanel(s, a)
        }
        AnimatedVisibility(visible = s.gallery != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
            s.gallery?.let { GalleryPanel(it, a) }
        }
        // The pro sheet covers only the bottom: the viewfinder above shows every change live.
        AnimatedVisibility(visible = s.proOpen, modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(220)) + slideInVertically(tween(320)) { it / 3 },
            exit = fadeOut(tween(180)) + slideOutVertically(tween(220)) { it / 3 }) {
            ProPanel(s, a)
        }
        AnimatedVisibility(visible = s.settingsOpen, enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
            SettingsPanel(s, a, version)
        }
        AnimatedVisibility(visible = s.portrait != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
            s.portrait?.let { PortraitPanel(it, a) }
        }
        AnimatedVisibility(visible = s.studio != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
            s.studio?.let { StudioPanel(it, a) }
        }

        val msg = s.message
        AnimatedVisibility(
            visible = msg != null,
            enter = fadeIn() + slideInVertically { -it }, exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 72.dp, start = Ob.gutter, end = Ob.gutter),
        ) {
            MessageBar(msg ?: "", a::dismissMessage)
        }
    }
}

/** The image and its instruments. Always left to right: a photograph does not mirror. */
@Composable
private fun Viewfinder(s: CameraUiState, a: CameraActions, preview: @Composable (Modifier) -> Unit, modifier: Modifier) = Ltr {
    Box(modifier.clip(RoundedCornerShape(3.dp)).background(Ob.Graphite)) {
        preview(Modifier.fillMaxSize())

        // Double exposure: the first frame floats over the live image while the second is framed.
        // Live composite: the stack builds on screen while recording.
        s.livePreview?.let { lp ->
            Image(lp, contentDescription = "התמונה המצטברת", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        s.doubleGhost?.let { ghost ->
            Image(ghost, contentDescription = "הפריים הראשון", contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().alpha(0.45f))
        }

        Box(
            Modifier.fillMaxSize()
                // One finger sideways changes the look, two fingers zoom across the real lenses;
                // single taps stay focus taps.
                .pointerInput(Unit) { swipeOrPinch(onSwipe = { a.stepLook(it) }, onPinch = { a.pinchZoom(it) }) }
                .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { p -> a.tapFocus(p.x / size.width, p.y / size.height) },
                    onLongPress = { a.resetFocus() },
                )
            },
        )
        if (s.grid) GridOverlay()
        if (s.level) LevelOverlay(s.rollDegrees)
        s.focusPoint?.let { FocusReticle(it, s.live.afLocked || s.mode == Mode.PANNING, it) }

        if (s.histogramOn) {
            HistogramPlate(s.histogram, Modifier.align(Alignment.TopEnd).padding(10.dp))
        }
        if (s.settings.manualExposure || s.settings.focusDiopters != null || s.focusPoint != null) ModeTag(s, Modifier.align(Alignment.TopStart).padding(10.dp))
        // Composition coach: a quiet tip and, when it has one, where to put the subject.
        if (!s.capturing) CoachTarget(s.coachTip)
        CoachToast(s.coachTip.takeIf { s.busyText == null }, Modifier.align(Alignment.BottomCenter).padding(bottom = 128.dp, start = 24.dp, end = 24.dp))
        s.busyText?.let { BusyChip(it, s.progress, s.duration, Modifier.align(Alignment.TopCenter).padding(top = 58.dp), s.elapsedMs) }

        val activeRatio = s.activeLens?.let { l -> lensRatios(s).getOrNull(s.lenses.indexOf(l)) }
        if (s.frontLens != null && !s.capturing) FlipButton(s.selfie, a::toggleSelfie, Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = 14.dp))
        if (!s.capturing) LookChip(s, a, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
        if (!s.selfie) LensSelector(s.lenses, s.activeLensKey, a::selectLens, Modifier.align(Alignment.BottomCenter).padding(bottom = 70.dp),
            activeLabel = if (activeRatio != null && kotlin.math.abs(s.zoom - activeRatio) > 0.05f) formatZoom(s.zoom) else null)
        ShutterFlash(s.shutterTick)
    }
}

/** Under the viewfinder: the active dial, the look strip, the time-mode settings, or the information line. */
@Composable
private fun ContextPanel(s: CameraUiState, a: CameraActions) {
    val kind = when {
        s.activeControl != null -> "dial"
        s.mode.time -> "time"
        s.selfie -> "selfie"
        else -> "info"
    }
    AnimatedContent(
        targetState = Triple(kind, s.activeControl, s.mode),
        transitionSpec = {
            (fadeIn(tween(200)) + slideInVertically(tween(260)) { it / 4 }) togetherWith
                (fadeOut(tween(140)) + slideOutVertically(tween(200)) { it / 4 })
        },
        // The panel takes the height its controls need (never clipped); the viewfinder yields.
        modifier = Modifier.fillMaxWidth().animateContentSize(tween(220)),
        contentAlignment = Alignment.Center,
        label = "panel",
    ) { (k, control, _) ->
        // Plain photo: nothing here at all. The picture is the interface.
        if (k == "info") Spacer(Modifier.fillMaxWidth().height(8.dp))
        else Box(Modifier.fillMaxWidth().heightIn(min = 92.dp).padding(top = 10.dp, bottom = 6.dp), contentAlignment = Alignment.Center) {
            when (k) {
                "dial" -> DialPanel(control!!, s, a)
                "time" -> TimePanel(s, a)
                else -> SelfiePanel(s, a)
            }
        }
    }
}

@Composable
private fun ModeTag(s: CameraUiState, modifier: Modifier) {
    val m = s.settings
    val mode = when {
        m.iso != null && m.shutterNs != null -> "M"
        m.shutterNs != null -> "S"
        m.iso != null -> "ISO"
        else -> "P"
    }
    val focus = when {
        m.focusDiopters != null -> "MF"
        s.focusPoint != null -> if (s.live.afLocked) "AF-L" else "AF-S"
        else -> "AF-C"
    }
    Box(modifier.background(Ob.Scrim, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 6.dp)) {
        Txt(
            "$mode   $focus",
            Ob.Label.copy(color = if (mode == "P") Ob.Ivory else Ob.Brass),
        )
    }
}

/**
 * Horizontal swipe or pinch, decided by the first clear movement: a swipe counts once, when the
 * finger has gone a fifth of the width mostly sideways; a second finger makes it a pinch.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.swipeOrPinch(onSwipe: (Int) -> Unit, onPinch: (Float) -> Unit) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false)
    var dx = 0f; var dy = 0f; var pinch = false; var done = false
    while (true) {
        val e = awaitPointerEvent()
        val down = e.changes.count { it.pressed }
        if (down == 0) break
        if (down >= 2) {
            pinch = true
            val z = e.calculateZoom()
            if (z != 1f) { onPinch(z); e.changes.forEach { it.consume() } }
        } else if (!pinch && !done) {
            val c = e.changes.first { it.pressed }; val d = c.position - c.previousPosition
            dx += d.x; dy += d.y
            if (kotlin.math.abs(dx) > viewConfiguration.touchSlop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) c.consume()
            if (kotlin.math.abs(dx) > size.width * 0.18f && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.8f) { done = true; onSwipe(if (dx < 0) 1 else -1) }
        }
    }
}

/** Each lens's zoom ratio relative to the main (1x) lens, in lens order. */
fun lensRatios(s: CameraUiState): List<Float> {
    val main = (s.lenses.firstOrNull { it.label == "1×" } ?: s.lenses.minByOrNull { kotlin.math.abs(it.equivMm - 24) })?.equivMm ?: 24
    return s.lenses.map { it.equivMm.toFloat() / main }
}
