package vn.tocdo.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import vn.tocdo.app.tr
import vn.tocdo.app.core.AlertLevel
import vn.tocdo.app.core.GpsStatus
import vn.tocdo.app.core.OverSpeedBlink
import vn.tocdo.app.core.SpeedUiState
import android.os.SystemClock

object Palette {
    val bg = Color.Black
    val text = Color.White
    val warn = Color(0xFFFFD60A)
    val over = Color(0xFFFF3B30)
    val signRed = Color(0xFFD7141A)
    val signGray = Color(0xFF8E8E93)
    val dim = Color(0xFF9A9A9A)
}

/** Black screen, speed on the left, round limit sign on the right (stacked in portrait). */
@Composable
fun SpeedScreen(state: SpeedUiState, onSettings: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Palette.bg)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val w = maxWidth
            val h = maxHeight
            if (w > h) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    SpeedNumber(state, Modifier.weight(1f), h)
                    LimitSign(state, Modifier.weight(1f), minOf(w / 2, h))
                }
            } else {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    SpeedNumber(state, Modifier.weight(1f), h / 2)
                    LimitSign(state, Modifier.weight(1f), minOf(w, h / 2))
                }
            }
        }
        StatusBar(state, onSettings)
    }
}

@Composable
private fun SpeedNumber(state: SpeedUiState, modifier: Modifier, areaHeight: Dp) {
    val color = when (state.alert) {
        AlertLevel.OVER -> Palette.over
        AlertLevel.WARN -> Palette.warn
        AlertLevel.NONE -> Palette.text
    }
    // Blink the number while over the limit.
    var dimmed by remember { mutableStateOf(false) }
    val blinking = OverSpeedBlink.blinks(state.alert)
    LaunchedEffect(blinking) {
        dimmed = false
        while (blinking) {
            val now = SystemClock.uptimeMillis()
            dimmed = OverSpeedBlink.dimmed(now)
            delay(OverSpeedBlink.PERIOD_MS - now % OverSpeedBlink.PERIOD_MS)
        }
    }
    val density = LocalDensity.current
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // ~60% of the height, but never wider than the panel for 3 digits (bold digit ~0.6 em wide).
        val bigDp = minOf(areaHeight * 0.6f, maxWidth * 0.9f / 1.85f)
        val big = with(density) { bigDp.toSp() }
        val small = with(density) { (areaHeight * 0.07f).toSp() }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(
                text = state.speedKmh?.toString() ?: "--",
                color = color, fontSize = big, fontWeight = FontWeight.Bold,
                lineHeight = big, maxLines = 1, softWrap = false,
                modifier = Modifier.alpha(if (blinking && dimmed) OverSpeedBlink.DIM_ALPHA else 1f),
            )
            Text("km/h", color = Palette.dim, fontSize = small)
        }
    }
}

@Composable
private fun LimitSign(state: SpeedUiState, modifier: Modifier, area: Dp) {
    var visible by remember { mutableStateOf(true) }
    // Flash for 2 s after the limit changes.
    LaunchedEffect(state.limitChangedAt) {
        val left = 2000 - (SystemClock.elapsedRealtime() - state.limitChangedAt)
        if (state.limitChangedAt > 0 && left > 0) {
            repeat((left / 250).toInt()) { visible = !visible; delay(250) }
        }
        visible = true
    }
    val diameter = area * 0.70f
    val ring = when {
        state.limit == null -> Palette.signGray
        state.limitInferred -> Palette.signGray
        else -> Palette.signRed
    }
    val density = LocalDensity.current
    val label = state.limit?.toString() ?: "--"
    val fontSize = with(density) { (diameter * (if (label.length >= 3) 0.36f else 0.46f)).toSp() }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (visible) {
            Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = size.minDimension / 2
                    val stroke = r * 0.2f
                    drawCircle(Color.White, r)
                    drawCircle(ring, r - stroke / 2, Offset(size.width / 2, size.height / 2), style = Stroke(stroke))
                }
                Text(
                    label, color = Color.Black, fontSize = fontSize, fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center, lineHeight = fontSize, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun StatusBar(state: SpeedUiState, onSettings: () -> Unit) {
    val gps = when (state.gps) {
        GpsStatus.NO_PERMISSION -> tr("GPS: chưa cấp quyền vị trí", "GPS: location permission not granted")
        GpsStatus.DISABLED -> tr("GPS: đang tắt", "GPS: off")
        GpsStatus.SEARCHING -> tr("GPS: đang tìm vệ tinh (${state.satsUsed}/${state.satsTotal})", "GPS: searching (${state.satsUsed}/${state.satsTotal})")
        GpsStatus.LOST -> tr("GPS: mất tín hiệu", "GPS: signal lost")
        GpsStatus.OK -> ""
    }
    val road = when {
        !state.dbReady -> state.dbMessage
        state.limit == null -> tr("Chưa khớp đường", "No road matched")
        else -> state.roadName ?: tr("Đường không tên", "Unnamed road")
    }
    Row(
        Modifier.fillMaxWidth().background(Color(0xFF111111)).padding(horizontal = 28.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (gps.isNotEmpty()) {
            Text(gps, color = Palette.dim, fontSize = 16.sp, maxLines = 1)
            Spacer(Modifier.width(16.dp))
        }
        Text(
            road, color = if (state.dbReady) Palette.text else Palette.warn, fontSize = 24.sp,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        state.dataDate?.let {
            Spacer(Modifier.width(16.dp))
            Text("OSM $it", color = Palette.dim, fontSize = 16.sp, maxLines = 1)
        }
        Spacer(Modifier.width(12.dp))
        Text(
            "⚙", color = Palette.text, fontSize = 28.sp,
            modifier = Modifier.clickable(onClick = onSettings).padding(horizontal = 8.dp),
        )
    }
}
