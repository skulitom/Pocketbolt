package app.pocketbolt.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** The few icons the app needs: 24-unit grid, round strokes. */
object Icons {
    private fun line(vararg paths: String, width: Float = 2f) = make(paths, false, width)
    private fun solid(vararg paths: String) = make(paths, true, 0f)

    private fun make(paths: Array<out String>, fill: Boolean, width: Float): ImageVector =
        ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f).apply {
            for (p in paths) {
                addPath(
                    PathParser().parsePathString(p).toNodes(),
                    fill = if (fill) SolidColor(Color.Black) else null,
                    stroke = if (fill) null else SolidColor(Color.Black),
                    strokeLineWidth = width, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    val menu = line("M4 7h16M4 12h16M4 17h10")
    val plus = line("M12 5v14M5 12h14")
    val more = solid("M12 3.8a1.7 1.7 0 1 0 .01 0zM12 10.3a1.7 1.7 0 1 0 .01 0zM12 16.8a1.7 1.7 0 1 0 .01 0z")
    val up = line("M12 19V5M6 11l6-6 6 6", width = 2.4f)
    val down = line("M12 5v14M6 13l6 6 6-6")
    val stop = solid("M8.5 7h7a1.5 1.5 0 0 1 1.5 1.5v7a1.5 1.5 0 0 1-1.5 1.5h-7a1.5 1.5 0 0 1-1.5-1.5v-7a1.5 1.5 0 0 1 1.5-1.5z")
    val play = solid("M8 5.8v12.4a1 1 0 0 0 1.5.86l10-6.2a1 1 0 0 0 0-1.72l-10-6.2a1 1 0 0 0-1.5.86z")
    val expand = line("M6 9.5l6 6 6-6")
    val collapse = line("M6 14.5l6-6 6 6")
    val next = line("M9.5 6l6 6-6 6")
    val back = line("M19 12H5M11 6l-6 6 6 6")
    val close = line("M6 6l12 12M18 6L6 18")
    val check = line("M5 12.5l4.5 4.5L19 7.5")
    val copy = line("M9 9h9a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-9a2 2 0 0 1-2-2v-8a2 2 0 0 1 2-2z", "M15 6V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v8a2 2 0 0 0 2 2h1", width = 1.8f)
    val share = line("M12 15V4M7.5 8L12 3.5 16.5 8M5 13v5a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-5", width = 1.8f)
    val settings = line("M4 7h9M19 7h1M4 17h1M11 17h9M16 4.5a2.5 2.5 0 1 0 .01 0zM8 14.5a2.5 2.5 0 1 0 .01 0z", width = 1.8f)
    val terminal = line("M4 5h16a1 1 0 0 1 1 1v12a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1zM7 9.5l3 2.5-3 2.5M12.5 15H17", width = 1.8f)
    val search = line("M10.5 4a6.5 6.5 0 1 0 .01 0zM15.5 15.5L20 20")
    val edit = line("M4 20l1-4.5L16 4.5a1.8 1.8 0 0 1 2.5 0l1 1a1.8 1.8 0 0 1 0 2.5L8.5 19z", width = 1.8f)
    val trash = line("M4 7h16M9.5 7V4.5h5V7M6.5 7l1 13h9l1-13M10.5 11v5.5M13.5 11v5.5", width = 1.8f)
    val photo = line("M5 4h14a1 1 0 0 1 1 1v14a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1zM4 16.5l4.5-4.5 4 4 2.5-2.5 5 5M15.5 7.5a1.3 1.3 0 1 0 .01 0z", width = 1.8f)
    val file = line("M13.5 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8.5zM13.5 3v5.5H19", width = 1.8f)
    val folder = line("M3 7a2 2 0 0 1 2-2h4l2.5 2.5H19a2 2 0 0 1 2 2V17a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z", width = 1.8f)
    val slash = line("M14.5 5l-5 14", "M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z", width = 1.8f)
    val fullscreen = line("M4 9V5a1 1 0 0 1 1-1h4M15 4h4a1 1 0 0 1 1 1v4M20 15v4a1 1 0 0 1-1 1h-4M9 20H5a1 1 0 0 1-1-1v-4", width = 1.8f)
    val wrap = line("M4 6h16M4 12h13a3 3 0 0 1 0 6h-4M15.5 15.5L13 18l2.5 2.5M4 18h5", width = 1.8f)
    val gauge = line("M4.5 17.5a8.5 8.5 0 1 1 15 0M12 14.5l4-5", width = 1.8f)
    val refresh = line("M19.5 12a7.5 7.5 0 1 1-2.2-5.3L19.5 9M19.5 4v5h-5", width = 1.8f)
    val bolt = solid("M14 2L5.5 13H11l-1.5 9L18.5 10H13l2-8z")
}

/** An icon that can be pressed: 48 dp to touch, whatever it looks like. */
@Composable
fun IconBtn(icon: ImageVector, label: String, tint: Color = LocalContentColor.current, size: Int = 22, enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconButton(onClick, modifier, enabled) { Icon(icon, label, Modifier.size(size.dp), tint) }
}
