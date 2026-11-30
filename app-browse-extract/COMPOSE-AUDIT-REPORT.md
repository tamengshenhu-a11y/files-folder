# Jetpack Compose Audit Report

Target: `app-browse-extract`（Pawchive Folder。監査時の名前は 閲覧・解凍(仮)）
Date: 2026-11-29
Scope: `app-browse-extract/src/main/kotlin`（新規に書いた画面・状態・ViewModel）。埋め込んでいる `:pawchive-core` と既存の Kemonos モジュールは対象外
Excluded from scoring: `src/test`
Confidence: High（ソースを読んだうえで Compose Compiler レポートで確認）
Overall Score: **78/100**（下の修正を入れた後の状態）

手順は Compose 監査スキル `hamen/jetpack-compose-audit` に従い、`krutikjain/android-mobile-frontend-design`・`android-ui-states-validation`・`android-compose-accessibility`・`skydoves/collecting-flows-safely` の観点も併用した。

## Scorecard

| Category | Score | Weight | Status | Notes |
|----------|-------|--------|--------|-------|
| Performance | 8/10 | 35% | solid | 名前付き composable 28/28 がスキップ可能。行ごとの小さな `File` 生成のみ残る |
| State management | 8/10 | 25% | solid | 画面ごとに StateFlow 1 本、派生値は ViewModel で計算、ライフサイクル連動の収集 |
| Side effects | 8/10 | 20% | solid | 合成中の状態書き込みとメインスレッドの書き込みを解消済み |
| Composable API quality | 7/10 | 20% | solid | 共通部品は良好。画面が ViewModel を直接受け取る |

## Critical Findings（監査で見つけ、このコミット範囲で修正したもの）

1. **Performance: 解凍一覧の絞り込み・集計を合成中に毎回実行していた**
   - Why it matters: 4 つのチップごとに全件フィルター、さらに `groupBy` と件数集計が再合成のたびに走っていた
   - Evidence（修正後）: `extract/ExtractViewModel.kt` の `derive()`、`extract/ExtractScreen.kt:140`（`state.groups` を読むだけ）
   - Fix: `ExtractState.derive()` で状態変化時に 1 回だけ計算。`ExtractStateTest` を追加
   - References: <https://developer.android.com/develop/ui/compose/performance/bestpractices>

2. **Performance: 一覧の各行・各セルでサブコンポジションしていた**
   - Why it matters: 行ごとの `SubcomposeAsyncImage` とセルごとの `BoxWithConstraints` は、長い一覧で測定パスを増やす
   - Evidence（修正後）: `ui/Common.kt:170`（`AsyncImage` を拡張子ブロックの上に重ねる）、`browse/BrowseScreen.kt:351`・`:357`（グリッド全体で 1 回だけ寸法計算し `GridCells.Fixed`）
   - References: <https://developer.android.com/develop/ui/compose/lists>, <https://developer.android.com/develop/ui/compose/performance/bestpractices>

3. **Side effects: ビューアが合成中に状態を書き換えていた（backwards write）**
   - Why it matters: 読んだ直後の状態を同じ合成内で書くと再度無効化される
   - Evidence（修正後）: `browse/ImageViewer.kt:151`（ページ離脱時のズーム解除を `LaunchedEffect(active)` へ）、`browse/ImageViewer.kt:168`（表示サイズは `onSizeChanged` で取得し、ジェスチャー処理でのみ読む）
   - References: <https://developer.android.com/develop/ui/compose/performance/phases>, <https://developer.android.com/develop/ui/compose/side-effects>

4. **Side effects: メインスレッドでディスクに書いていた**
   - Why it matters: `SharedPreferences.commit()` とパスワード帳の JSON 書き込みが UI のコールバックから直接走り、遅いストレージで ANR の恐れ
   - Evidence（修正後）: `extract/UnpackViewModel.kt:94`、`extract/ExtractViewModel.kt:168`・`:172`
   - References: <https://developer.android.com/kotlin/coroutines/coroutines-best-practices>

5. **State management: `collectAsState()` を使っていた**
   - Evidence（修正後）: `shell/AppShell.kt:67-69`、`extract/PasswordBookScreen.kt:52`
   - References: <https://developer.android.com/develop/ui/compose/state>

## Adjacent Findings

### Android Launch UX

- Android 12+ splash icon status: not configured（`windowSplashScreenAnimatedIcon` を設定していない。既定のアダプティブアイコン表示）
- References: <https://developer.android.com/develop/ui/views/launch/splash-screen>

### 見た目・アクセシビリティ（得点外。frontend-design / accessibility スキルの観点）

- 修正: 文字色とタイル色のコントラストを計算し、4.5:1 未満だった 6 色（ライトの「パスワード必要」3.64、補助文字 3.19 など）を調整
- 修正: 状態の切り欠きを「タイルと同系色の塗り」から「面の色の切り欠き＋状態色のアイコン」に変更（琥珀色の zip タイル上で鍵が見えにくかった）
- 修正: `MiddleEllipsis` を 2〜3 行の文字に使っていた（1 行でしか効かず、印なしで切れる）。一覧は末尾省略、ダイアログの題名は全文表示に
- 修正: スイッチ行を `selectable` から `toggleable` に（TalkBack がオン/オフとして読む）
- 修正: タイル名の固定高さ `height(34.dp)` を `minLines = 2` に（文字サイズを大きくすると切れていた）
- 確認: 文字サイズ 1.3 倍・ライト/ダーク両方で一覧・タイル・解凍ダイアログを撮影し、切れ・重なりがないこと

## Category Details

### Performance — 8/10

**Ceiling check**

- Strong Skipping: on（Kotlin 2.4.20）
- Ceiling table applied: SSM-on
- Module-wide `skippable%`: module.json はこのビルドでは出力されず（`release/` 配下）、CSV から算出
- Named-only `skippable%`: 28/28 = 100%
- Unstable shared types from compiler: composable に渡るのは ViewModel 3 種（参照が安定）、`UnpackDialogState`・`UnpackResult.Done`（`java.io.File` を含むが `equals` はパス比較）
- SSM-on binding evidence: 行ごとの `File(entry.path)` 生成（`browse/BrowseScreen.kt:308`・`:370`）。軽量で `equals` も正しいため上限には効かない
- Qualitative score: 8/10 / Ceiling: none / Applied score: 8/10

**What is working**

- すべての Lazy レイアウトに安定キー（`it.path`）、グリッドと一覧に `contentType`
- ビューアのズームは `graphicsLayer { }` 内で読み、描画フェーズに閉じている
- フォルダサイズ・アーカイブ状態はリスト表示後に IO で埋め、200〜250ms ごとにまとめて反映

**What is hurting the score**

- 行ごとの `File` 生成と日付・サイズ整形が合成中に走る（いずれも O(1)）

**Animation performance signals**: clean（`AnimatedVisibility` 1 か所のみ） / **Paging list signals**: not present

### State Management — 8/10

**What is working**

- 画面ごとに `MutableStateFlow` を非公開で持ち `asStateFlow()` で公開
- 解凍ダイアログの状態を ViewModel に置き、回転しても入力中のパスワードや進捗が残る
- 検索欄の開閉は `rememberSaveable`、並び順・表示形式は SharedPreferences に保存

**What is hurting the score**

- `BrowseScreen` / `ExtractScreen` / `PasswordBookScreen` が ViewModel を受け取るため、状態と操作を外から差し替えたプレビューやテストが書けない（`browse/BrowseScreen.kt:79`、`extract/ExtractScreen.kt:67`、`extract/PasswordBookScreen.kt:50`）
  · References: <https://developer.android.com/develop/ui/compose/state-hoisting>

### Side Effects — 8/10

**What is working**

- 復帰時の再読み込みは `LifecycleResumeEffect`（`shell/AppShell.kt:71`）
- パンくずの自動スクロールは `LaunchedEffect(path)` でキー付き
- 解凍処理は `Mutex` で 1 件ずつ、取り消し時は書いた分を消す

**What is hurting the score**

- `PawStartup.apply()` が `Application.onCreate` で `runBlocking`（Pawchive から引き継いだ初期化。Compose 外のため得点外だが起動時間に効く）
  · References: <https://developer.android.com/kotlin/coroutines/coroutines-best-practices>

**Animation side-effect signals**: clean / **Paging side-effect signals**: not present

### Composable API Quality — 7/10

**What is working**

- 共通部品（`FormatTile`・`EmptyNote`・`AccessNeeded`）は必須引数のあとに `modifier: Modifier = Modifier`
- 拡張子ブロックは画像の代替表示と読み込み中の表示を兼ねる 1 部品

**What is hurting the score**

- 画面 composable が ViewModel 型を引数に取る（State Management と同根。ここでは重複して減点しない分を API 側で 1 点）
  · References: <https://developer.android.com/develop/ui/compose/api-guidelines>

## Prioritized Fixes（残り）

1. 画面を「状態＋操作コールバック」を受ける形に分け、ViewModel は呼び出し側（`shell/AppShell.kt`）だけで扱う — `browse/BrowseScreen.kt:77`、`extract/ExtractScreen.kt:65` · <https://developer.android.com/develop/ui/compose/state-hoisting>
2. その上で Compose UI テスト（空・読み込み中・権限なし・パスワード違い）を追加 · <https://developer.android.com/develop/ui/compose/testing>
3. `PawStartup.apply()` の `runBlocking` をやめ、初回だけ必要な書き込みを非同期にする（`:pawchive-core` 側の変更になる） · <https://developer.android.com/kotlin/coroutines/coroutines-best-practices>

## Notes And Limits

- 監査したのは新モジュールのみ。`:pawchive-core`（ダウンロード画面）は既存コードのため対象外
- Adjacent coverage notes: UI テスト・スクリーンショットテストなし（JVM 単体テスト 32 件のみ）。キーボード/D-pad 対応は未検討。KMP なし
- Android Launch UX resources: not configured
- Strong Skipping mode: on
- Weight choice: 既定の 35/25/20/20
- Compiler diagnostics used: yes（`build/compose_audit/app-browse-extract-composables.csv`・`-classes.txt`。スキル同梱の init script を `--rerun` で適用）

## Suggested Follow-Up

- `material-3` 監査は不要と判断（独自の配色・タイポグラフィを Material3 の `colorScheme` に載せており、トークンは `ui/Theme.kt` に集約）
- `compose-agent focus on testing`：上の修正 1・2 と合わせて行う
