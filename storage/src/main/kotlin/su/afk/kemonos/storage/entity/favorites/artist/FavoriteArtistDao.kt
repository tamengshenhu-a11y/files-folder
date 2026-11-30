package su.afk.kemonos.storage.entity.favorites.artist

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import su.afk.kemonos.domain.SelectedSite

@Dao
interface FavoriteArtistsDao {

    /**
     * Сигнал «таблица изменилась»; само число никого не интересует.
     *
     * Выдача идёт страницами по OFFSET, а обновление списка чистит таблицу
     * целиком и вставляет её заново. Всё, что уже показано, после этого
     * съезжает: соседние страницы возвращают одного и того же автора, и
     * список падает на повторившемся ключе. По этому сигналу выдача
     * начинается заново.
     */
    @Query("SELECT COUNT(*) FROM favorite_artists WHERE site = :site")
    fun observeChanges(site: SelectedSite): Flow<Int>

    @Query("SELECT DISTINCT service FROM favorite_artists WHERE site = :site ORDER BY service ASC")
    suspend fun getDistinctServices(site: SelectedSite): List<String>

    // --- UPDATED ---
    @Query(
        """
        SELECT * FROM favorite_artists
        WHERE site = :site
          AND (:service = 'Services' OR service = :service)
          AND (:q = '' OR name LIKE '%' || :q || '%')
        ORDER BY updated ASC, service ASC, id ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageUpdatedAsc(
        site: SelectedSite,
        service: String,
        q: String,
        limit: Int,
        offset: Int,
    ): List<FavoriteArtistEntity>

    @Query(
        """
        SELECT * FROM favorite_artists
        WHERE site = :site
          AND (:service = 'Services' OR service = :service)
          AND (:q = '' OR name LIKE '%' || :q || '%')
        ORDER BY updated DESC, service ASC, id ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageUpdatedDesc(
        site: SelectedSite,
        service: String,
        q: String,
        limit: Int,
        offset: Int,
    ): List<FavoriteArtistEntity>

    // --- FAVED ---
    @Query(
        """
        SELECT * FROM favorite_artists
        WHERE site = :site
          AND (:service = 'Services' OR service = :service)
          AND (:q = '' OR name LIKE '%' || :q || '%')
        ORDER BY favedSeq ASC, service ASC, id ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageFavedAsc(
        site: SelectedSite,
        service: String,
        q: String,
        limit: Int,
        offset: Int,
    ): List<FavoriteArtistEntity>

    @Query(
        """
        SELECT * FROM favorite_artists
        WHERE site = :site
          AND (:service = 'Services' OR service = :service)
          AND (:q = '' OR name LIKE '%' || :q || '%')
        ORDER BY favedSeq DESC, service ASC, id ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageFavedDesc(
        site: SelectedSite,
        service: String,
        q: String,
        limit: Int,
        offset: Int,
    ): List<FavoriteArtistEntity>

    // --- REIMPORT ---
    @Query(
        """
        SELECT * FROM favorite_artists
        WHERE site = :site
          AND (:service = 'Services' OR service = :service)
          AND (:q = '' OR name LIKE '%' || :q || '%')
        ORDER BY lastImported ASC, service ASC, id ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageReimportAsc(
        site: SelectedSite,
        service: String,
        q: String,
        limit: Int,
        offset: Int,
    ): List<FavoriteArtistEntity>

    @Query(
        """
        SELECT * FROM favorite_artists
        WHERE site = :site
          AND (:service = 'Services' OR service = :service)
          AND (:q = '' OR name LIKE '%' || :q || '%')
        ORDER BY lastImported DESC, service ASC, id ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun pageReimportDesc(
        site: SelectedSite,
        service: String,
        q: String,
        limit: Int,
        offset: Int,
    ): List<FavoriteArtistEntity>

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM favorite_artists
            WHERE site = :site AND service = :service AND id = :creatorId
        )
        """
    )
    suspend fun exists(site: SelectedSite, service: String, creatorId: String): Boolean

    @Query(
        """
        SELECT * FROM favorite_artists
        WHERE site = :site
        ORDER BY favedSeq DESC
        """
    )
    suspend fun getAll(site: SelectedSite): List<FavoriteArtistEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<FavoriteArtistEntity>)

    @Query(
        """
        DELETE FROM favorite_artists
        WHERE site = :site AND service = :service AND id = :id
    """
    )
    suspend fun delete(site: SelectedSite, service: String, id: String)

    @Query("DELETE FROM favorite_artists WHERE site = :site")
    suspend fun clear(site: SelectedSite)

    @Transaction
    suspend fun replaceAll(site: SelectedSite, items: List<FavoriteArtistEntity>) {
        clear(site)
        if (items.isNotEmpty()) insertAll(items)
    }
}
