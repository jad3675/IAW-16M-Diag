package app.iaw16m.diag

import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import m16.core.Track
import m16.core.TrackPoint
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.CopyrightOverlay
import org.osmdroid.views.overlay.Polyline
import java.io.File

private const val BUCKETS = 10
private val ramp = listOf(Color(0xFF3B82F6), Color(0xFF34C38F), Color(0xFFF2B233), Color(0xFFE5342A))

private fun rampColor(f: Float): Color {
    val x = f.coerceIn(0f, 1f) * (ramp.size - 1)
    val i = x.toInt().coerceAtMost(ramp.size - 2)
    return lerp(ramp[i], ramp[i + 1], x - i)
}

private class Channel(val label: String, val unit: String, val lo: Double, val hi: Double, val of: (TrackPoint) -> Double)

private fun channels(points: List<TrackPoint>): List<Channel> = listOf(
    Channel("Speed", "km/h", 0.0, maxOf(20.0, points.maxOf { it.kmh ?: 0.0 })) { it.kmh ?: 0.0 },
    Channel("RPM", "rpm", 1000.0, maxOf(3000.0, points.maxOf { it.rpm }.toDouble())) { it.rpm.toDouble() },
    Channel("Throttle", "°", 0.0, 80.0) { it.tpsDeg },
)

/** The ride from one log drawn on a street map, coloured by speed, engine speed or throttle. */
@Composable
fun TrackMap(t: TrackUi, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val ctx = LocalContext.current
    var mode by rememberSaveable { mutableIntStateOf(0) }
    val chans = remember(t) { channels(t.points) }
    val segments = remember(t) { Track.segments(t.points) }

    val map = remember {
        Configuration.getInstance().apply {
            userAgentValue = "app.iaw16m.diag/${BuildInfo.VERSION}"
            osmdroidBasePath = File(ctx.cacheDir, "osmdroid")
            osmdroidTileCache = File(ctx.cacheDir, "osmdroid/tiles")
        }
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        }
    }
    DisposableEffect(map) {
        map.onResume()
        onDispose { map.onPause(); map.onDetach() }
    }
    LaunchedEffect(t) {
        val box = BoundingBox.fromGeoPoints(t.points.map { GeoPoint(it.lat, it.lon) }).increaseByScale(1.3f)
        // zooming to a box only works once the view knows its own size
        if (map.width > 0) map.zoomToBoundingBox(box, false)
        else map.addOnFirstLayoutListener { _, _, _, _, _ -> map.zoomToBoundingBox(box, false) }
    }
    LaunchedEffect(t, mode) {
        val ch = chans[mode]
        map.overlays.clear()
        map.overlays.add(CopyrightOverlay(ctx))
        fun bucket(p: TrackPoint) = (((ch.of(p) - ch.lo) / (ch.hi - ch.lo)).coerceIn(0.0, 1.0) * (BUCKETS - 1)).toInt()
        fun line(points: List<GeoPoint>, b: Int) {
            if (points.size < 2) return
            map.overlays.add(Polyline(map).apply {
                setPoints(points)
                outlinePaint.color = rampColor(b / (BUCKETS - 1f)).toArgb()
                outlinePaint.strokeWidth = 5 * ctx.resources.displayMetrics.density
                outlinePaint.strokeCap = Paint.Cap.ROUND
                setInfoWindow(null)
            })
        }
        // one line per stretch of the same colour, each starting where the previous one ended
        for (seg in segments) {
            var run = ArrayList<GeoPoint>()
            var b = bucket(seg[0])
            for (p in seg) {
                val g = GeoPoint(p.lat, p.lon)
                run.add(g)
                val pb = bucket(p)
                if (pb != b) {
                    line(run, b)
                    run = arrayListOf(g)
                    b = pb
                }
            }
            line(run, b)
        }
        map.invalidate()
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(t.name, Modifier.weight(1f), fontFamily = FontFamily.Monospace, fontSize = 13.sp, maxLines = 1)
                TextButton(onClick = onClose) { Text("Close") }
            }
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                chans.forEachIndexed { i, c ->
                    FilterChip(selected = mode == i, onClick = { mode = i }, label = { Text(c.label, fontSize = 12.sp) })
                }
            }
            val ch = chans[mode]
            Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("%.0f".format(ch.lo), fontSize = 12.sp)
                Box(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Brush.horizontalGradient(ramp)))
                Text("%.0f %s".format(ch.hi, ch.unit), fontSize = 12.sp)
            }
            AndroidView(factory = { map }, modifier = Modifier.fillMaxWidth().weight(1f))
        }
    }
}
