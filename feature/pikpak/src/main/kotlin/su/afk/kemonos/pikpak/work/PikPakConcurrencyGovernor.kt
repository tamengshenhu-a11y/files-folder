package su.afk.kemonos.pikpak.work

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.getSystemService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import su.afk.kemonos.utils.net.SourcePolitePolicy
import kotlin.math.roundToInt

/** Стадия конвейера: у скачивания и отдачи разные каналы и разная ёмкость. */
internal enum class TransferStage {
    /**
     * Подготовка поста целиком.
     *
     * WorkManager запускает воркер на каждый пост сразу, и у автора с сотнями
     * постов их становится столько же. Без отдельного предела все они разом
     * разворачивают свои файлы и толпятся за одними и теми же слотами.
     */
    PREPARE,
    DOWNLOAD,
    UPLOAD,
}

/**
 * Сколько файлов стадии разрешено вести одновременно.
 *
 * Фиксированное число здесь всегда неверно: на Wi-Fi оно занижено, на мобильной
 * сети завышено, а на слабом канале лишние потоки просто делят одну и ту же
 * полосу и добавляют таймауты. Поэтому предел считается от заявленной скорости
 * подключения и правится по факту: медленные потоки и ошибки его сжимают,
 * стабильно быстрые — расширяют.
 *
 * WorkManager сам по себе ограничивает число одновременных воркеров, поэтому
 * пул в [su.afk.kemonos.pikpak.di.PikPakWorkModule] намеренно шире верхней
 * границы: решение о параллельности принимается здесь, а не размером пула.
 */
@Singleton
internal class PikPakConcurrencyGovernor @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {

    private val lock = Mutex()

    private val active = mutableMapOf<TransferStage, Int>()

    /**
     * Поправка к расчётному пределу, общая для обеих стадий.
     *
     * Держится в диапазоне [MIN_TRIM]..[MAX_TRIM]: канал один, и если он
     * захлёбывается на скачивании, отдаче тоже не станет лучше.
     */
    private var trim = 1.0

    suspend fun <T> withSlot(stage: TransferStage, block: suspend () -> T): T {
        acquire(stage)
        return try {
            block()
        } finally {
            release(stage)
        }
    }

    /**
     * Учёт результата стадии.
     *
     * Мелкие файлы в замер не берутся: у картинки на пару сотен килобайт
     * большая часть времени — рукопожатие и ответ сервера, а не передача. Такой
     * замер выглядит как «медленный канал» и сжимал бы параллельность именно там,
     * где она нужнее всего — на сотнях мелких файлов.
     *
     * @param bytes сколько байт прошло.
     * @param millis сколько это заняло.
     */
    suspend fun report(bytes: Long, millis: Long) {
        if (bytes < MIN_SAMPLE_BYTES || millis <= 0L) return

        val mbps = bytes * BITS_IN_BYTE * MILLIS_IN_SECOND / millis / BITS_IN_MEGABIT

        lock.withLock {
            trim = when {
                mbps < SLOW_STREAM_MBPS -> (trim - TRIM_STEP).coerceAtLeast(MIN_TRIM)
                mbps > FAST_STREAM_MBPS -> (trim + TRIM_STEP).coerceAtMost(MAX_TRIM)
                else -> trim
            }
        }
    }

    /** Сорванная передача — верный признак, что потоков больше, чем тянет канал. */
    suspend fun reportFailure() {
        lock.withLock {
            trim = (trim - FAILURE_TRIM_STEP).coerceAtLeast(MIN_TRIM)
        }
    }

    private suspend fun acquire(stage: TransferStage) {
        var wait = WAIT_STEP_MS

        while (true) {
            val acquired = lock.withLock {
                val running = active[stage] ?: 0
                if (running < limitFor(stage)) {
                    active[stage] = running + 1
                    true
                } else {
                    false
                }
            }

            if (acquired) return

            /**
             * Ожидание опросом, а не очередью продолжений: предел меняется на ходу.
             *
             * Шаг растёт: ждущих бывают сотни, и частый опрос превращает один
             * мьютекс в узкое место всего конвейера.
             */
            delay(wait)
            wait = (wait * 2).coerceAtMost(MAX_WAIT_STEP_MS)
        }
    }

    private suspend fun release(stage: TransferStage) {
        lock.withLock {
            val running = active[stage] ?: 0
            active[stage] = (running - 1).coerceAtLeast(0)
        }
    }

    /** Предел стадии: полоса канала, поделённая на то, что вытягивает один поток. */
    private fun limitFor(stage: TransferStage): Int {
        val limit = computeLimit(stage)

        /** Без этого проседание скорости не отличить от узкого канала. */
        if (limit != lastLogged[stage]) {
            lastLogged[stage] = limit
            android.util.Log.i("PikPakGovernor", "$stage limit=$limit trim=$trim")
        }

        return limit
    }

    private val lastLogged = mutableMapOf<TransferStage, Int>()

    private fun computeLimit(stage: TransferStage): Int {
        /**
         * Подготовка не связана с полосой: это ограничение на число постов
         * в работе, чтобы они не разворачивали тысячи ожиданий сразу.
         */
        if (stage == TransferStage.PREPARE) return PREPARE_SLOTS

        val capabilities = capabilities()

        val kbps = when (stage) {
            TransferStage.PREPARE -> null
            TransferStage.DOWNLOAD -> capabilities?.linkDownstreamBandwidthKbps
            TransferStage.UPLOAD -> capabilities?.linkUpstreamBandwidthKbps
        }

        val mbps = (kbps ?: 0) / KBPS_IN_MBPS.toDouble()

        val fromBandwidth = if (mbps <= 0.0) {
            /** Скорость неизвестна — берём осторожную середину, а не максимум. */
            DEFAULT_SLOTS
        } else {
            (mbps / PER_STREAM_MBPS).roundToInt()
        }

        val metered = capabilities.isMetered()

        /**
         * Скачивание упирается не в канал, а в просьбу держателя файловых
         * серверов: не больше пяти активных загрузок. К отдаче в облако это
         * не относится — там другой сервер и другие правила.
         */
        val stageCeiling = when (stage) {
            TransferStage.DOWNLOAD -> SourcePolitePolicy.MAX_ACTIVE_DOWNLOADS
            else -> MAX_SLOTS
        }

        val ceiling = if (metered) METERED_MAX_SLOTS else stageCeiling

        /**
         * На безлимитной сети один поток — всегда проигрыш: пока идёт
         * рукопожатие следующего файла, канал простаивает.
         */
        val floor = if (metered) METERED_MIN_SLOTS else MIN_SLOTS

        return (fromBandwidth * trim).roundToInt().coerceIn(floor, ceiling)
    }

    @Volatile
    private var cachedCapabilities: NetworkCapabilities? = null

    @Volatile
    private var capabilitiesReadAtMs = 0L

    /**
     * Свойства сети кэшируются на несколько секунд.
     *
     * Ожидающих слота корутин бывают сотни, и опрос через binder на каждую
     * попытку стоит дороже самого ожидания.
     */
    private fun capabilities(): NetworkCapabilities? {
        val now = System.currentTimeMillis()
        if (now - capabilitiesReadAtMs < CAPABILITIES_TTL_MS) return cachedCapabilities

        val manager = context.getSystemService<ConnectivityManager>()
        val network = manager?.activeNetwork

        cachedCapabilities = network?.let { manager.getNetworkCapabilities(it) }
        capabilitiesReadAtMs = now

        return cachedCapabilities
    }

    private fun NetworkCapabilities?.isMetered(): Boolean =
        this?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true

    private companion object {
        const val MIN_SLOTS = 3
        const val METERED_MIN_SLOTS = 1
        const val MAX_SLOTS = 8
        const val METERED_MAX_SLOTS = 2
        const val DEFAULT_SLOTS = 4

        /**
         * Сколько примерно вытягивает один поток.
         *
         * Одиночное TLS-соединение к OSS редко занимает весь канал, поэтому
         * оценка скромная: завышенная давала бы один поток на обычном домашнем
         * канале.
         */
        const val PER_STREAM_MBPS = 4.0

        /** Меньше этого замер показывает латентность, а не полосу. */
        const val MIN_SAMPLE_BYTES = 2L * 1024 * 1024

        const val SLOW_STREAM_MBPS = 1.5
        const val FAST_STREAM_MBPS = 10.0

        const val TRIM_STEP = 0.1
        const val FAILURE_TRIM_STEP = 0.25
        const val MIN_TRIM = 0.5
        const val MAX_TRIM = 1.5

        const val WAIT_STEP_MS = 250L
        /**
         * Освободившийся слот простаивает до этого срока.
         *
         * Шаг был большим, пока ожидающих были сотни: тогда частый опрос
         * превращал общий мьютекс в узкое место. Порции постов ограничивают их
         * десятками, и длинная пауза теперь только съедает пропускную способность.
         */
        const val MAX_WAIT_STEP_MS = 500L

        /** Сколько постов готовится одновременно. */
        /**
         * Постов в подготовке одновременно.
         *
         * Каждый занят в основном ожиданием сети, а сколько файлов реально
         * качается, решают слоты DOWNLOAD — так что запас здесь помогает их
         * загрузить, а не перегружает канал.
         */
        /**
         * Держится вровень с числом постов, отданных воркерам разом.
         *
         * Это последний рубеж: выдачу постов очередь придерживает сама, но
         * работы, воскрешённые WorkManager после перезапуска процесса, мимо
         * неё проходят. Шесть постов, делящих один запрос в секунду, ни один
         * крупный пост в отведённое фоновой работе время не укладывались.
         */
        const val PREPARE_SLOTS = 2

        const val CAPABILITIES_TTL_MS = 3_000L

        const val KBPS_IN_MBPS = 1000
        const val BITS_IN_BYTE = 8
        const val BITS_IN_MEGABIT = 1_000_000
        const val MILLIS_IN_SECOND = 1000
    }
}
