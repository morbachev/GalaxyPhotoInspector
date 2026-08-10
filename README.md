# Galaxy Photo Inspector

Galaxy S25 Ultraを主な検証端末とする、完全ローカル動作の写真整理支援Androidアプリです。端末名による機能分岐は行わず、API・MIMEタイプ・EXIF・XMP・ファイル構造から判定するため、今後のGalaxyでも動作できる構成を目指します。

## 現在できること

- Storage Access Frameworkの `ACTION_OPEN_DOCUMENT_TREE` で、ユーザーが明示的に選択したローカルフォルダを対象にする。
- 選択フォルダと配下の画像だけを再帰的に発見する。
- ファイル名、サイズ、MIMEタイプ、更新日時を取得する。
- EXIFから解像度、Make、Model、撮影日時を取得する。
- 実行端末の `Build.MANUFACTURER` / `Build.MODEL` とEXIFを正規化比較し、「現在端末」「現在端末以外」「UNKNOWN」に分類する。
- 現在端末以外または端末情報不明の大容量画像を、指定サイズ以上・サイズ降順の「圧縮候補」として表示する。
- Android Motion Photo FormatのXMPと末尾動画シグネチャを確認し、`MOTION` / `NOT MOTION` / `UNKNOWN` に分類する。
- Motion Photo件数、ファイル総容量、静止画部分とMotion部分の推定容量を表示する。
- 類似ファイル名、同一サイズ、類似名と同一サイズの3種類を「重複候補」として表示する。
- 解析を手動更新・キャンセルし、進捗とスキップ件数を表示する。
- 必要最小限の解析メタデータをアプリ内部のSQLiteへ保存し、次回起動時は保存結果を表示する。

## 現在できないこと

- 写真の削除、上書き、移動、リネーム、コピー、共有。
- Motion Photoの静止画化。
- 画像の圧縮・変換。
- ハッシュまたは画素内容による完全な重複判定。
- クラウド上のフォルダの解析。
- `UNKNOWN` のMotion PhotoをMotion Photoと断定すること。

個別ファイルのEXIF/XMPが壊れている、読み取り権限がない、形式が未対応などの場合は、そのファイルを `UNKNOWN` またはスキップとして扱い、可能な限り残りの解析を続行します。

## ファイルアクセス範囲

- 端末全体のMediaStore走査は行わない。
- 初期状態はフォルダ未選択で、DCIMやPicturesを自動走査しない。
- 選択ツリーURIから `DocumentsContract.buildChildDocumentsUriUsingTree()` で到達できる子孫だけを解析する。
- 選択フォルダを変更すると、以前の解析キャッシュを破棄する。
- フォルダ選択直後だけ自動解析する。それ以外は「更新」を押した場合だけ再解析する。
- アプリ復帰、通知パネル表示、ホーム復帰、画面回転では全件再走査しない。

キャッシュにはドキュメントURI、ファイル名、相対パス、サイズ、MIMEタイプ、EXIF結果、Motion Photo判定などだけを保存します。写真本体やサムネイルは保存しません。バックアップと端末間転送はManifestとXMLの両方で無効化しています。

## SAFによるWRITE grant

将来の「ユーザーが選択した写真を、ユーザーが選択した別フォルダへコピーする」機能に備え、フォルダ選択時にSAFの一時的・永続的なWRITE URI grantも要求します。プロバイダがWRITEを付与しない場合でも、現在の読み取り解析は利用できます。

現時点の本番ソースには、写真へ書き込む処理や `createDocument`、`deleteDocument`、`renameDocument`、`moveDocument`、出力ストリーム処理はありません。WRITE grantは能力として保持するだけです。将来も書き込みはユーザーが明示実行する「別フォルダへのコピー」に限定し、元ファイルの削除・上書き・移動・リネームには使用しません。

## データを外部送信しないこと

- `android.permission.INTERNET` を宣言しない。
- Analytics、Telemetry、広告SDK、クラッシュ送信、リモート設定を導入しない。
- 写真、URI、ファイル名、EXIF、XMP、解析結果を外部へ送信しない。
- 他アプリへの共有IntentやFileProviderを持たない。
- ログへ写真名、URI、実パスを出力しない。

ビルド時に、マージ済みManifestの権限・exported component allow-listと、本番ソースの写真変更・共有・MediaStore全件走査・ネットワークAPI禁止を検査します。

## 大量ファイルへの対応

- SAFとEXIF/XMPのストレージI/OはIO dispatcherで実行する。
- 重複候補分類と大規模フィルタ・ソートはDefault dispatcherで実行する。
- Coroutine cancellationとSAFの `CancellationSignal` を伝播する。
- 画面は「概要 → グループ一覧 → 詳細」の段階構造とし、一覧は `LazyColumn` で表示する。
- 巨大な重複候補グループは最初の200件だけを表示し、ユーザー操作で200件ずつ追加する。
- 10,000件の巨大グループと50,000件の解析結果を対象にしたJVMテストを含む。

## 今後予定している機能

1. ユーザーが検出結果から対象写真を選択する。
2. ユーザーがSAFでコピー先フォルダを明示的に選択する。
3. 元ファイルを変更せず、選択した写真をコピー先へ新規作成する。
4. コピー先でMotion Photoの静止画化や画像圧縮を行う。
5. コピー結果を検証したうえでユーザーへ報告する。

## Release成果物

- releaseビルドにはGit commit SHAを `BuildConfig.GIT_COMMIT_SHA` とリソースへ記録する。
- releaseはAndroid debug鍵を使用せず、`$GRADLE_USER_HOME/galaxy-photo-inspector-signing.properties` が参照する専用鍵で署名する。
- 署名設定が存在しない環境では `assembleRelease` を失敗させ、unsigned APKを最終成果物にしない。
- release署名鍵を失うと同一アプリへの更新インストールができないため、鍵と署名設定はソースとは別に安全に保管する。

## 実機で確認すべき項目

- Galaxy S25 Ultraの標準カメラで撮影したJPEG/HEIC Motion Photoが `MOTION` になること。
- Motion Photoではない写真、編集後に動画部分が失われた写真、壊れた写真が誤って `MOTION` にならないこと。
- S25 Ultraで撮影した写真のEXIF Make/Modelが「現在の端末」と判定されること。
- デジタルカメラ、旧スマホ、SNS・PC経由の画像が適切に「現在端末以外」または `UNKNOWN` になること。
- 数千〜数万件の実フォルダで、進捗、キャンセル、アプリ復帰、画面回転が正常に動作すること。
- フォルダの一部が読み取れない場合でも、残りの写真の解析が続くこと。
- 選択フォルダ外を参照しないこと。
- 端末再起動後もSAF永続権限と解析キャッシュを利用できること。
- Samsung独自の端末移行機能でも解析キャッシュが転送されないこと。

## 技術構成

- Kotlin
- Jetpack Compose / Material 3
- AndroidX ExifInterface
- Storage Access Framework / DocumentsContract
- SQLiteOpenHelper
- Gradle Kotlin DSL

`MainActivity` は依存関係の組み立てとCompose UIのホストに限定し、SAF走査、内容解析、重複分類、キャッシュはそれぞれ独立した境界に分離しています。
