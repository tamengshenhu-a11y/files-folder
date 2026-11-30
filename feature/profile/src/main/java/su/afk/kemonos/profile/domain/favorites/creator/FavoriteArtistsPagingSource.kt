package su.afk.kemonos.profile.domain.favorites.creator

import androidx.paging.PagingSource
import androidx.paging.PagingState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import su.afk.kemonos.domain.SelectedSite
import su.afk.kemonos.domain.models.creator.FavoriteArtist
import su.afk.kemonos.domain.models.favorites.FavoriteSortedType
import su.afk.kemonos.profile.domain.repository.IFavoritesRepository

/**
 * @param changes сигнал о том, что список избранных переписали.
 */
internal class FavoriteArtistsPagingSource(
    private val store: IFavoritesRepository,
    private val site: SelectedSite,
    private val service: String,
    private val query: String,
    private val sort: FavoriteSortedType,
    private val ascending: Boolean,
    changes: Flow<Unit>,
) : PagingSource<Int, FavoriteArtist>() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        /**
         * Выданные страницы обесцениваются, как только таблицу переписали.
         *
         * Страницы отсчитываются от начала списка через OFFSET, а обновление
         * избранного не правит строки, а чистит таблицу целиком и вставляет её
         * заново. Всё, что уже показано, после этого съезжает, и следующая
         * страница возвращает автора, который на экране уже есть. Список от
         * повторившегося ключа падает — обход ленты во время фонового
         * обновления роняло приложение именно так.
         *
         * Первое значение пропускаем: запрос отдаёт его сразу при подписке, и
         * без этого источник обнулял бы себя на старте.
         */
        scope.launch { changes.drop(1).collect { invalidate() } }

        /** Источник больше не нужен: Pager уже строит следующий. */
        registerInvalidatedCallback { scope.cancel() }
    }

    override fun getRefreshKey(state: PagingState<Int, FavoriteArtist>): Int? {
        val anchor = state.anchorPosition ?: return null
        val page = state.closestPageToPosition(anchor) ?: return null
        return page.prevKey?.plus(page.data.size) ?: page.nextKey?.minus(page.data.size)
    }

    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, FavoriteArtist> {
        return try {
            val offset = params.key ?: 0
            val limit = params.loadSize.coerceAtMost(50)

            val data = store.pageFavoriteArtists(
                site = site,
                service = service,
                query = query,
                sort = sort,
                ascending = ascending,
                limit = limit,
                offset = offset,
            )

            val nextKey = if (data.size < limit) null else offset + data.size
            val prevKey = if (offset == 0) null else (offset - limit).coerceAtLeast(0)

            LoadResult.Page(data = data, prevKey = prevKey, nextKey = nextKey)
        } catch (t: Throwable) {
            LoadResult.Error(t)
        }
    }
}
