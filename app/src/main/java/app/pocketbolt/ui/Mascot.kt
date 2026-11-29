package app.pocketbolt.ui

import android.animation.ValueAnimator
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.pocketbolt.R
import kotlinx.coroutines.delay

/** Where each animation starts in the sheet drawn by art/build.py, and how long each frame stays. */
enum class Mood(val first: Int, vararg val ms: Long) {
    IDLE(0, 700, 260, 700, 120, 420, 260, 700, 120),
    WORK(8, 170, 170, 170, 170, 170, 170, 170, 170),
    WAIT(16, 160, 160, 420, 160, 420, 300),
}

private const val W = 32
private const val H = 42
private const val COLUMNS = 8

/** The bolt in its pocket, [scale] dp to a pixel. Stands still when the person has turned animations off. */
@Composable
fun Mascot(mood: Mood, scale: Float = 1f, modifier: Modifier = Modifier) {
    val sheet = ImageBitmap.imageResource(R.drawable.mascot)
    var i by remember(mood) { mutableIntStateOf(0) }
    LaunchedEffect(mood) {
        while (ValueAnimator.areAnimatorsEnabled()) {
            delay(mood.ms[i])
            i = (i + 1) % mood.ms.size
        }
    }
    Canvas(modifier.size((W * scale).dp, (H * scale).dp)) {
        val n = mood.first + i
        drawImage(
            sheet, IntOffset(n % COLUMNS * W, n / COLUMNS * H), IntSize(W, H),
            dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.None,
        )
    }
}
