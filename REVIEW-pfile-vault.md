# Pfile vault (app-vault) 検査報告

- 対象: `app-vault`（パッケージ `su.afk.kemonos.vault`）。元のコードは `main` ではなくブランチ `claude/zip-expansion-settings-2ob1zh` にある。
- このブランチ: `claude/vault-review-fixes`（元のブランチから分岐。`main` と元のブランチは変更していない）。
- 見直しの回数: 最初の検査 1 回 + 別の角度の見直し 10 回 + 最初の検査の再検査 1 回 = 計 12 回（最初の検査を除くと 11 回）。
- **ビルドとテストは一度も実行していない。** 作業環境から Google Maven と Android SDK に接続できなかったため、すべてコードを読んでの修正と指摘。実装の前に、まずこのブランチをビルドし、`./gradlew :app-vault:testDebugUnitTest` を通すこと。
- 行番号はこのブランチの先頭コミット時点の目安。パスは `app-vault/src/main/kotlin/su/afk/kemonos/vault/` からの相対。
- 状態: **済** = このブランチで修正済み（ビルドで確認が必要）、**提案** = 未実装。重大度: 高 / 中 / 低。

## 実装の優先順（提案のみの項目）

1. 高（データ消失・暗号の安全性）: E2-1, D6-1, D6-2, D6-3, E2-9, F8-1, E2-2, C1-6, S3-2, S3-8, K0-2
2. 高（使えない画面）: U7-1
3. 中: 残りの「中」。特に S3-3, S3-4, S3-6, P4-1, P4-2, U7-2〜U7-8, F8-2〜F8-4, A9-1, A9-2, A9-4, R10-1, R10-2
4. 低: 残り

---

## 最初の検査（見直し 0）: 修正済み 32 件

コミット `ff1ab0f` と、その手直し `6ba574b` / 最新コミット。見直し 11 で 1 件ずつ再検査し、31 件は修正済み、1 件（編集画面で開きかけのファイル）は効いていなかったため最新コミットで直した。

| ID | 場所 | 重大度 | 状態 | 内容 |
|---|---|---|---|---|
| F0-1 | drive/VaultDriveApi.kt `executeCancellable` | 高 | 済 | 止めた送受信が最後まで流れ続けた。OkHttp の Call をコルーチンと一緒に中止。 |
| F0-2 | drive/VaultDriveApi.kt `download` / `retrying(position)` | 中 | 済 | 長いダウンロードが数回切れると失敗扱い。進んだら試行回数を戻す。トークン再発行も進んだ後なら再度許す（最新コミットで専用の目印に変更）。 |
| F0-3 | drive/VaultDriveApi.kt `callBytes` | 中 | 済 | 範囲指定を無視された 200 で全体をメモリに読む。0 から始まる範囲で小さいファイル全体の 200 は受け入れる。 |
| F0-4 | drive/VaultDriveApi.kt `sendResumable` | 中 | 済 | 再発行済みの印が戻らず、1 時間を超える送信が止まる。止めた送信が通信エラー扱いになる問題も。 |
| F0-5 | drive/DriveBudget.kt `StorageRoom.reserve` | 中 | 済 | 空き容量の問い合わせ中にロックを握り続けた。問い合わせは readLock で一度に 1 つ、中止時は次回に再問い合わせ。 |
| F0-6 | store/VaultImport.kt 停止判定 2 か所 | 中 | 済 | 大きいファイル 1 つの送信中に 30 分で取り込みが止まった。送ったバイト数も進捗として数える。 |
| F0-7 | store/VaultIndex.kt `refresh` | 中 | 済 | 一覧の読み込みが同時に 2 つ始まり得た（compareAndSet）。 |
| F0-8 | store/VaultIndex.kt `refresh` | 高 | 済 | 読み込み中にロックや切り替えをすると古い保管庫の一覧が混入。古い結果と途中で足した項目を捨てる。 |
| F0-9 | store/VaultIndex.kt `add`/`flush` | 中 | 済 | 読み込み中に足した項目が消えることがあった。木と同じロックの中で記録。 |
| F0-10 | store/VaultIndex.kt `write` | 中 | 済 | 書き込みの重なりと電源断での破損。writeLock と fsync。 |
| F0-11 | store/VaultIndex.kt `loadOrSync` | 高 | 済 | ロック中に古い保管庫の木が戻る。ロックの中で鍵と場所を確かめる。 |
| F0-12 | store/VaultSession.kt `create` | 高 | 済 | 保管庫が二重に作られ最初の中身が見えなくなる。既存があれば入力したパスフレーズで開き、合わなければ `VaultExistsException` で知らせる。 |
| F0-13 | store/VaultSession.kt create/unlock/changePassphrase | 中 | 済 | 中止がエラー表示になる。CancellationException を投げ直す。 |
| F0-14 | store/VaultSession.kt `unlock` | 低 | 済 | 鍵の保存（Keystore と prefs）がメインスレッド。 |
| F0-15 | crypto/VaultFile.kt `VaultReader` | 中 | 済 | 頭が読めないファイルを閉じない。 |
| F0-16 | store/VaultCache.kt `reader`/`readerIfLocal`/`head` | 中 | 済 | 壊れたキャッシュを取り直さない。ロック後に復号済みの頭を戻さない。読み手を作る途中で中止されたら閉じる（最新コミット）。 |
| F0-17 | store/VaultProvider.kt `openFile` | 低 | 済 | 記述子を作れないとき読み手を閉じない。 |
| F0-18 | crypto/PassphraseWrap.kt `unwrap` | 中 | 済 | 壊れた鍵ファイルの反復回数で延々と計算。1,000〜10,000,000 に制限。 |
| F0-19 | extract/Unpacker.kt `isOutOfSpace` | 中 | 済 | 容量不足が「パスワード違い」になる。 |
| F0-20 | extract/Unpacker.kt `RarReader.verify` | 中 | 済 | ソリッド RAR のパスワード確認が常に失敗。最初のファイルで確認。 |
| F0-21 | extract/ExtractService.kt `unpackVault` | 高 | 済 | 画面を離れると復号済みの作業ファイルが残る。NonCancellable で削除。 |
| F0-22 | layers/EditViewModel.kt `closeDoc` | 中 | 済 | 描画中のファイルを閉じていた。仕事が止まってから閉じる。 |
| F0-23 | layers/EditViewModel.kt `repaint`/`startThumbs` | 中 | 済 | 前のファイルの結果が次のファイルに出る。 |
| F0-24 | layers/EditViewModel.kt `open` (materialize) | 中 | 済 | 中止したダウンロードのエラーが次のファイルに出る。 |
| F0-25 | layers/EditViewModel.kt `open` (LayerFiles.open) | 中 | 済 | 開いている途中で離れるとファイルが閉じられない。最新コミットで修正（最初の版は withContext が結果を捨てるため効いていなかった）。CLIP の平文コピーは作業フォルダーに置く。 |
| F0-26 | layers/ClipReader.kt | 中 | 済 | 壊れたチャンクの大きさで無限ループ、細工したタイルでメモリ不足。 |
| F0-27 | layers/LayerThumbs.kt | 高 | 済 | PSD/CLIP の縮小画像を暗号化せずディスクに保存。メモリのみに変更し、古い保存分を削除。 |
| F0-28 | wallpaper/WallpaperGl.kt | 中 | 済 | 準備前の動画に start/pause して読めない扱いになる。 |
| F0-29 | browse/BrowseViewModel.kt | 中 | 済 | 前のフォルダーのプレビューやマークが新しいフォルダーに出る。マークの仕事が積み重なる。 |
| F0-30 | browse/PostBrowse.kt | 低 | 済 | 拡大したままページが変わりスワイプできない。 |
| F0-31 | shell/VaultScreen.kt, store/VaultUploader.kt | 低 | 済 | 送信待ちとキャッシュの走査がメインスレッド。キャッシュ上限の表示が変わらない。上限変更と全消去を順番に実行。 |
| F0-32 | AndroidManifest.xml, res/xml/data_extraction_rules.xml | 高 | 済 | Android 12 以降のバックアップと機種変更でアプリのデータが移る。すべて除外。 |

### 最初の検査で見つけて入れなかったもの（提案）

| ID | 場所 | 重大度 | 内容 |
|---|---|---|---|
| K0-1 | store/VaultUploader.kt `claimName` | 中 | 名前とサイズだけで同じファイルと見なし、別のファイルを消し得る。 |
| K0-2 | store/ImportRules `safeToDelete` | 高 | 時刻が 0 の時に削除を許す（テストがこれを前提にしている）。 |
| K0-3 | AndroidManifest.xml `usesCleartextTraffic` | 低 | http を許可したまま。 |
| K0-4 | res/xml FileProvider paths | 中 | 共有の範囲が広すぎる。 |
| K0-5 | VaultApp.kt `runBlocking` | 低 | 起動時にメインで待つ。 |
| K0-6 | extract (Unpacker) | 中 | 展開後の大きさに上限がない（zip bomb）。7z のメモリ上限も無し。 |
| K0-7 | extract 一括解凍の「停止」 | 低 | 今の書庫を止めない。 |
| K0-8 | VaultTransfer フォルダー作成 | 中 | 再送でフォルダーが二重に作られる（generateIds を使う）。`nextId` がエラーを握りつぶす。 |
| K0-9 | 速度 | 低 | VaultTree.minus が O(N)（minusAll を作る）、VaultReader の区画 LRU、NameCipher の Mac 使い回し、最初の 96KB 読み、索引の書き直し頻度、送信中に一覧全体を 0.5 秒ごとに再描画。 |
| K0-10 | その他 | 低 | 同意画面が 2 回出る、回転で通知権限を再要求、パスフレーズ欄を消さない、WallpaperStore の書き込み順、フォルダー選択の古い結果、NextPicture の端、PSD 統合画像の明るい縁、CLIP マスクのメモリ、Unpacker の rename 代替、送信セッションの prefs が残る、予算の二重計上。 |

---

## 見直し 1: 並行処理と画面の寿命

| ID | 場所 | 重大度 | 状態 | 内容と直し方 |
|---|---|---|---|---|
| C1-1 | layers/EditViewModel.kt `open` | 高 | 済 | F0-24。 |
| C1-2 | extract/ExtractService.kt `unpackHeld` (~219), `materialize` (~135) | 中 | 提案 | コルーチンの中止が展開処理に届かず、画面を離れても最後まで展開しロックを握る。`val job = coroutineContext.job; cancelled = { stop() \|\| !job.isActive }`、`decryptTo` の進捗でも確認。 |
| C1-3 | store/VaultIndex.kt `loadOrSync` | 中 | 済 | F0-11。 |
| C1-4 | store/VaultIndex.kt `refresh` | 中 | 提案 | 読み込み中に削除した項目が一覧の置き換えで戻る（開くと 404）。`removedDuringSync` を記録し `plusAll(late)` の後で除く。compareAndSet が `syncedAt` の変化だけで失敗し、頼まれた再読み込みが飛ぶ: `running` を見るまで繰り返す。 |
| C1-5 | store/VaultCache.kt `head` | 低 | 済 | F0-16。 |
| C1-6 | store/VaultOutbox.kt `put` (~118) と `pruneEmpty` (~127) | 高 | 提案 | 送信の終わりが、移動直前に作ったフォルダーを消し、移動が失敗して null。`unpackVault` が null を無視し、ファイルが作業フォルダーごと消える（取り込み・編集の保存も同じ）。移動の前後で親フォルダーを hold/release、1 回再試行、null は失敗として扱う。D6-6 も参照。 |
| C1-7 | drive/VaultDriveApi.kt `callBytes` | 低 | 済 | F0-3。 |
| C1-8 | drive/VaultDriveApi.kt `sendResumable` | 低 | 済 | F0-4。 |
| C1-9 | browse/BrowseViewModel.kt `loadBadges` (~686) | 低 | 提案 | Default スレッドから `previewBadgeJob` を書き、`_state.value.path` を後から読む。`s.path` を渡し、Main で呼ぶ。 |
| C1-10 | store/VaultSession.kt `create` | 高 | 済 | F0-12。 |
| C1-11 | drive/DriveBudget.kt `reserve` | 低 | 提案 | `forget()` と読み込み中の問い合わせが重なると、送信済みバイトが少なく数えられる。 |

## 見直し 2: エラー処理と境界の値

| ID | 場所 | 重大度 | 状態 | 内容と直し方 |
|---|---|---|---|---|
| E2-1 | store/VaultImport.kt ~433, ~524 | 高 | 提案 | 取り込み後の削除が、途中までしか写せなかった元ファイルを消し得る（書き込み中のファイル、早く終わる provider）。記録するのはコピーの長さで、時刻はコピーに付け直すので確認が常に通る。Android が報告した大きさと違えば失敗扱いで削除に回さない。`confirm()` で元の大きさと更新時刻を問い直し、一致する時だけ消す。 |
| E2-2 | extract/Unpacker.kt ~383, ~563 | 高 | 提案 | 名前を 180 文字で切るが上限は 255 バイト。日本語は 1 文字 3 バイトなので ENAMETOOLONG で全体が巻き戻り、パスワード有りだと「パスワード違い」になる。UTF-8 で 200 バイト以下に切り、拡張子を残し、サロゲートを割らない。ENAMETOOLONG も候補を打ち切る条件に。 |
| E2-3 | extract/Unpacker.kt ~275, ~531 | 中 | 提案 | 暗号化されていない壊れた書庫を、パスワード帳の候補の数だけ丸ごと展開し直す。`isEncrypted` が false なら `""` だけ試す。 |
| E2-4 | drive/VaultDriveApi.kt `callBytes` | 低 | 済 | F0-3。 |
| E2-5 | drive/VaultDriveApi.kt `retrying` | 中 | 済 | F0-2（再発行の目印）。 |
| E2-6 | drive/DriveBudget.kt | 中 | 済 | 同時の reserve がそれぞれ問い合わせていた。readLock で 1 つに。 |
| E2-7 | drive/VaultDriveApi.kt ~506 | 低 | 提案 | 進まない 308 が上限なしで繰り返す。`++failures > MAX_RETRIES` で止め、間を置く。 |
| E2-8 | drive/VaultDriveApi.kt ~669, ~524 | 中 | 提案 | 送信元ファイルの読み取りエラー（変更・EOF・消失）を通信エラーとして 5 回再試行し、送信全体を止める。`LocalSourceException` を分けてそのファイルだけ失敗に。 |
| E2-9 | extract/ExtractService.kt ~148 | 高 | 提案 | 「書庫を消す」が、中身を送信待ちに入れた時点で元の書庫をゴミ箱へ送る。中身が上がらないとゴミ箱にしか残らず 30 日で消える。送信待ちが空になってから捨てる。 |
| E2-10 | store/VaultCache.kt 後回しの clear | 中 | 済 | ロック解除後に走らないよう確認。 |
| E2-11 | store/VaultCache.kt `headBytes`/`packHead` ~202-227 | 低 | 提案 | `runCatching` が中止を握りつぶす。CancellationException を投げ直す。 |
| E2-12 | store/VaultCache.kt ~270, ~299 | 低 | 提案 | 完成済みの `.part` を最初から取り直す。長さが揃っていればすぐ rename。 |

## 見直し 3: 安全とプライバシー

| ID | 場所 | 重大度 | 状態 | 内容と直し方 |
|---|---|---|---|---|
| S3-1 | layers/LayerFiles.kt ~23, EditViewModel.kt | 高 | 一部済 | CLIP の SQLite 平文コピー（レイヤー名と全体のプレビュー PNG）が残る。保管庫のファイルは作業フォルダーへ（済）。端末のファイルは `cacheDir/clip` のまま: `db.close()` 直後に `SQLiteDatabase.deleteDatabase(copy)`、起動時に `cacheDir/clip` を消す（R10-6 と同じ）。 |
| S3-2 | MainActivity.kt ~25 | 高 | 提案 | FLAG_SECURE が無く、最近のアプリ一覧とスクリーンショットに復号した画像と名前が写る。`window.setFlags(FLAG_SECURE, FLAG_SECURE)`、少なくとも API 33+ で `setRecentsScreenshotEnabled(false)`。 |
| S3-3 | store/VaultUploader.kt ~1388, store/VaultImport.kt ~853 | 中 | 提案 | 通知のファイル名（作者名や投稿名）がロック画面に出る。`VISIBILITY_PRIVATE` と名前なしの `setPublicVersion`。 |
| S3-4 | WallpaperStore.kt ~26, LayerStateStore.kt ~37, BrowseViewModel.kt ~336, ExtractService.kt ~57 | 中 | 提案 | 復号した名前やパスが平文で保存され（壁紙、レイヤー状態、表示ルール、スクロール位置、展開記録、`passwords.json` の書庫パスワード）、「この端末で鍵を消す」でも残る。鍵を消した時に消すか、LocalSeal で封じる。 |
| S3-5 | Coil のメモリキャッシュ、LayerThumbs、VaultProvider | 中 | 提案 | ロック後も復号済みの画像がメモリに残る。鍵が消えた時に `FileImages.get(ctx).memoryCache?.clear()` と `LayerThumbs.clear()`（新設）。 |
| S3-6 | EditViewModel.kt ~349, WallpaperGl.kt ~271, ~286 | 中 | 提案 | ログに復号した名前やパスが出る。id にするか名前を外す。 |
| S3-7 | LayerThumbs.kt ~35 | 低 | 提案 | 古い平文の縮小画像は最初の `load()` まで残る。起動時に `clearWork()` の隣で消す。 |
| S3-8 | VaultUploader.kt ~1184, VaultTransfer.kt ~80 | 高 | 提案 | 送信の再開で、パス・大きさ・更新時刻が同じ別のファイルに同じ塩と nonce を使い得る（nonce の再利用）。`tagOf` に先頭と末尾 64KB の SHA-256 などを加える。 |
| S3-9 | LocalKeyStore.kt ~63 | 中 | 提案（設計） | 端末の鍵に本人確認が無く自動ロックも無い。意図でなければ BiometricPrompt か、バックグラウンドで一定時間後にロック。 |

## 見直し 4: 速度とメモリ

| ID | 場所 | 重大度 | 状態 | 内容と直し方 |
|---|---|---|---|---|
| P4-1 | store/VaultSession.kt init ~203, LocalKeyStore.kt ~44 | 中 | 提案 | 起動のたび（壁紙や WorkManager の起動も）メインで Keystore 復号。init を Locked/確認中にして IO で読み込み、`onKeyChanged` で知らせる。 |
| P4-2 | wallpaper/WallpaperController.kt ~49, ~114, ~127 | 中 | 提案 | 次の壁紙を選ぶためのフォルダー走査がメイン（ホームや解除のたび）。scope + Mutex で IO へ。 |
| P4-3 | layers/LayerThumbs.kt | 中 | 提案 | メモリのみにしたため再起動ごとに作り直し（F0-27 の代償）。鍵があれば LocalSeal で封じてディスクに置く。 |
| P4-4 | layers/EditScreen.kt ~286 | 低 | 提案 | 頭の JPEG をメインで復号しスクロールが詰まる。`withContext(Dispatchers.Default)`。 |
| P4-5 | layers/Compositor.kt ~38 | 中 | 提案 | 描画が中止できず、連打で 16MB 級の描画が重なる。`cancelled: () -> Boolean` を渡してノードごとに確認。 |
| P4-6 | wallpaper/AutoWallpaperService.kt ~64, ~82, ~144 | 中 | 提案 | reload が同時に 2 つ走り、古い結果が後に出る。`reloadJob` を 1 つにし `collectLatest`、表示前に現在の設定と照合。 |
| P4-7 | layers/EditViewModel.kt ~347 | 中 | 済 | F0-25。 |
| P4-8 | EditViewModel.kt ~450, LayerModel.kt ~135 | 低 | 提案 | 一括の表示切り替えでマップを層ごとに複製（O(N·K)）。`withAll` を作る。 |
| P4-9 | VaultScreen.kt `setCacheLimit` | 低 | 済 | 直列の dispatcher で順番に実行。 |
| P4-10 | VaultCache.kt 後回しの clear | 中 | 済 | E2-10。 |
| P4-11 | browse/BrowseViewModel.kt ~262, ~429 | 中 | 提案 | 投稿ビューアーのファイル一覧を木の変化ごとにメインで作り直す。`withContext(Dispatchers.Default)` の中へ。 |
| P4-12 | ui/VaultImages.kt ~97 | 低 | 提案 | Coil のキー計算でメインから木を引く。Entry に id を持たせる。 |
| P4-13 | EditViewModel.kt `persist` ~504 | 低 | 提案 | 切り替えごとの書き込みに順序がなく古い状態が残り得る。Mutex か最新だけ書く。 |

## 見直し 5: 最初の修正そのもの（コンパイルとテスト）

コンパイルエラーは見つからず、既存テストも壊れない見込み（DriveLimitsTest、PackTest、DriveUploadTest、VaultCryptoTest を手で追跡）。動作の後退 4 件は 2 回目のコミット `6ba574b` で修正済み: create の誤った「作りました」表示（F0-12）、StorageRoom の確認なし通過（F0-5）、古い一覧の追加項目の持ち越し（F0-8）、writeLock の宣言位置（F0-10）。

| ID | 場所 | 重大度 | 状態 | 内容 |
|---|---|---|---|---|
| R5-1 | extract/Unpacker.kt `verify` | 低 | 提案 | ソリッド RAR では候補ごとに最初のファイルを丸ごと展開（遅いが正しい）。F8-5 も参照。 |
| R5-2 | store/VaultUploader.kt ~803 | 低 | 提案 | `_progress.value = next` が 1 か所だけ素の書き込み。`update` に揃える。 |

## 見直し 6: データの整合と同期

| ID | 場所 | 重大度 | 状態 | 内容と直し方 |
|---|---|---|---|---|
| D6-1 | store/VaultIndex.kt `ensureFolder` ~389 | 高 | 提案 | 索引にあるフォルダーを Drive に確かめずに使う。別の端末で消したフォルダー（ゴミ箱）に送ると、一覧から消えたうえ端末の平文コピーは削除済み。親が 404 やゴミ箱なら木から外して作り直す。FIELDS に `trashed` を足し、`existing()` はゴミ箱の項目に null を返す。 |
| D6-2 | store/VaultUploader.kt `claimName` ~897, VaultImport.kt ~434, ~495 | 高 | 提案 | 古い索引の名前と大きさが一致すると「保管庫にある」と見なし、新しいダウンロードや元ファイル（取り込み後の削除）を消す。実物は別の端末で削除済みのことがある。`run()` の最初に、`syncedAt` が 10 分より古ければ `index.refresh()`。消す前にその項目を `trashed` 込みで 1 回確かめる。 |
| D6-3 | VaultUploader.kt ~965, ~1096; VaultIndex.kt ~213, ~259 | 中 | 提案 | 送信直後に平文を消すが、索引は 1.5〜10 秒後に書く。プロセスが落ちると最大 24 時間見えず、再送で「a (2)」。送信中にロックすると `nodesOf` が空を返し、索引から黙って落ちる。`addLater` が受け取ったかを返し、受け取らなければ平文を残す。送信の終わりとロック前に索引を同期で書き、PACK_PREFIX はその後に消す。鍵が消えたら送信を止める。 |
| D6-4 | BrowseViewModel.kt ~543, ~692; VaultTree.kt ~55, ~61 | 中 | 提案 | 同じ名前の項目が 2 つあると、2 つ目を開く・消す操作が 1 つ目に作用する（フォルダーごとゴミ箱も）。Entry に `node.id` を持たせて操作に使う。 |
| D6-5 | PawDownloadFinisher.kt ~318, PawStorage.moveWithoutOverwrite | 中 | 提案 | 別のファイルシステムへの移動で、保持なしに最終名へ直接コピーし、送信側が途中のファイルを拾う。移動前に `onPlacing`、または隠し名にコピーしてから rename。 |
| D6-6 | extract/ExtractService.kt ~147 | 中 | 提案 | `outbox.put` の null を無視し、完了扱いのうえ書庫をゴミ箱へ。null があれば Failed にしてゴミ箱へ送らない。 |
| D6-7 | EditViewModel.kt ~550, PawStorage.kt ~80 | 低 | 提案 | `freeName` が送信待ちを見ず、同じ長さの 2 回目の保存を「保存済み」として捨てる。送信待ちの名前も taken に入れる。 |
| D6-8 | VaultIndex.kt `trashMembers` ~344 | 低 | 提案 | 2 台が同じパックの別のメンバーをほぼ同時に消すと、片方の削除が失われる。書いた後に読み直して再試行。 |
| D6-9 | VaultIndex.kt ~444 | 低 | 提案 | rename の代替経路で良い索引を先に消す。`Files.move(ATOMIC_MOVE, REPLACE_EXISTING)` とフォルダーの sync。 |
| D6-10 | VaultIndex.kt `refresh` retainAll | 低 | 提案 | 10 分を超える一覧で、最初に上げたパックの情報を捨てる。木が参照しているパックは残す。 |
| D6-11 | VaultCache ダウンロードの 404 | 低 | 提案 | 外で消されたファイルが一覧に残り続ける。404 なら `index.remove(id)`。 |

## 見直し 7: 操作性と画面の状態

| ID | 場所 | 重大度 | 状態 | 内容と直し方 |
|---|---|---|---|---|
| U7-1 | extract/UnpackViewModel.kt ~71, UnpackDialog.kt ~99, ~131, ExtractViewModel.kt ~329 | 高 | 提案 | 鍵の有無が分からない書庫は「パスワードの有無を確認しています…」のまま、パスワードを入れるまで解凍できない。一覧でも「読み取れません」となり一括解凍から外れる。確認済みの印を持ち、null なら「試すまで分かりません」と出してボタンを有効に。`statusOf` で null を OPEN か CHECKING に。 |
| U7-2 | UnpackViewModel.kt ~111 | 中 | 提案 | 別の書庫の進捗を表示し、「中止」も効かない。`running.archive` が自分の時だけ反映し、それ以外は「他の解凍が終わるのを待っています」。 |
| U7-3 | UnpackViewModel.kt ~135, ExtractService.kt ~131 | 中 | 提案 | ダウンロード中は「中止」が効かず、閉じることもできない。`cancel()` で job を止め「中止しています…」。C1-2 と同時に。 |
| U7-4 | shell/AppShell.kt ~129, ~146 | 中 | 提案 | 保管庫の画面を開いたままタブを押しても中身が変わらず固まったように見える。タブの onClick で `showVault = false`。 |
| U7-5 | shell/VaultScreen.kt ~364 | 中 | 提案 | メッセージが長い画面の上端にあり見えず、消えない。`LaunchedEffect(message)` で先頭へスクロールするか Snackbar。状態が変わったら消す。 |
| U7-6 | VaultScreen.kt ~646, importResume ~289 | 中 | 提案 | 「続きから取り込む」が黙って元ファイルの削除を続ける。ボタン名に「・元を消す」を足すか、選択画面を出し直す。 |
| U7-7 | VaultScreen.kt ~586 | 中 | 提案 | 「この端末で鍵を消す」に確認がない。パスフレーズが必要になると説明するダイアログ。 |
| U7-8 | VaultScreen.kt ~565, ~467 | 中 | 提案 | 上限ボタン 4 つと「消す」が 360dp に収まらず、選択中の上限も分からない。FlowRow と FilterChip、「消す」は別の行で確認付き。 |
| U7-9 | VaultScreen.kt ~116 | 低 | 提案 | 「使用中」が起動時の値のまま。ON_RESUME で IO で計算し直す。 |
| U7-10 | UnpackDialog.kt ~176 | 低 | 提案 | キーボードの完了キーが無効なボタンを無視して解凍を始める。同じ条件を付ける。 |
| U7-11 | WallpaperScreen.kt ~326 | 低 | 提案 | フォルダーを一覧から外すだけなのに「削除」とゴミ箱アイコン。「外す」に。 |
| U7-12 | EditViewModel.kt ~559 | 低 | 提案 | 保存メッセージのファイル名が、改名後の実際の名前と違うことがある。`put` が返した名前を使う。 |
| U7-13 | EditScreen.kt ~541 | 低 | 提案 | グループ展開ボタンが 32dp（48dp 未満）。 |

## 見直し 8: ファイル形式

| ID | 場所 | 重大度 | 状態 | 内容と直し方 |
|---|---|---|---|---|
| F8-1 | extract/Unpacker.kt ~236, ~244, ~456 | 高 | 提案 | ソリッド RAR で 1 件でも飛ばす（Thumbs.db、__MACOSX、`..`、同じ大きさの既存ファイル）と、次のファイルが CRC で失敗し全体が巻き戻る（パスワード有りなら次の候補へ）。Windows で作った画像 RAR でよく起きる。`writeTo` を呼ばなかった時、ソリッドなら `rar.extractFile(header, Discard)`。 |
| F8-2 | layers/ClipReader.kt ~356 | 中 | 提案 | タイルの開始位置を zlib ヘッダーらしさで推測するため、長さの値がたまたま一致するとタイルが透明になる。候補をすべて保持し、正しい大きさに展開できるまで試す。 |
| F8-3 | layers/PsdReader.kt ~313, ~346 | 中 | 提案 | CMYK、インデックス、Lab、ダブルトーン、2 値、32bit、1bit の PSD が何も表示されずエラーも出ない。統合画像を作る（CMYK は反転して K を掛ける等）。最低でも `limitation != null && merged == null` でエラーを出す。 |
| F8-4 | Thumbs.kt ~41, AutoWallpaperService.kt ~210, ~267 | 中 | 提案 | EXIF の向きを無視し、縦の写真の縮小画像が横向きで暗号化した頭に保存される。壁紙の切り抜きもずれる。`ExifInterface.rotationDegrees` で回す。 |
| F8-5 | Unpacker.kt ~424, ~451 | 中 | 提案 | 確認に 0 バイトの項目を選ぶと、どのパスワードでも通ってしまう。0 より大きい最小の項目で確認。 |
| F8-6 | Unpacker.kt ~416 | 低 | 提案 | macOS の ZIP 名が分解形（NFD）のまま。`Normalizer.normalize(name, NFC)`。 |
| F8-7 | Unpacker.kt ~471, ~492 | 低 | 提案 | 7z の空ファイルが落ちる。ストリームの無いファイル項目も空で書く。 |
| F8-8 | Unpacker.kt ~509 | 低 | 提案 | 名前の無い 7z 項目で NPE。`setUseDefaultNameForUnnamedEntries(true)`。 |
| F8-9 | ClipReader.kt ~226, LayerFiles.kt ~50 | 低 | 提案 | 2MB を超える行で CLIP 全体が開けない。使う列だけ選び、統合画像の読み込みを runCatching に。 |
| F8-10 | PsdReader.kt ~242 | 低 | 提案 | 16bit PSD で統合画像の透明の印を失う。 |
| F8-11 | PsdReader.kt ~127, ~166 | 低 | 提案 | ベクトルマスクとピクセルマスクの両方がある層で、違うマスクを使う。 |
| F8-12 | Unpacker.kt ~407 | 低 | 提案 | Shift_JIS の名前の最後の字が 0x5C（ソ、表、能、十など）で拡張子が無いとフォルダー扱いで飛ばす。`/` 終わりと外部属性で判定。 |

## 見直し 9: Android の決まりと API レベル

| ID | 場所 | 重大度 | 状態 | 内容と直し方 |
|---|---|---|---|---|
| A9-1 | store/TransferJob.kt ~44, ~82, VaultApp.kt ~127 | 中 | 提案 | 固定のジョブ ID 61_101 が WorkManager の ID と重なり得て、送信ジョブが取り消されるか WorkManager のジョブが消える。`scheduler.forNamespace("vault-transfer")`（API 34）か `setJobSchedulerJobIdRange(0, 50_000)`。 |
| A9-2 | WallpaperViewModel.kt ~228, VaultImport.kt ~200 | 中 | 提案 | 永続 URI 権限を返さず上限に達し、古い壁紙や取り込みフォルダーの権限が落ちる。外す時に `releasePersistableUriPermission`、取り込み開始時に取り直す。 |
| A9-3 | WallpaperController.kt ~179, ~194 | 低 | 提案 | Doze で遅れたアラームが予定の切り替えを飛ばす。`setAndAllowWhileIdle`、目標時刻を extras に入れて範囲で判定。 |
| A9-4 | UnpackViewModel.kt ~105, ExtractViewModel.kt ~280 | 中 | 提案 | 解凍がジョブもフォアグラウンドサービスも無しに viewModelScope で走り、ホームに戻ると凍結される。`TransferJobs.offer` と、`TransferJobService.run` で解凍中は待つ。 |
| A9-5 | MainActivity.kt ~26, AppShell.kt ~121, VaultScreen.kt ~348 | 低 | 提案 | edge-to-edge でキーボードがパスフレーズ欄を隠す。横向きでナビバーの下に描く。`.imePadding()` と左右の safeDrawing。 |
| A9-6 | VaultApp.kt ~142, TransferJob.kt ~182, SendTiming.kt ~99 | 低 | 提案 | 起動直後の FGS 拒否で、最大 24 時間バックグラウンド送信が普通のワーカーになる。起動から 30 秒は蹴らないか、直後の拒否は短く扱う。 |
| A9-7 | VaultUploader.kt ~1174 | 低 | 提案 | Wi-Fi ロック（HIGH_PERF）は API 34 以降で効かない見込み。コメントを直す。 |
| A9-8 | WallpaperController.kt ~97 | 低 | 提案 | ロック画面だけのライブ壁紙を自分のものと見なさない。API 34+ で `FLAG_LOCK` も確認。 |

## 見直し 10: テストと後始末

### 追加すべきテスト（FakeDrive に `ignoreRange`、繰り返す `dropMediaAfter`、`unauthorizedNext` を足す）

1. DriveLimitsTest `a slow storage read does not hold up done and release`: 読み込みを待たせている間に `done(400)` が 500ms 以内に終わり、終わった後 `reserve(101)` が STORAGE で失敗する。
2. `many reserves share one storage read, and a stopped read is asked again`: 10 件の reserve で `reads == 1`。途中で 1 件止めると次は `reads == 2`。
3. `a range Drive ignores is refused, a small whole file is taken`: `readRange(id,10,20)` は 200 で失敗し再試行しない。`readRange(id,0,size+100)` は全体を返す。`download(from=5)` は何も書かずに失敗。
4. `a long download is cut and renewed many times and still finishes`: 3MB、30 万バイトごとに切断（MAX_RETRIES 超）、2 回目と 6 回目の切断後に 401。中身が一致し、再発行 2 回。何も届かない場合は 6 回で失敗。（最新コミットで再発行に専用の目印を付けたので通る見込み。最初の版では失敗した。）
5. `a stopped transfer ends its request at once`: 遅延 3 秒の FakeDrive で 100ms 後に中止し、800ms 以内に CancellationException で終わる。
6. VaultCryptoTest `a file that does not open closes its source`: 切れたコピー・別の鍵・壊れたマジックで `closed == true`。
7. `absurd key-file iteration counts are refused at once`: 1,000 は通り、999 と Int.MAX_VALUE と空の塩は 200ms 以内に null。
8. ClipLayersTest `damaged CLIP sizes and oversized tiles are refused`: Exta の大きさ `Long.MAX_VALUE` で sqlite が null。PLANE×5+1 で null、ちょうど ×5 は通る。`Unpacker.isOutOfSpace` も。

既存テストで壊れるものは見つからなかった。テストの無い危険な部分: VaultCache、VaultIndex、VaultSession、VaultProvider、送信エンジン、VaultImport、ExtractService、編集と閲覧の ViewModel（Context が要るので Robolectric が必要）。

### 閉じ忘れ

| ID | 場所 | 重大度 | 状態 | 内容と直し方 |
|---|---|---|---|---|
| R10-1 | store/VaultCache.kt `reader` | 中 | 済 | 作る途中で呼び出し側が中止されると読み手が閉じられない（速いスクロール）。最新コミットで修正。 |
| R10-2 | VaultCache.kt ~262, ~69, ~385 | 中 | 提案 | 中止した取得の `.part` が上限にも数えられず残り続ける。`trim()` で 1 日より古いものを消し、`forget()` でも消す。 |
| R10-3 | PsdReader.kt ~409, ~91 | 低 | 提案 | ZIP 圧縮チャンネルの Inflater が最後の行まで読まないと end されない。文書を閉じる時に全チャンネルを end。 |
| R10-4 | LayerExport.kt ~48 | 低 | 提案 | PngWriter の Deflater を end しない。finally で `end()`。 |
| R10-5 | Unpacker.kt ~249 | 低 | 提案 | rename の代替のコピーが失敗すると、切れたファイルが最終名で残る。コピー前に `out` を createdFiles に。 |
| R10-6 | ClipReader.kt ~89, EditViewModel.kt | 低 | 一部済 | S3-1 と同じ。 |
| R10-7 | ui/VaultImages.kt ~73 | 低 | 提案 | 読み手を作った後の例外で閉じない。try/catch で close。 |

## 見直し 11: 最初の検査の再検査

最初の検査の 32 件をもとのコードと比べて 1 件ずつ確認した結果: 31 件は修正済み、1 件（F0-25）は効いていなかったため最新コミットで修正。「実は問題でなかった」「悪化した」ものは無し。コンパイルエラーも見つからなかった。残る小さな点:

- F0-12: 鍵ファイルの無い途中まで作られたフォルダーは、探索で飛ばされ Drive に残る（低）。
- EditViewModel `repaint`: 古い描画が `painting = true` を次のファイルに一瞬立て得る。`editor { copy(painting = true) }` を launch の前（Main）に移すと無くなる（低）。
- F0-26: 実際のタイルに末尾の余分なバイトがあると落とされる可能性。本物の CLIP で確かめること。

## ビルド後に確かめること

1. ビルドと単体テスト。上の追加テスト 8 件。
2. 実機: 保管庫を作る途中で通信を切って作り直す（F0-12）、送信中に停止とロック（F0-1, F0-8, D6-3）、大きいファイル 1 つの取り込み（F0-6）、ソリッド RAR と Thumbs.db 入り RAR（F0-20, F8-1）、PSD/CLIP を開いてすぐ戻る（F0-25）、壁紙の動画（F0-28）、フォルダー移動中のプレビュー（F0-29）。
3. junrar の `Archive.mainHeader?.isSolid` がこの版で使えるか（コンパイルで分かる）。
