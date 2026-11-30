package su.afk.kemonos.pawchive.home

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

/**
 * Вертикальное движение от левого края включает указатель.
 *
 * До этого порога события не съедаются, поэтому прокрутка списка и долгое
 * нажатие на строке живут как раньше. Горизонтальный свайп тоже не съедается:
 * его забирает системный жест «назад».
 */
internal fun Modifier.creatorEdgeScrub(
    onScrub: (Float) -> Unit,
    onEnd: () -> Unit,
): Modifier = pointerInput(Unit) {
    val edgePx = 24.dp.toPx()
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(
            requireUnconsumed = false,
            pass = PointerEventPass.Initial,
        )
        if (down.position.x > edgePx) return@awaitEachGesture

        var active = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break

            val dx = change.position.x - down.position.x
            val dy = change.position.y - down.position.y
            if (!active) {
                if (abs(dx) > slop && abs(dx) > abs(dy)) break
                if (abs(dy) <= slop) continue
                active = true
            }
            change.consume()
            val height = size.height.toFloat().coerceAtLeast(1f)
            onScrub((change.position.y / height).coerceIn(0f, 1f))
        }
        if (active) onEnd()
    }
}

@Composable
internal fun CreatorIndexRail(letter: Char, fraction: Float) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .align(Alignment.CenterStart)
            .fillMaxHeight()
            .width(28.dp)
            .padding(vertical = 8.dp)
            .background(Color(0xE61C1C1E), RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)),
        verticalArrangement = Arrangement.SpaceEvenly,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val current = INDEX_LETTERS.indexOf(letter).coerceAtLeast(0)
        INDEX_LETTERS.forEachIndexed { index, item ->
            val distance = abs(index - current)
            val scale = when (distance) {
                0 -> 1.5f
                1 -> 1.22f
                2 -> 1.08f
                else -> 1f
            }
            Text(
                text = item.toString(),
                color = Color.White.copy(alpha = if (distance == 0) 1f else 0.72f),
                fontSize = 11.sp,
                fontWeight = if (distance == 0) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            )
        }
    }

    Box(
        modifier = Modifier
            .offset(x = 40.dp, y = maxHeight * fraction - 28.dp)
            .size(56.dp)
            .background(Color(0xE61C1C1E), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = letter.toString(),
            color = Color.White,
            fontSize = 26.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
    }
}
