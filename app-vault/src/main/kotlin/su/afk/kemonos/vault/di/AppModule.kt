package su.afk.kemonos.vault.di

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import su.afk.kemonos.vault.extract.ExtractService
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import su.afk.kemonos.vault.files.VaultRoot
import su.afk.kemonos.vault.files.VaultPaths
import su.afk.kemonos.download.api.IDownloadFolderOpener
import su.afk.kemonos.download.api.IDownloadStaging
import su.afk.kemonos.vault.extract.toOptions
import su.afk.kemonos.vault.extract.UnpackResult
import su.afk.kemonos.vault.extract.Unpacker
import su.afk.kemonos.pawchive.archive.ExtractOutcome
import su.afk.kemonos.pawchive.archive.PawArchiveHandler
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Downloads made from the Download menu are unpacked the way the Unpack menu
 * does it: same layout, and the creator's saved passwords are tried too.
 */
@Singleton
class AppArchiveHandler @Inject constructor(
    private val service: ExtractService,
) : PawArchiveHandler {

    override suspend fun handle(
        archive: File,
        texts: List<String>,
        extraPasswords: List<String>,
        deleteArchive: Boolean,
    ): ExtractOutcome {
        /** Every finished download comes through here, pictures included. */
        if (Unpacker.typeOf(archive) == null) return ExtractOutcome.Skipped
        val settings = service.settings.value
        val result = service.unpack(
            archive = archive,
            options = settings.copy(deleteArchive = deleteArchive).toOptions(),
            typed = extraPasswords,
            postTexts = texts,
        )
        return when (result) {
            is UnpackResult.Done -> ExtractOutcome.Extracted(result.written + result.skipped, result.password.isNotEmpty())
            is UnpackResult.NeedsPassword -> ExtractOutcome.PasswordNeeded(result.tried)
            is UnpackResult.Unsupported -> ExtractOutcome.Failed(result.reason)
            is UnpackResult.Failed -> ExtractOutcome.Failed(result.reason)
        }
    }
}

/**
 * Downloads are written into the app's private storage while they run, never
 * into Download or other shared folders, and moved to the outbox when done
 * (then encrypted and uploaded). Private: other apps cannot read them.
 */
@Singleton
class AppDownloadStaging @Inject constructor(
    @param:dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : IDownloadStaging {
    override fun root(): File = File(context.noBackupFilesDir, "staging")

    /**
     * Queue files are transferred by the app itself, inside the queue's
     * foreground worker. On Android 16 the system downloader runs under the
     * app's job quota (20 minutes an hour, 75 files an hour), and on the S26 a
     * queue stood still whenever the app left the screen.
     */
    override fun transfersInProcess(): Boolean = true

    /**
     * A download outside a queue: the transfer job (Android 14+, asked for
     * while the app is on the screen) keeps the app going in the background
     * until it is done and sent ([su.afk.kemonos.vault.store.TransferJobService]).
     * Without it, Android 15+ cuts the network of an app in the background.
     */
    override fun startedOutsideQueue() {
        su.afk.kemonos.vault.store.TransferJobs.offer(context, estimatedBytes = 0)
    }
}

/**
 * A tap on a finished download's folder in the progress list opens it in
 * Browse, not in the system file manager: the files are in the save folder,
 * which Browse shows.
 */
@Singleton
class AppFolderOpener @Inject constructor(
    private val root: VaultRoot,
) : IDownloadFolderOpener {

    private val _requests = MutableSharedFlow<File>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Folders to show in Browse (vault paths); the shell switches menus for each. */
    val requests: SharedFlow<File> = _requests.asSharedFlow()

    /** A finished download (in the outbox, or already uploaded): its folder in the vault. */
    override fun openFolderOf(file: File): Boolean {
        val segments = root.segmentsOf(file) ?: return false
        val folder = if (file.isDirectory) segments else segments.dropLast(1)
        return _requests.tryEmit(VaultPaths.fileOf(folder))
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class AppModule {
    @Binds
    abstract fun bindArchiveHandler(impl: AppArchiveHandler): PawArchiveHandler

    @Binds
    abstract fun bindDownloadStaging(impl: AppDownloadStaging): IDownloadStaging

    @Binds
    abstract fun bindFolderOpener(impl: AppFolderOpener): IDownloadFolderOpener

    /** Google account tokens for Drive links that open only after a sign-in. */
    @Binds
    abstract fun bindDriveTokens(impl: su.afk.kemonos.vault.drive.GoogleDriveTokens): su.afk.kemonos.pawchive.drive.DriveTokenSource

    /** The Google accounts screen, opened from the Pawchive settings and the notification. */
    @Binds
    abstract fun bindDriveAccountsScreen(impl: su.afk.kemonos.vault.drive.AppDriveAccountsScreen): su.afk.kemonos.pawchive.drive.PawDriveAccountsScreen
}
