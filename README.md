<h1 align="center">files-folder</h1>

<p align="center">
  Android アプリ「Pawchive Folder」と、その土台になっている Kemonos 派生アプリのソース一式です。
  <br/>
  This repository is an unofficial fork of <a href="https://github.com/Helandy/Kemonos">Kemonos</a> (MIT).
  It holds the source of a few Android apps built from one Gradle project.
</p>

## アプリ一覧

ひとつの Gradle プロジェクトから、次の 4 本のアプリを作れます。applicationId がそれぞれ違うので、同じ端末に並べて入れられます。

| モジュール | アプリ名 | applicationId | 内容 |
|---|---|---|---|
| `app-browse-extract` | Pawchive Folder | `su.afk.kemonos.browseextract` | 保存したファイルの閲覧・解凍と、Pawchive からの一括ダウンロード。この fork の中心 |
| `app-pawchive` | Kemonos Pawchive | `su.afk.kemonos.pawchive` | Pawchive 専用のダウンローダー |
| `app-lite` | Kemonos Lite | `su.afk.kemonos.lite` | ダウンロードだけに絞った版 |
| `app` | Kemonos | `su.afk.kemonos` | 元の Kemonos とほぼ同じ全機能版(PikPak 転送を追加) |

Pawchive の画面とダウンロード処理は、ライブラリモジュール `pawchive-core` にまとめてあります。`app-pawchive` と `app-browse-extract` は、どちらもこれを組み込んでいます。

## Pawchive Folder

以前は「閲覧・解凍(仮)」という仮の名前でした。

下のメニューは「閲覧」「解凍」「ダウンロード」「壁紙」の 4 つです。

### 閲覧

- 保存先フォルダの中身を、一覧またはグリッドで表示します。表示方法はフォルダごとに覚えます。「ここから下すべて」と決めることもできます。
- ファイルが直接入っているフォルダには、先頭 20 件までのプレビューを出します。
- 画面の上に、端末の空き容量を出します。

### 解凍

- ZIP(AES を含む)と 7z、RAR4 に対応しています。RAR5 は読めないので「未対応」と表示します。
- パスワードは次の順に試します。開けられたパスワードは、そのクリエイターのパスワード帳に記録します。
  1. その場で入力したもの
  2. 同じクリエイターで以前に使えたもの(パスワード帳)
  3. 投稿の本文と、アーカイブと同じフォルダにある `.txt` から読み取ったもの
- 既存のファイルは上書きしません。中身を包んでいるだけの余分なフォルダは取り除きます。
- Shift_JIS で書かれた ZIP 内のファイル名も読めます。
- 名前の付け方は、ダウンロードと同じ方式(`<元の名前>(001).ext`)か、アーカイブと同じ名前のフォルダに入れる方式を選べます。

### ダウンロード

- Pawchive のお気に入りから投稿を選んで、まとめて保存します。お気に入りは検索でき、投稿は複数選べます。
- 保存先は `/storage/emulated/0/Pawchiv/<クリエイター>/<投稿>/` です。`Download` フォルダには置きません。ファイルはいったんアプリ専用の一時フォルダに落とし、届いたものから保存先へ移します。
- 同じファイルを二重に落とさないよう、URL に含まれるハッシュで記録しています。
- アプリを更新しても、途中だったキューを数秒で再開します。途中まで落としたファイルは続きから取得します。
- 一括キューのファイルは、アプリ自身のダウンローダー(OkHttp)で取得します。Android 16 ではシステムのダウンロードマネージャーもアプリのジョブ枠に数えられ、画面を閉じるとキューが止まったためです。
- 1 件だけのダウンロードと、一覧からのやり直しは、これまでどおりシステムのダウンロードマネージャーを使います。

### 壁紙

ライブ壁紙です。アルバムやフォルダの画像を、決めた間隔で切り替えます。切り抜き位置も設定できます。

### 必要な権限

- **すべてのファイルへのアクセス**: 一時フォルダから `Pawchiv` へ移すのに使います。これがないと、ファイルはアプリ専用フォルダに残ったままになり、解凍もされません。
- **通知**: 一括ダウンロード中の進み具合を出すのに使います。
- **正確なアラーム**: 壁紙を決めた時刻に切り替えるのに使います。

## 接続先への配慮

Pawchive の運営が出しているお願いに合わせて、次のように動きます。

- 同時に落とすファイルは 5 件まで
- リクエストの間隔は 1.3 秒以上
- 429 や 503 が返ったら、`Retry-After` の時間だけ待ってから、しばらく速度を落とす
- User-Agent はこのアプリだと分かるもの(`Kemonos/<version> (Android; personal archiver)`)。連絡先は入れていません(`SourcePolitePolicy.CONTACT`)

## ビルド

JDK 21 と Android SDK(compileSdk 37、minSdk 27)が必要です。

```sh
./gradlew :app-browse-extract:assembleDebug   # Pawchive Folder の debug APK
./gradlew testDebugUnitTest                   # 単体テスト
./gradlew assembleRelease                     # release(署名なし)
```

APK は `<モジュール>/build/outputs/apk/<buildType>/` に出ます。release ビルドは署名していないので、入れるときは自分の鍵で署名してください。

debug ビルドにだけ、検証用の入口(`src/debug` の `DebugDownloadReceiver` と `DebugCreatorsActivity`)が入っています。どちらも `android.permission.DUMP` で守っていて、`adb shell` からしか呼べません。release ビルドには入りません。

## 元の Kemonos について

`app` は、[Helandy/Kemonos](https://github.com/Helandy/Kemonos) の Android クライアント(kemono / coomer 向け)です。機能の説明とスクリーンショットは [docs/TECH_README.md](docs/TECH_README.md) と元のリポジトリを見てください。この fork では、PikPak への転送、一括ダウンロードのキュー、解凍の処理を足しています。

## 注意

- 非公式のアプリです。どのサイトの運営とも関係ありません。
- アプリはコンテンツを置いておらず、有料の壁も回避しません。
- 権利は、それぞれのコンテンツの持ち主にあります。各サイトの規約を守り、個人の範囲で使ってください。

## ライセンス

MIT License です。元の Kemonos の著作権表示をそのまま残しています。詳しくは [LICENSE](LICENSE) を見てください。
