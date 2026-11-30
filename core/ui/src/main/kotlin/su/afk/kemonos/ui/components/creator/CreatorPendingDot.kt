package su.afk.kemonos.ui.components.creator

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Метка «у этого автора есть незагруженное».
 *
 * Стоит в углу карточки, а не на аватаре: обводка вокруг иконки читалась как
 * часть самой картинки и терялась на светлых обложках.
 */
@Composable
internal fun CreatorPendingDot(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(CreatorDotSize)
            .background(color = DOT_COLOR, shape = CircleShape)
            /** Контур: без него голубая точка пропадает на светлой обложке. */
            .border(width = 1.5.dp, color = Color.White, shape = CircleShape)
    )
}

internal val CreatorDotSize = 14.dp

/**
 * Ширина полосы под метку слева от карточки.
 *
 * Место занимается всегда, даже когда метки нет: иначе аватар и подписи
 * прыгали бы вбок каждый раз, когда автор догружается.
 */
internal val CreatorDotLane = 20.dp

private val DOT_COLOR = Color(0xFF4FC3F7)
