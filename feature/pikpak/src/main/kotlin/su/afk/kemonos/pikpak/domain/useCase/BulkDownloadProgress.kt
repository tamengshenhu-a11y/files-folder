package su.afk.kemonos.pikpak.domain.useCase

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import su.afk.kemonos.pikpak.api.BulkDownloadPhase
import su.afk.kemonos.pikpak.api.BulkDownloadState
import su.afk.kemonos.pikpak.api.IBulkDownloadProgress
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Счётчик живёт в памяти процесса.
 *
 * Переживать перезапуск ему незачем: воркеры продолжат работу сами, а полоса
 * прогресса — вещь справочная, и восстанавливать её из БД дороже, чем показать
 * заново при следующем запуске загрузки.
 */
@Singleton
internal class BulkDownloadProgress @Inject constructor() : IBulkDownloadProgress {

    private val _state = MutableStateFlow<BulkDownloadState?>(null)
    override val state: StateFlow<BulkDownloadState?> = _state.asStateFlow()

    override fun begin(creatorName: String, phase: BulkDownloadPhase) {
        _state.update { current ->
            /** Смена стадии одного и того же автора счётчики не сбрасывает. */
            if (current != null && current.creatorName == creatorName) {
                current.copy(phase = phase)
            } else {
                BulkDownloadState(
                    creatorName = creatorName,
                    totalFiles = 0,
                    completedFiles = 0,
                    phase = phase,
                )
            }
        }
    }

    override fun start(creatorName: String, totalFiles: Int) {
        _state.value = BulkDownloadState(
            creatorName = creatorName,
            totalFiles = totalFiles,
            completedFiles = 0,
            phase = BulkDownloadPhase.TRANSFERRING,
        )
    }

    override fun unpacking(creatorName: String, archives: Int) {
        _state.update { current ->
            /** Счётчики файлов не трогаем: разбор закончится, и они вернутся. */
            current?.copy(
                phase = BulkDownloadPhase.UNPACKING,
                pendingArchives = archives,
            ) ?: BulkDownloadState(
                creatorName = creatorName,
                totalFiles = 0,
                completedFiles = 0,
                phase = BulkDownloadPhase.UNPACKING,
                pendingArchives = archives,
            )
        }
    }

    override fun advance(files: Int) {
        if (files <= 0) return

        _state.update { current ->
            if (current == null) return@update null

            /**
             * Дойдя до конца, полоса остаётся на экране.
             *
             * Досчитанные файлы — это конец подготовки, а не работы: она бежит
             * впереди выгрузки, и последний файл считается отработанным задолго
             * до того, как окажется в облаке. Снимает полосу только [finish].
             */
            current.copy(
                completedFiles = (current.completedFiles + files).coerceAtMost(current.totalFiles),
            )
        }
    }

    override fun finish() {
        _state.value = null
    }
}
