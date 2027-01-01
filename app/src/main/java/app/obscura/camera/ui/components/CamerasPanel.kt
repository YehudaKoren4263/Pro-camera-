package app.obscura.camera.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.obscura.camera.camera.CameraBody
import app.obscura.camera.camera.Cameras
import app.obscura.camera.camera.Look
import app.obscura.camera.camera.LookCategory
import app.obscura.camera.camera.Looks
import app.obscura.camera.ui.CameraActions
import app.obscura.camera.ui.CameraUiState
import app.obscura.camera.ui.Ob
import app.obscura.camera.ui.Txt
import app.obscura.camera.ui.ltr

/** The shelf, or the camera taken off it. */
@Composable
fun CamerasPanel(s: CameraUiState, a: CameraActions, modifier: Modifier = Modifier) {
    val body = Cameras.body(s.cameraOpen)
    Column(modifier.fillMaxSize().background(Ob.Ink).statusBarsPadding().navigationBarsPadding()) {
        if (body == null) Shelf(s, a) else Camera(body, s, a)
    }
}

private val Title = Ob.Body.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Shelf(s: CameraUiState, a: CameraActions) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(60.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("המצלמות", Title)
        Spacer(Modifier.weight(1f))
        Txt("סגירה", Ob.LabelHe.copy(color = Ob.Ivory, fontSize = 13.sp), Modifier.press(a::toggleLooks).padding(10.dp))
    }
    val current = Cameras.of(s.look).id
    LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val kit = s.favorites.mapNotNull(Looks::find)
        item(span = { GridItemSpan(2) }) {
            Column {
                Head("★ הערכה שלי")
                if (kit.isEmpty()) Txt("כוכב על מראה שאהבת ישים אותו כאן", Ob.LabelHe.copy(color = Ob.Smoke, fontSize = 12.sp), Modifier.padding(vertical = 6.dp))
                else LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    items(kit, key = { it.id }) { l ->
                        Column(Modifier.width(70.dp).press { a.selectLook(l); a.toggleLooks() }, horizontalAlignment = Alignment.CenterHorizontally) {
                            LookImage(l, s, Modifier.size(66.dp).clip(CircleShape).border(1.6.dp, if (l.id == s.look.baseId) Ob.Brass else Color.Transparent, CircleShape))
                            Spacer(Modifier.height(6.dp))
                            Txt(ltr(l.name), Ob.Body.copy(fontSize = 10.5.sp, color = Ob.Ash, textAlign = TextAlign.Center))
                        }
                    }
                }
            }
        }
        // Your own presets come before ours.
        item(span = { GridItemSpan(2) }) {
            Column {
                Head("הפריסטים שלי")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val n = s.userLooks.size
                    if (n > 0) Card(Cameras.body(Cameras.MINE)!!, if (n == 1) "פריסט אחד" else "$n פריסטים", current == Cameras.MINE, s, a, Modifier.weight(1f))
                    Column(Modifier.weight(1f).height(104.dp).border(0.8.dp, Ob.HairlineStrong, RoundedCornerShape(14.dp)).press(a::importPresets).padding(14.dp), verticalArrangement = Arrangement.Center) {
                        Txt(if (s.importing) "מייבא…" else "ייבוא פריסט +", Ob.Body.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Ob.Brass))
                        Spacer(Modifier.height(5.dp))
                        Txt("מ-Lightroom או LUT. רואים אותו חי לפני הצילום", Ob.LabelHe.copy(fontSize = 11.5.sp), maxLines = 2)
                    }
                }
            }
        }
        item(span = { GridItemSpan(2) }) { Head("כל המצלמות") }
        items(Cameras.SHELF, key = { it.id }) { b -> Card(b, b.tagline, b.id == current, s, a, Modifier.fillMaxWidth()) }
        item(span = { GridItemSpan(2) }) {
            Txt("ארכיון הפילמים (${Cameras.archive.size})", Ob.LabelHe.copy(color = Ob.Ivory, fontSize = 13.sp, textAlign = TextAlign.Center),
                Modifier.fillMaxWidth().border(0.8.dp, if (current == Cameras.ARCHIVE) Ob.Brass else Ob.HairlineStrong, RoundedCornerShape(14.dp)).press { a.openCamera(Cameras.ARCHIVE) }.padding(vertical = 15.dp))
        }
    }
}

@Composable
private fun Head(t: String) = Txt(t, Ob.LabelHe.copy(color = Ob.Brass, fontSize = 12.5.sp), Modifier.padding(top = 8.dp, bottom = 10.dp))

@Composable
private fun Card(b: CameraBody, tagline: String, selected: Boolean, s: CameraUiState, a: CameraActions, modifier: Modifier) {
    val cover = b.looks.firstOrNull { it.id == s.look.baseId } ?: b.looks.firstOrNull() ?: return
    Box(modifier.height(104.dp).clip(RoundedCornerShape(14.dp)).border(1.6.dp, if (selected) Ob.Brass else Color.Transparent, RoundedCornerShape(14.dp)).press { a.openCamera(b.id) }) {
        LookImage(cover, s, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.15f to Color(0x1A09090A), 1f to Color(0xE009090A))))
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            Txt(b.name, Ob.Body.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold))
            Spacer(Modifier.height(3.dp))
            Txt(tagline, Ob.LabelHe.copy(color = Ob.Ivory.copy(alpha = 0.72f), fontSize = 11.5.sp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Camera(b: CameraBody, s: CameraUiState, a: CameraActions) {
    val looks = if (b.id == Cameras.MINE) s.userLooks else b.looks
    val mine = looks.any { it.id == s.look.baseId }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(60.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("חזרה", Ob.LabelHe.copy(color = Ob.Ivory, fontSize = 13.sp), Modifier.press { a.openCamera(null) }.padding(vertical = 10.dp))
        Txt(b.name, Title.copy(textAlign = TextAlign.Center), Modifier.weight(1f))
        val fav = s.look.baseId in s.favorites
        Txt(if (fav) "★" else "☆", Ob.Body.copy(fontSize = 22.sp, color = if (mine) Ob.Brass else Ob.Smoke), Modifier.press { if (mine) a.toggleFavorite(s.look) }.padding(start = 12.dp))
    }
    val big = looks.size <= 4
    LazyVerticalGrid(GridCells.Fixed(if (big) 2 else 3), Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(if (big) 12.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(if (big) 12.dp else 8.dp)) {
        if (b.id == Cameras.ARCHIVE) LookCategory.entries.forEach { c ->
            val of = looks.filter { it.category == c }
            if (of.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { Head(c.title) }
                items(of, key = { it.id }) { Tile(it, it.name, false, s, a) }
            }
        } else items(looks, key = { it.id }) { Tile(it, Cameras.shortName(b, it), big, s, a) }
        if (b.id == Cameras.MINE) item(span = { GridItemSpan(maxLineSpan) }) {
            Txt(if (s.importing) "מייבא…" else "ייבוא פריסט +", Ob.LabelHe.copy(color = Ob.Brass, fontSize = 13.sp, textAlign = TextAlign.Center),
                Modifier.fillMaxWidth().border(0.8.dp, Ob.HairlineStrong, RoundedCornerShape(14.dp)).press(a::importPresets).padding(vertical = 14.dp))
        }
    }
    if (mine) {
        Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
            var ask by remember(s.look.baseId) { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(s.look.note, Ob.LabelHe.copy(fontSize = 11.5.sp), Modifier.weight(1f), maxLines = 2)
                if (b.id == Cameras.MINE) Txt(if (ask) "למחוק לתמיד?" else "מחיקה", Ob.LabelHe.copy(color = if (ask) Ob.Signal else Ob.Ash, fontSize = 12.sp), Modifier.press { if (ask) a.deletePreset(s.look) else ask = true }.padding(8.dp))
                Txt("איפוס", Ob.LabelHe.copy(fontSize = 12.sp), Modifier.press(a::resetLook).padding(8.dp))
            }
            val g = s.look.spec.grain; val v = s.look.spec.vignette
            if (!s.look.isNeutral && s.look.baseId != "neutral") StudioSlider("עוצמה", s.lookStrength, ltr("${(s.lookStrength * 100).toInt()}%")) { a.setLookStrength(it) }
            StudioSlider("גרעין", g, ltr("${(g * 100).toInt()}%")) { a.setLookTexture(it, v) }
            StudioSlider("פינות", v, ltr("${(v * 100).toInt()}%")) { a.setLookTexture(g, it) }
        }
    }
    Txt(if (mine) "צלם עם " + ltr(Cameras.shortName(b, s.look)) else "בחר מראה", Ob.Body.copy(color = if (mine) Ob.Ink else Ob.Smoke, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center),
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).background(if (mine) Ob.Ivory else Ob.Coal, RoundedCornerShape(50)).press { if (mine) a.toggleLooks() }.padding(vertical = 15.dp))
}

@Composable
private fun Tile(l: Look, name: String, big: Boolean, s: CameraUiState, a: CameraActions) {
    val on = l.id == s.look.baseId; val shape = RoundedCornerShape(if (big) 14.dp else 10.dp)
    Box(Modifier.fillMaxWidth().aspectRatio(if (big) 0.82f else 0.78f).clip(shape).border(if (on) 2.dp else 0.dp, if (on) Ob.Brass else Color.Transparent, shape).press { a.selectLook(l) }) {
        LookImage(l, s, Modifier.fillMaxSize())
        Box(Modifier.align(Alignment.BottomStart).padding(if (big) 9.dp else 5.dp).background(Ob.Scrim, RoundedCornerShape(50)).padding(horizontal = if (big) 11.dp else 8.dp, vertical = 5.dp)) {
            Txt(ltr(name), Ob.Body.copy(fontSize = if (big) 12.5.sp else 10.sp))
        }
        if (l.id in s.favorites) Txt("★", Ob.Body.copy(color = Ob.Brass, fontSize = 13.sp), Modifier.align(Alignment.TopEnd).padding(8.dp))
    }
}

/**
 * On the viewfinder: which camera and look, where you are among its looks, arrows that do what a
 * swipe does, and, when the look needed it, the exposure correction the light meter made.
 */
@Composable
fun LookChip(s: CameraUiState, a: CameraActions, modifier: Modifier = Modifier) {
    val body = Cameras.of(s.look); val ring = Cameras.neighbours(s.look); val i = ring.indexOfFirst { it.id == s.look.baseId }
    Ltr {
        Row(modifier.width(212.dp).height(50.dp).background(Ob.Scrim, RoundedCornerShape(50)), verticalAlignment = Alignment.CenterVertically) {
            Arrow(false) { a.stepLook(-1) }
            Column(Modifier.weight(1f).press(a::toggleLooks), horizontalAlignment = Alignment.CenterHorizontally) {
                val short = Cameras.shortName(body, s.look)
                Txt(if (body.id == Cameras.ARCHIVE || body.id == Cameras.MINE || short == s.look.name && short.length > 12) s.look.name else if (short == body.name) body.name else "${body.name} · $short",
                    Ob.Body.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center))
                Spacer(Modifier.height(5.dp))
                if (s.lookEv != 0f) Txt("EV " + thirds(s.lookEv), Ob.Mono.copy(color = Ob.Brass, fontSize = 9.5.sp))
                else if (ring.size in 2..6) Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) { ring.indices.forEach { k -> Box(Modifier.size(4.dp).background(if (k == i) Ob.Brass else Ob.Smoke, CircleShape)) } }
                else Txt("${i + 1}/${ring.size}", Ob.Mono.copy(fontSize = 9.sp))
            }
            Arrow(true) { a.stepLook(1) }
        }
    }
}

/** Stops in thirds, the way cameras write them. */
fun thirds(ev: Float): String {
    val n = Math.round(ev * 3); val a = kotlin.math.abs(n)
    return (if (n < 0) "−" else "+") + (if (a >= 3) "${a / 3}" else "") + (when (a % 3) { 1 -> "⅓"; 2 -> "⅔"; else -> "" })
}

@Composable
private fun Arrow(right: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(46.dp, 50.dp).press(onClick), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.size(7.dp, 12.dp)) {
            val p = androidx.compose.ui.graphics.Path().apply {
                if (right) { moveTo(0f, 0f); lineTo(size.width, size.height / 2); lineTo(0f, size.height) } else { moveTo(size.width, 0f); lineTo(0f, size.height / 2); lineTo(size.width, size.height) }
            }
            drawPath(p, Ob.Ivory.copy(alpha = 0.85f), style = androidx.compose.ui.graphics.drawscope.Stroke(1.6.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
        }
    }
}
