package su.afk.kemonos.vault.browse

import su.afk.kemonos.vault.drive.DriveAuthException
import su.afk.kemonos.vault.drive.DriveHttpException
import su.afk.kemonos.vault.drive.DriveLimitReached
import su.afk.kemonos.vault.drive.LimitKind
import su.afk.kemonos.vault.store.TrashResult

/** What the screen says after a deletion: what went, what stayed and why. */
internal object TrashNotice {

    fun done(name: String, packed: Boolean): String =
        if (packed) "「$name」を削除しました（まとめて送った小さいファイルの 1 つのため、ドライブのゴミ箱には入りません）。"
        else "「$name」を Google ドライブのゴミ箱へ移しました（30 日以内ならドライブから戻せます）。"

    fun of(name: String, packed: Boolean, result: TrashResult): String {
        if (result.complete) return done(name, packed)
        /** The folder asked for is the last of [TrashResult.left]: it stays whenever anything in it does. */
        val inside = result.left.size - 1
        val stayed = if (inside == 0) "「$name」" else "「$name」と中のフォルダ $inside 個"
        val moved = if (result.moved > 0) "中のファイル ${result.moved} 件はゴミ箱へ移しましたが、" else ""
        val refusal = result.refusal
        val guide = if (refusal != null && refusal.reason in NOT_THIS_APPS) {
            "このアプリが作っていないもの（ドライブのサイトや別のアプリで入れたファイルなど）が中にあり、このアプリからは見えず、動かせません。" +
                "「ドライブで開く」でフォルダを開いてそれを削除し、もう一度ここでゴミ箱へ移してください。${codeOf(refusal)}"
        } else {
            refusal?.let(::why).orEmpty() + "「ドライブで開く」で残ったフォルダを確かめられます。"
        }
        return "$moved${stayed}は Google ドライブに断られて残りました。$guide"
    }

    /**
     * The folder [id] in Google Drive (the Drive app opens these links where
     * it is installed, a browser otherwise). Its name there is the encrypted
     * one; what another app put in it shows under its own name.
     */
    fun driveUrl(id: String): String = "https://drive.google.com/drive/folders/$id"

    fun failed(name: String, error: Throwable): String = "「$name」を削除できませんでした。" + when (error) {
        is DriveAuthException -> "Google アカウントの確認が必要です。保管庫の画面から開き直してください。"
        is DriveLimitReached -> when (error.kind) {
            LimitKind.API_DAILY -> "今日の Google ドライブへの依頼の上限に達しています。日本時間の夕方以降にもう一度お試しください。"
            else -> "Google ドライブの上限に達しています（${error.kind.name}）。時間をおいてお試しください。"
        }
        is DriveHttpException -> when {
            error.code == 0 -> "通信できませんでした。ネットワークを確かめてください。"
            error.rateLimited -> "Google ドライブが混み合っています。少し待ってからお試しください。"
            else -> why(error)
        }
        else -> "（${error.javaClass.simpleName}: ${error.message.orEmpty().take(120)}）"
    }

    /** Drive's reason, said plainly where it is known, with the code and reason as Drive gave them. */
    fun why(error: DriveHttpException): String {
        val plain = when {
            error.reason in NOT_THIS_APPS -> "このアプリが作っていないもの（ドライブのサイトや別のアプリで入れたファイルなど）が中にあり、このアプリからは動かせません。Google ドライブのアプリかサイトで削除してください。"
            error.code == 0 -> "Google ドライブから時間内に答えがありませんでした。"
            error.code >= 500 -> "Google ドライブ側の一時的な不調です。時間をおいてお試しください。"
            else -> "Google ドライブが受け付けませんでした。"
        }
        return plain + codeOf(error)
    }

    private fun codeOf(error: DriveHttpException): String {
        val code = listOfNotNull(error.code.takeIf { it != 0 }?.toString(), error.reason?.takeIf { it.isNotEmpty() }).joinToString(" ")
        return if (code.isEmpty()) "" else "（$code）"
    }

    /** Drive's reasons for an item this app may not change (`drive.file` covers only what it made or opened). */
    private val NOT_THIS_APPS = setOf("appNotAuthorizedToChild", "appNotAuthorizedToFile", "insufficientFilePermissions", "insufficientPermissions")
}
