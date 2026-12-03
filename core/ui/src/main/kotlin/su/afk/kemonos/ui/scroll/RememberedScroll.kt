package su.afk.kemonos.ui.scroll

import android.content.Context
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter

/**
 * Every scrollable list in the app remembers where it was: one store for the
 * whole app, kept across launches ([ScrollMemory]). Lists take it from here,
 * or from [AppScrollMemory] when nothing is provided.
 */
val LocalScrollMemory = staticCompositionLocalOf<ScrollMemory?> { null }

object AppScrollMemory {
    @Volatile private var instance: ScrollMemory? = null

    fun get(context: Context): ScrollMemory = instance ?: synchronized(this) {
        instance ?: ScrollMemory(
            PrefsSpotStore(context.applicationContext.getSharedPreferences("browse_positions", Context.MODE_PRIVATE)),
        ).also { instance = it }
    }
}

@Composable
fun rememberScrollMemory(): ScrollMemory {
    val provided = LocalScrollMemory.current
    val context = LocalContext.current
    return provided ?: remember { AppScrollMemory.get(context) }
}

/**
 * Puts a list back where it was left once its items are in ([ready]), then
 * keeps writing down where it is as it scrolls (a moment after it stops).
 * Nothing is written while [holding] (the list is still on its way back).
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
fun RememberPosition(
    key: String,
    ready: Boolean,
    memory: ScrollMemory?,
    restore: suspend (ScrollSpot) -> Unit,
    current: () -> ScrollSpot,
    holding: () -> Boolean = { false },
) {
    if (memory == null) return
    var restored by remember(key) { mutableStateOf(false) }
    /** The list behind these can be swapped for a new one under the same key: always ask the latest. */
    val latestRestore by rememberUpdatedState(restore)
    val latestCurrent by rememberUpdatedState(current)
    val latestHolding by rememberUpdatedState(holding)
    LaunchedEffect(key, ready) {
        if (restored || !ready) return@LaunchedEffect
        memory.get(key)?.let { runCatching { latestRestore(it) } }
        restored = true
    }
    LaunchedEffect(key, restored) {
        if (!restored) return@LaunchedEffect
        snapshotFlow { latestCurrent() }
            .debounce(400)
            .filter { !latestHolding() }
            .collect { spot -> memory.put(key, spot) }
    }
}

/**
 * A list state that comes back where [key]'s list was left.
 *
 * A list that comes in pages may not reach the place yet: it goes to the end
 * of what is there and follows as more pages come, until it is there or the
 * person scrolls themselves.
 *
 * @param itemCount how many items the list has now.
 * @param ready its items are in, and rows have their final height.
 */
@Composable
fun rememberRememberedListState(key: String, itemCount: Int, ready: Boolean = itemCount > 0): LazyListState {
    val memory = rememberScrollMemory()
    val state = key(key) { rememberLazyListState() }
    val follow = rememberFollow(key)
    RememberPosition(
        key = key,
        ready = ready,
        memory = memory,
        restore = { spot -> follow.go(spot, itemCount, state.firstVisibleItemIndex, { state.firstVisibleItemIndex }) { i, o -> state.scrollToItem(i, o) } },
        current = { ScrollSpot(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset) },
        holding = { follow.target != null },
    )
    LaunchedEffect(key, itemCount) {
        follow.more(itemCount, state.firstVisibleItemIndex, { state.firstVisibleItemIndex }) { i, o -> state.scrollToItem(i, o) }
    }
    return state
}

@Composable
fun rememberRememberedGridState(key: String, itemCount: Int, ready: Boolean = itemCount > 0): LazyGridState {
    val memory = rememberScrollMemory()
    val state = key(key) { rememberLazyGridState() }
    val follow = rememberFollow(key)
    RememberPosition(
        key = key,
        ready = ready,
        memory = memory,
        restore = { spot -> follow.go(spot, itemCount, state.firstVisibleItemIndex, { state.firstVisibleItemIndex }) { i, o -> state.scrollToItem(i, o) } },
        current = { ScrollSpot(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset) },
        holding = { follow.target != null },
    )
    LaunchedEffect(key, itemCount) {
        follow.more(itemCount, state.firstVisibleItemIndex, { state.firstVisibleItemIndex }) { i, o -> state.scrollToItem(i, o) }
    }
    return state
}

/**
 * A plain scrolling column (settings pages, forms) that comes back to where
 * it was. [ready]: its content is in, so the height is known.
 */
@Composable
fun rememberRememberedScrollState(key: String, ready: Boolean = true): ScrollState {
    val memory = rememberScrollMemory()
    val state = key(key) { rememberScrollState() }
    RememberPosition(
        key = key,
        ready = ready,
        memory = memory,
        restore = { spot -> state.scrollTo(spot.offset) },
        current = { ScrollSpot(0, state.value) },
    )
    return state
}

@Composable
private fun rememberFollow(key: String): Follow = remember(key) { Follow() }

/** The place a list is still going back to, while its pages come in. */
internal class Follow {
    var target by mutableStateOf<ScrollSpot?>(null)
        private set
    private var landedAt by mutableIntStateOf(-1)

    suspend fun go(spot: ScrollSpot, count: Int, now: Int, first: () -> Int, scroll: suspend (Int, Int) -> Unit) {
        if (count <= 0) return
        if (spot.index < count) {
            scroll(spot.index, spot.offset)
            target = null
        } else {
            scroll(count - 1, 0)
            target = spot
            landedAt = first()
        }
    }

    suspend fun more(count: Int, now: Int, first: () -> Int, scroll: suspend (Int, Int) -> Unit) {
        val spot = target ?: return
        /** The person moved the list: their place wins. */
        if (now != landedAt) {
            target = null
            return
        }
        go(spot, count, now, first, scroll)
    }
}
