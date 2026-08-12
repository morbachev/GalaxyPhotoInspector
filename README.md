# Galaxy Photo Inspector

Galaxy S25 Ultraを主な検証端末とする、完全ローカル動作の写真整理支援Androidアプリです。端末名による機能分岐は行わず、API・MIMEタイプ・EXIF・XMP・ファイル構造から判定するため、今後のGalaxyでも動作できる構成を目指します。

## 現在できること

- Material 3の概要画面で、解析状態、選択フォルダ、画像件数・総容量、最終解析日時、Motion Photo・圧縮候補・重複候補をカード表示し、各一覧へ移動する。システムのダークモードとDynamic Colorに対応する。
- Motion Photo、圧縮候補、重複候補の詳細、全写真の手動整理を、写真中心のレスポンシブなサムネイルGridで確認する。カードのCheckboxを押した写真だけが明示選択され、写真カード自体のタップでは選択されない。
- 写真一覧を、新しい／古い順、容量の大きい／小さい順、解像度の高い／低い順で安定ソートする。Motion状態、撮影元、容量、解像度のうち画面に合う条件をANDで絞り込み、現在件数と総件数を表示する。
- 写真カードをタップすると、その時点のGridの絞り込み・並び順を固定したフルスクリーンViewerを開く。公式のCompose `HorizontalPager` で前後へスワイプでき、任意のタップ位置から開始し、filter外の写真へは移動しない。
- Viewerは1,600 px上限の軽量previewを先に表示し、拡大時だけ最大3,072 pxの高品質previewへ差し替える。1〜5倍のpinch zoom、pan、2.5倍のdouble tap zoomに対応し、fit時だけ横swipeをPagerへ渡す。200 MP写真も原寸decodeしない。
- `MOTION` と構造確定した写真では、同じViewer領域で埋め込み動画を再生できる。再生直前にsource identityとMotion構造を再検証し、READ-onlyのFileDescriptorと確定済みoffset/lengthだけを `MediaPlayer` へ渡す。一時MP4は作らない。
- 1枚以上選ぶと、全選択件数・メタデータ由来の合計容量・現在表示中の選択件数・コピー可能件数を示すcompactな選択トレイを表示する。表示中だけの一括選択／解除と、全選択解除を区別する。
- filter変更で画面から消えた写真の選択状態は保持するが、トレイからのコピー／移動対象は「選択中かつ現在表示中」の写真だけに限定する。source変更・再解析・process recreationでは選択を破棄し、自動コピーや自動削除を行わない。
- Android標準の `ContentResolver.loadThumbnail()` で、選択SAF tree内の現在画面付近の写真だけを読み取る。Gridは最大384 px、Viewerは1,600 / 3,072 pxの段階読込で、原寸画像をBitmapやByteArrayへdecodeしない。
- Gridサムネイルは24 MiB、Viewer previewは64 MiB上限の別々のメモリ専用LRUに保持する。合計上限は88 MiBで、フォルダ変更・再解析・memory pressure時に破棄し、SQLite、SharedPreferences、ディスク、sourceフォルダには保存しない。
- Storage Access Frameworkの `ACTION_OPEN_DOCUMENT_TREE` で、ユーザーが明示的に選択したローカルフォルダを対象にする。
- 選択フォルダと配下の画像だけを再帰的に発見する。
- 解析用sourceとは別に、ユーザーが明示選択したローカルdestinationを作業用フォルダとして保存する。sourceはREADのみ、destinationだけがREAD/WRITEの永続SAF grantを持つ。
- 十分な根拠で `MOTION` と確定し、かつユーザーが明示選択したMotion Photoだけを、ファイル全体のbyte sequenceを変えずにdestinationへ抽出コピーする。`UNKNOWN` は選択されていてもMotion抽出Copy Planへ入れない。
- 圧縮候補、手動整理、重複候補詳細では、ユーザーが明示選択した現在表示中の写真だけを同じ安全なコピー基盤でdestinationへコピーする。アプリ自身は圧縮・再エンコードしない。
- コピー操作時にselectionと表示中IDの積集合から不変Copy Planを作り、以後の選択状態から切り離して既存のcopy pipelineへ渡す。コピー準備開始から完了・キャンセルまではselection、destination、filter、sort、source、再解析、削除開始をロックする。
- コピー前に対象件数・合計容量・コピー先を確認し、コピー中は進捗、成功・失敗・スキップ件数とキャンセル操作を表示する。
- destinationの同名既存ファイルを上書きせず、`name_1.ext`、`name_2.ext` のような未使用名を作成する。
- コピー前後にsourceのdocument ID、URI、表示名、MIME、サイズ、更新日時を再照合し、destinationのサイズとSHA-256がsource streamと一致した場合だけ成功とする。
- 選択トレイの「検証して移動」はdirect filesystem moveではなく、固定した不変Move Planを `現在分類の再評価 → COPY → size/SHA-256 VERIFY → source SHA-256再照合 → MediaStore row解決 → アプリ内確認 → MediaStore.createDeleteRequest → Android OS確認` の順に実行する。全条件を満たした原本だけを削除候補にし、失敗・未解決分はコピー済みでも原本へ残す。
- 移動用コピー中にキャンセルした場合は原本削除へ進まない。OS削除確認をキャンセルした場合は、検証済みコピーと原本の両方を残して結果画面に明示する。移動計画やOS要求はprocess recreation後に自動再送しない。
- ファイル名、サイズ、MIMEタイプ、更新日時を取得する。
- EXIFから解像度、Make、Model、撮影日時を取得する。
- EXIF SoftwareとMotion Photoの判定理由を取得し、必要最小限のメタデータとして保存する。
- 実行端末の `Build.MANUFACTURER` / `Build.MODEL` とEXIFを正規化比較し、「現在端末」「現在端末以外」「UNKNOWN」に分類する。
- 現在端末以外または端末情報不明の大容量画像を、指定サイズ以上・サイズ降順の「圧縮候補」として表示する。
- Android Motion Photo Format 1.0のnamespace、Camera属性、Container項目、MIME、Length、順序、個数とファイルbox構造を確認し、さらにbounded ISOBMFF parserで `moov/trak/mdia/hdlr(vide)` を確認して `MOTION` / `NOT_MOTION` / `UNKNOWN` に分類する。
- Motion Photo、通常写真、判定不能の各件数、Motion Photoファイル総容量、静止画部分とMotion部分の推定容量を表示する。
- 概要・一覧・FilterChip・Viewerの通常表示では3値を「Motion Photo」「通常写真」「判定不能」と表し、技術診断ではenum値とreasonも確認できる。
- Motion検出を「Standard / Google Motion Photo detector」と「Samsung / Galaxy detector」に分離し、内部結果を `POSITIVE / NEGATIVE / INDETERMINATE / NOT_APPLICABLE` として統合する。Samsung側は端末名を根拠にせず、JPEG、SEFT/SEFH、唯一の`0x0A30`、payload境界、`ftyp`/`moov`/`mdat`、少なくとも1本の`vide` trackをすべて確認した場合だけproduction判定を`MOTION`へ昇格する。
- 正常なJPEGでMotion XMPなし、SEFTなし、EOI後の付加データなしまで確認できた場合は `NOT_MOTION` とする。XMPやSEFTが単に存在しないだけでは `UNKNOWN` にしない。破損・切断・parse error・scan未完了・未対応の曖昧構造・detector矛盾・read failureだけを `UNKNOWN` とする。
- JPEG末尾8 byteの `size + SEFT` footerから逆算した範囲だけをSamsung SEF候補として読み、`SEFH + version + entry count + 12 byte directory entries` と各data recordをlittle-endianで整合確認する。単なるmagic検索ではSEFT entryを確定しない。
- Samsung entryのうち `0x0BA1 PhotoEditor_Re_Edit_Data`、`0x0A30 MotionPhoto_Data`、`0x0A31 MotionPhoto_Version` を優先診断する。PhotoEditor payloadはraw表示せず、限定したMotion関連keyの有無だけを示す。
- `MotionPhoto_Data` は、既知の12 byte `mpv2`参照情報またはpayload自身に埋め込まれた動画候補として分ける。未確認のversionを参照形式と推測せず`UNKNOWN`にし、offset/sizeを検証した範囲だけを読み、ISOBMFFの`ftyp`/`moov`/`mdat`と`moov/trak/mdia/hdlr(vide)`をbox size・large size・境界・上限込みで確認する。0x0A31、0x0BA1、EXIF Make/Model、codec名は必須条件にしない。
- 写真ごとのMotion Photo診断画面で、Document URI、MIME、サイズ、EXIF、XMP取得元、関連namespace/property、Container項目、ISOBMFF確認状況、推定offset/長さ、判定理由を要約表示する。
- JPEGはSOI、APP0〜APP15、COM、DQT、DHT、SOF、SOS、entropy-coded data、EOIを構造的に区別し、marker offset/lengthと限定prefixだけを表示する。Exif APP1/TIFFの存在とExifInterface結果も分けて表示する。
- EOI後のbyte数・限定magic/signatureを診断し、`ftyp`がない付加データも「存在しない」とは扱わない。ただし付加データだけでMotion Photoと判定しない。任意の4 printable bytesを1 byteずつずらす旧`BOX_LIKE_*`表示は廃止し、`ftyp`はbox開始位置・size・file boundary・major brandまで整合する候補だけを表示する。
- 対象Document URIから変換できる同一MediaStore行の公開columnを個別に照会し、利用可能／null／拒否／未対応を表示する。API 36のOEM metadata用権限は追加せず、拒否された場合も診断結果として表示する。
- 選択tree内かつ診断対象と同じ親フォルダだけを上限付きで照会し、同一・類似basename、sidecar、hidden、video候補を診断証拠として表示する。関連ファイルだけではMotion Photoと判定しない。
- 診断テキストを明示操作でAndroidのクリップボードへコピーできる。ファイル名、Document URI、パス、vendor property値、生XMP、写真本体、画像データは含めず、Androidの機密クリップフラグを付ける。
- 類似ファイル名、同一サイズ、類似名と同一サイズの3種類を「重複候補」として表示し、一覧内のFilterChipでカテゴリを切り替える。
- サブ画面のTopAppBarには戻るボタンを置かず、Android標準Back／gestureだけで「技術診断→Viewer→元のGrid→概要→Activity終了」の階層を戻る。Viewerから戻ってもsort、filter、selectionと各Gridのscroll位置を保持する。
- 解析を手動更新・キャンセルし、進捗とスキップ件数を表示する。
- 必要最小限の解析メタデータをアプリ内部のSQLiteへ保存し、次回起動時は保存結果を表示する。
- Motion Photo一覧、圧縮候補一覧、重複候補グループ詳細で、ユーザーが写真を1件ずつ削除対象として選択する。
- 保存済みキャッシュ表示中は削除選択を無効にし、手動の「更新」で現在の写真を再解析した後だけ削除対象を選択できる。
- 削除開始時に選択対象を不変スナップショットとして固定し、ファイル名と相対パスを含む対象一覧をアプリ内で再確認する。
- 現在実体を準備時と要求直前の2回確認する。準備時に安全に解決できた項目だけを不変subsetとしてアプリ内確認へ表示し、その表示済みsubsetを要求直前に全件再検証できた場合だけ、Android OS標準の `MediaStore.createDeleteRequest()` 確認画面を表示する。未解決項目はOS要求へ含めず原本を残す。
- OS側でユーザーが許可した場合だけ、選択した写真を削除し、その後に選択フォルダを再解析する。

## 現在できないこと

- 写真の自動削除、条件一致による一括自動削除、バックグラウンド削除。
- 写真の上書き、direct filesystem move、リネーム、共有。
- source写真の自動変更・自動削除。destination既存ファイルの変更・削除・上書き。
- SAF Document URIをMediaStore URIへ安全に変換できない写真の削除。
- Motion Photoの静止画化。
- 画像の圧縮・変換。
- `UNKNOWN` を含む未確定Motion Photoの抽出コピー。
- ハッシュまたは画素内容による完全な重複判定。
- クラウド上のフォルダの解析。
- `UNKNOWN` のMotion PhotoをMotion Photoと断定すること。
- JPEG Extended XMPの分割データ結合、HEIC/AVIF内の別XMP item/boxの汎用探索。
- Galaxy S25 Ultra固有形式を実ファイルの診断根拠なしに推測してMOTIONと判定すること。
- Galaxy S25 Ultra実ファイルで、v2.2のstrict detectorが期待どおり`MOTION / SAMSUNG_SEFT_MOTION_VIDEO_CONFIRMED`になることの最終実機確認。
- HEIC/AVIFの`sefd` boxなど、terminal `SEFT` trailer以外のSamsung独自格納形式を確定診断すること。今回のSamsung parserは実機証拠が得られたJPEG末尾SEFTの診断を優先する。
- 原寸表示、pixel等倍、写真編集、Motion動画の抽出・保存・変換。
- Viewerからのswipe削除・swipeコピー・swipe選択。横swipeは前後写真への移動だけに使用する。

個別ファイルのEXIF/XMPが壊れている、読み取り権限がない、形式が未対応などの場合は、そのファイルを `UNKNOWN` またはスキップとして扱い、可能な限り残りの解析を続行します。

## ファイルアクセス範囲

- 端末全体のMediaStore走査は行わない。
- 初期状態はフォルダ未選択で、DCIMやPicturesを自動走査しない。
- 選択ツリーURIから `DocumentsContract.buildChildDocumentsUriUsingTree()` で到達できる子孫だけを解析する。
- 選択フォルダを変更すると、以前の解析キャッシュを破棄する。
- フォルダ選択直後だけ自動解析する。それ以外は「更新」を押した場合だけ再解析する。
- アプリ復帰、通知パネル表示、ホーム復帰、画面回転では全件再走査しない。
- 手動の写真診断時だけ、対象Document URI、そこから変換できる同一MediaStore URI、対象の親ディレクトリ内の子要素を照会する。MediaStore collection全件走査や選択tree外探索は行わない。
- コピー時もsourceは選択tree配下の各Document URIだけをREADで開く。destinationは別の `ACTION_OPEN_DOCUMENT_TREE` で選択したtree直下だけを一覧・新規作成・検証する。
- sourceとdestinationはexactなExternalStorageProvider authority・tree URI・document ID・volumeを確認し、同一volumeでは `DocumentsContract.isChildDocument()` を双方向に問い合わせる。双方がfalseでもそれだけで安全とはせず、segment-awareなexact document IDでも互いが祖先でないと証明できた場合だけDISJOINTとする。同一tree、source配下、destination配下、Provider error・判定不能はいずれもdestination一覧取得や新規作成より前にコピーを拒否する。

SQLiteキャッシュにはドキュメントURI、ファイル名、相対パス、サイズ、更新日時、MIMEタイプ、EXIF結果、Motion Photo判定などだけを保存します。写真本体やサムネイルは保存しません。表示用Bitmapはプロセス内の24 MiB + 64 MiBのbounded LRUだけに存在し、アプリ終了時には失われます。バックアップと端末間転送はManifestとXMLの両方で無効化しています。

## SAF grantと書き込み能力

解析フォルダ選択時は永続READ URI grantだけを要求します。sourceのWRITE URI grantは要求・保存しません。providerから要求していない一時WRITE flagが返っても、アプリ内のsource状態はREAD-onlyへ正規化します。旧バージョンで保存されていたsource WRITE grantが見つかった場合は、READ grantを維持したままWRITE grantだけを解放します。

コピー先は別のフォルダ選択操作でREAD/WRITEの永続SAF grantを取得します。このWRITE能力は `data/copy/PhotoCopyCoordinator.kt` に隔離し、選択destination直下の新規ファイル作成と、その新規ファイルへのraw byte出力にだけ使用します。通常解析は `openFileDescriptor(..., "r", ...)` とmetadata queryだけを使用し、destination grantや出力処理を参照しません。

コピーpipelineは、現在のsource実体を解析時snapshotと照合してから `DocumentsContract.createDocument()` で未使用名を1件ずつ新規作成し、256 KiBのbufferでsourceからdestinationへbyteをそのまま流します。Bitmap decode、JPEG生成、`Bitmap.compress`、EXIF/XMPの再構築や書換えは行いません。転送後にsourceを再照合し、destinationをREADで再度開いてサイズとSHA-256を検証します。1件の失敗で他の成功結果を曖昧にせず、対象・成功・失敗・スキップを別々に報告します。

キャンセル時は新しいコピーを開始せず、実行中streamもchunk境界で協調キャンセルします。正常完了済みコピーは残し、現在この実行が新規作成して追跡中の未完成destinationだけを `DocumentsContract.deleteDocument()` でcleanupします。既存destinationとsourceはcleanup対象になりません。provider拒否やプロセス強制終了でcleanupできなかったファイルは成功扱いせず、次回起動時に推測で自動削除もしません。

移動は上記コピーpipelineをそのまま再利用します。`data/move/PhotoMoveModels.kt` はselection generation、コピー時source SHA-256、destination SHA-256、削除snapshotを結び付けますが、ファイル変更APIを持ちません。Move開始前に対象内容を再解析し、特にMotion Moveは現在も`MOTION`である場合だけコピーします。コピー成功後とOS要求直前にsourceを再hashし、コピーreceiptと一致し、かつMediaStore rowを安全に解決できた項目だけを削除subsetへ入れます。OS確認を許可しない限りsourceは変化しません。

明示削除ではSAFの削除APIを使用しません。削除開始時に、選択中の写真、選択世代、トークンを不変スナップショットとして固定します。準備開始からOS確認結果が返るまで、Checkbox、選択解除、フォルダ変更、更新、削除対象に影響するフィルター、カード・グループ・診断への遷移、Android標準Backをロックします。アプリ内確認を取り消す場合は、画面上の「キャンセル」を明示的に押します。OS確認画面でのBackはOS側のキャンセル結果として処理します。

各Document URIについて、選択ツリー配下であること、document ID、URI、表示名、MIMEタイプ、サイズ、更新日時を現在のProviderへ照会します。tree-scoped URIは同一document IDのcanonical Document URIへ正規化して公式MediaStore変換を試し、変換できない場合だけ、候補volume内をrelative path・表示名・サイズ・MIME・更新秒・取得可能な解像度の複合条件で照会します。名前だけの検索や曖昧な複数rowは採用しません。MediaStore ID、volume、更新秒、解像度、generationを取得可能な範囲で固定し、アプリ内確認後に同じsubsetをもう一度全件確認します。

Deleteは方針Bです。準備時に`RESOLVED`となった項目だけでOS確認へ進み、`NOT_FOUND`、`AMBIGUOUS`、`PROVIDER_ERROR`、`STALE_METADATA`、`UNSUPPORTED_SOURCE`は件数と理由を表示して原本を残します。ただしアプリ内確認後の最終再検証では部分縮小せず、表示済みsubsetの1件でも変化した場合は要求全体を中止します。Moveでも同じresolverを使い、未解決項目は「コピー済み・原本保持」として扱います。

全件の再確認結果、固定済みURI集合、選択トークン、選択世代が一致した場合に限り `MediaStore.createDeleteRequest()` を1回呼び、Android OSの確認画面を必ず経由します。OS確認中のURI集合はメモリ上で保持し、Activity再生成で古い準備処理を自動再送しません。プロセスが失われた場合は削除トランザクション自体を復元せず、キャッシュ表示から再解析・再選択を要求します。

### 写真を変更し得るコードの境界

- `data/deletion/PhotoDeletionCoordinator.kt` だけがMediaStore削除確認APIへ到達できる。
- `data/copy/PhotoCopyCoordinator.kt` だけがdestinationの新規作成、書き込み、未完成ファイルcleanupへ到達できる。
- `MediaStore.getMediaUri()` は削除前照合と、診断対象1件の公開metadata照合に各1か所だけ存在する。
- `MediaStore.createDeleteRequest()` は上記ファイルに1か所だけ存在する。
- `DocumentsContract.createDocument()`、writable `ParcelFileDescriptor`、`AutoCloseOutputStream` はコピー専用ファイルに各1か所だけ存在する。
- `DocumentsContract.deleteDocument()` はコピー専用ファイルに1か所だけ存在し、同じcoordinatorがメモリ上で「今回新規作成中」と追跡しているdestination URIのcleanupだけに使用する。
- `data/deletion/PhotoDeletionTransaction.kt` は変更APIを持たず、削除対象の不変スナップショットと全件一致検証だけを担当する。
- `data/move/PhotoMoveModels.kt` はコピー成功集合と削除候補集合の一致だけを検証し、copy/delete APIを直接呼ばない。
- `ContentResolver.delete()`、`File.delete()`、`Files.delete()` は使用しない。rename、move、copyDocument、既存documentへのoutput streamも使用しない。
- 解析Repository、EXIF/XMP解析、重複判定、SQLiteキャッシュから削除コンポーネントを参照しない。

ビルド時検査は、`createDeleteRequest()` を削除専用ファイル1か所へ固定し、destinationのcreate/write/incomplete-delete APIもコピー専用ファイルの各1か所へ固定します。その他のMediaStore利用を削除前照合と読み取り専用診断ファイルへ限定し、共有・ネットワーク・broad storage・source変更APIを拒否します。

## データを外部送信しないこと

- `android.permission.INTERNET` を宣言しない。
- Analytics、Telemetry、広告SDK、クラッシュ送信、リモート設定を導入しない。
- 写真、URI、ファイル名、EXIF、XMP、解析結果を外部へ送信しない。
- 他アプリへの共有IntentやFileProviderを持たない。
- `ACTION_SEND` / `ACTION_SEND_MULTIPLE` を使用しない。
- ログへ写真名、URI、実パスを出力しない。

Motion Photo診断画面の「診断テキストをコピー」をユーザーが押した場合だけ、個別写真を識別するファイル名、Document URI、パス、関連ファイル名、raw XMP、raw SEF payloadを除いた要約メタデータをAndroidのクリップボードへ保存します。marker種別・offset・length・限定HEX、EOI後サイズ、Provider column名と状態、関連ファイルの分類、SEFT footer/directory、tag ID、payload offset/length、Motion関連keyの存在、動画範囲とbox確認結果だけを含めます。`ClipDescription.EXTRA_IS_SENSITIVE` を設定し、自動コピー、共有Intent、ネットワーク送信は行いません。

ビルド時に、マージ済みManifestの権限・exported component allow-listと、本番ソースの写真変更・共有・MediaStore全件走査・ネットワークAPI禁止を検査します。

## 大量ファイルへの対応

- SAFとEXIF/XMPのストレージI/OはIO dispatcherで実行する。
- 重複候補分類と大規模フィルタ・ソートはDefault dispatcherで実行する。
- Coroutine cancellationとSAFの `CancellationSignal` を伝播する。
- 更新scanではsource tree、document ID、URI、表示名、相対パス、MIME、サイズ、更新日時が前回snapshotと完全一致し、前回解析が正常完了している写真だけを再利用する。変更・追加・前回失敗分だけをdeep解析し、削除された写真は新snapshotから除外する。
- content解析workerは標準3、上限4のbounded concurrencyとし、進捗通知は25件単位へ抑える。キャンセル時は新しいsnapshotをcacheへ公開しない。SQLite schema version 4より前の判定cacheは再利用しない。
- コピーはIO dispatcherで逐次stream処理し、写真本体を全件メモリへ保持しない。結果理由は最大100件、destination既存名の安全確認は最大200,000行に制限する。
- SQLite読込・保存では256件ごととtransaction commit直前にキャンセルを確認し、キャンセルされた保存transactionをrollbackする。
- Motion Photo診断はJPEG全体最大128 MiB、APP signature調査は1 segment最大約64 KiB・合計2 MiB、marker記録256件、EOI後と末尾は各最大64 MiBに制限する。marker、連続`0xFF`、entropy、signature、`ftyp`候補の内側ループでもキャンセルを確認する。
- サムネイルはCompose `LazyVerticalGrid`で可視セルと標準の少量prefetchだけが要求する。セルが画面外になる、画面遷移、filter変更、folder変更、再解析ではcompositionに結び付いたCoroutineをキャンセルし、Android `CancellationSignal`へ伝播する。
- サムネイルI/OはIO dispatcherで実行し、Provider metadataを現在snapshotと照合してから `loadThumbnail()` を呼ぶ。1枚のmissing、stale、access denied、unsupported、Provider errorはplaceholderにし、Grid全体を失敗させない。
- Viewerは固定済みのメタデータ参照リストと現在pageだけを保持し、現在pageの前後1枚だけをCompose Pagerの追加表示対象にする。1,600 px previewと拡大時3,072 px previewを合計64 MiBのViewer LRUで段階表示し、pageがcompositionから外れた場合は読取Jobと`CancellationSignal`をキャンセルする。
- Motion再生はViewerごとにMediaPlayerを最大1個だけ保持し、再生完了、停止、別写真へのswipe、Viewer close、source変更、Activityの `ON_STOP`、Surface破棄、再生errorでstop/releaseする。codec・seek・Provider・identity・構造確認に失敗した場合は静止画へ戻し、sourceへfallback書込みしない。
- 選択状態はViewModelのdocument IDをkeyとする`LinkedHashMap`とID `Set`で管理し、合計容量を選択・解除時に増減する。上限は10,000件で、削除1回の安全上限2,000件とは分離する。現在表示中との突合はhash setで行い、毎recompositionのO(n²)探索を避ける。
- filterはO(n)、stable sortはO(n log n)でIOを行わず、`Dispatchers.Default`で処理する。10,000件の複合filter・sort、10,000件の選択、1,000 pageの高速なViewer位置更新をsynthetic metadataでテストする。
- Samsung SEFT診断はdirectory最大1 MiB、entry最大4,096件、表示entry最大128件、entry名最大256 byte、PhotoEditor inspection最大64 KiB、ISOBMFF box最大2,048件、nest 8階層、track 64本に制限する。footer、directory entry、payload probe、動画boxの各段階でキャンセルを確認し、`mdat`動画本体を読み込まない。
- 関連ファイル診断は対象の親フォルダ最大10,000行、表示24件に制限する。診断画面を閉じるか別写真を開くと進行中Jobを破棄し、診断結果は永続キャッシュへ保存しない。
- 画面は「概要 → サムネイルGrid／重複グループ一覧 → 横swipe Viewer → 技術診断」の段階構造とし、写真は `LazyVerticalGrid`、重複グループは少数preview付き `LazyColumn` で表示する。
- 巨大な重複候補グループは最初の200件だけを表示し、ユーザー操作で200件ずつ追加する。
- 10,000件の巨大グループ、50,000件のキャッシュ読込、100,000件の重複分類を対象にしたJVMテストを含む。
- 100,000件時に不要だったサイズ判定用の全件中間リストを作らず、巨大グループはin-placeで並べ替える。

現状は `AnalysisSnapshot` が全写真メタデータと重複グループの参照をメモリに保持し、filter・sort結果とViewer sessionも写真オブジェクトへの参照リストを作ります。今回の対策ではBitmapや写真byteを全件保持せず、選択を最大10,000件、削除要求を最大2,000件、Viewer previewを現在と近隣pageに限定しました。将来、実測で100,000件規模の常用が必要になった場合は、SQLiteを単一のsource of truthとしてPaging 3でページ読込し、重複グループも集約テーブルから段階取得する設計へ移行します。

## 今後予定している機能

1. Galaxy S25 Ultra実ファイルでv2.2のSamsung判定・READ-only再生結果を再確認し、未観測variantは推測せずfixtureを追加する。
2. Motion Photoの静止画化や画像圧縮を行う場合も、原本ではなくユーザーが選択した作業用コピーを対象にする。
3. 実機計測をもとに、必要ならViewer用preview cacheと大規模メタデータPagingを調整する。

## Release成果物

- 現在のアプリ版は `versionName 2.2.1` / `versionCode 14`。
- releaseビルドにはGit commit SHAを `BuildConfig.GIT_COMMIT_SHA` とリソースへ記録する。
- releaseはAndroid debug鍵を使用せず、`$GRADLE_USER_HOME/galaxy-photo-inspector-signing.properties` が参照する専用鍵で署名する。
- 署名設定が存在しない環境では `assembleRelease` を失敗させ、unsigned APKを最終成果物にしない。
- release署名鍵を失うと同一アプリへの更新インストールができないため、鍵と署名設定はソースとは別に安全に保管する。

## 実機で確認すべき項目

- Galaxy S25 Ultraの標準カメラで撮影しSamsung Galleryで再生できる既知のJPEG Motion Photoが、`MOTION / SAMSUNG_SEFT_MOTION_VIDEO_CONFIRMED`になること。HEIC/AVIFや別SEF variantは証拠が揃わなければ`UNKNOWN`のままでよい。
- 「診断情報を見る」で`SEFT present`、`SEFH present`、footer/directory offset、entry count、0x0A30、MotionPhoto_Data offset/length、ftyp/moov/mdat、`video track confirmed: true`、Samsung resultを確認する。0x0A31/0x0BA1がなくても上記構造が揃えばMOTIONになること。
- Motion Photoが0件のままでも、UNKNOWN件数と理由分類が表示され、根拠が未確認の写真を誤ってMOTIONにしないこと。
- Motion Photoではない写真、編集後に動画部分が失われた写真、壊れた写真が誤って `MOTION` にならないこと。
- 正常な通常JPEG（XMPなし・SEFTなし・EOI後データなし）が `NOT_MOTION` になり、`UNKNOWN` は破損・未完了・曖昧構造など本当に判定不能な少数へ限定されること。
- S25 Ultraで撮影した写真のEXIF Make/Modelが「現在の端末」と判定されること。
- デジタルカメラ、旧スマホ、SNS・PC経由の画像が適切に「現在端末以外」または `UNKNOWN` になること。
- 数千〜数万件の実フォルダで、進捗、キャンセル、アプリ復帰、画面回転が正常に動作すること。
- 初回約300枚と更新scanの所要時間を計測し、変更なしの更新ではdeep解析件数が0に近く、変更・追加分だけ増えること。
- Motion、圧縮候補、重複候補、手動整理の各Gridでサムネイルが表示され、高速スクロール中もUI停止や大量の遅延読み込みが続かないこと。
- Gridの任意位置からViewerを開き、表示中のfilter・sortと同じ順序・同じ開始位置で前後へ横swipeできること。200 MP写真も原寸decodeせず、preview品質と高速swipe時の操作感が十分であること。
- Viewerで1〜5倍のpinch zoom、pan、double tap拡大／解除が動き、fit時は左右Pager、拡大時はpanが優先されること。拡大時の3,072 px preview品質を確認すること。
- 確定 `MOTION` だけに再生ボタンが出て、埋め込み動画が同じViewer領域で再生され、終了・停止・swipe・Back・画面OFF／アプリ離脱で静止画へ戻ること。`UNKNOWN` には再生ボタンを出さないこと。
- Viewerで選択・解除した状態がGridへ反映され、Android標準Backで元のscroll位置・sort・filter・selectionへ戻ること。画像部分のtapや上下swipeだけで選択・コピー・削除が始まらないこと。
- filter変更後も非表示写真の選択は保持される一方、選択トレイに全選択数と現在表示中の選択数が区別され、コピー確認へは現在表示中の選択写真だけが入ること。
- 圧縮候補100枚から3枚だけを選び、確認画面・実際のdestinationとも3枚だけになること。コピー中は選択・destination・sort・filter・source・更新・削除開始がロックされること。
- 壊れた画像、未対応形式、消失・更新されたdocumentがplaceholderになり、他のサムネイル表示を妨げないこと。
- フォルダの一部が読み取れない場合でも、残りの写真の解析が続くこと。
- 選択フォルダ外を参照しないこと。
- 端末再起動後もSAF永続権限と解析キャッシュを利用できること。
- Samsung独自の端末移行機能でも解析キャッシュが転送されないこと。
- 削除対象を複数選択すると、アプリ内画面に選択数・削除可能数・削除不能数が表示されること。
- アプリ内確認後にAndroid OS標準の削除確認画面が必ず表示され、OS側でキャンセルすると写真が残ること。
- OS側で許可した場合、チェックした写真だけが削除され、未選択写真は変更されず、解析結果が更新されること。
- MediaStore URIへ変換できないDocument URIが「安全なOS確認付き削除を利用できない」ものとして拒否されること。
- アプリ再起動直後の保存済み結果では削除選択が無効で、「更新」後だけ選択できること。
- 選択後、最初の解決前に写真を別アプリで変更・削除した項目は未解決としてOS要求から除外されること。アプリ内確認後に表示済みsubsetの1件でも変化した場合は要求全体が中止され、再解析を求められること。
- 削除準備中からOS結果が返るまで、選択・フォルダ・更新・関連フィルターを変更できないこと。
- サブ画面のHeaderに戻るボタンがなく、システムBack／gestureが「重複Viewer→重複詳細→重複一覧→概要」「Motion診断→Viewer→Motion一覧→概要」と戻り、概要からだけActivityを終了すること。
- 削除transaction中は、システムBack/横スワイプ、カード、グループ、さらに表示、診断、診断コピーが無効であること。
- アプリ内削除確認にファイル名と相対パスの一覧が表示され、OS確認へ渡る対象と一致すること。
- 通常の削除操作では上書き・移動・リネーム・コピー・共有・外部送信が発生しないこと。
- sourceとdestinationを別フォルダとして選び、同一tree、source配下、sourceの祖先をdestinationにした場合はProvider-backed判定でコピー選択が拒否されること。sibling folderは選択でき、Providerが親子照会を拒否した場合は安全側でコピー不可になること。
- Motion一覧では `MOTION` だけがコピー確認へ入り、`UNKNOWN` / `NOT_MOTION` が対象件数に含まれないこと。
- Samsung Galleryで再生できる確定Motion Photoをコピーし、コピー側でもMotion Photoとして認識・再生できること。これは実ファイルなしでは自動確認できない。
- destinationに同名ファイルがある場合、既存ファイルが変化せず `_1` 等の別名が作られること。
- コピー結果の成功件数が、サイズとSHA-256を検証できたファイルだけを数えること。コピー中のsource変更、アクセス拒否、容量不足では失敗／スキップとして表示されること。
- コピーをキャンセルした場合、完了済みコピーは残り、原本と既存destinationは変化せず、処理中の未完成ファイルが可能な範囲でcleanupされること。
- コピー中の画面回転では同じViewModelの処理・進捗が継続し、プロセス再生成後は古いCopy Planが自動再送されないこと。
- 選択トレイで3枚を「検証して移動」し、3枚のコピー検証成功時だけ3枚がOS削除確認へ出ること。部分失敗時は成功分だけが削除候補になり、失敗分の原本は残ること。
- Moveのコピー完了後にsource内容だけを同じサイズ・更新日時の別内容へ置換した場合、source SHA-256不一致でその原本がOS削除確認へ入らないこと。
- Delete / Moveで、canonical Document URI経由の直接解決件数、複合条件による解決件数、未解決理由がアプリ内確認または結果表示で確認できること。
- 移動用コピー中のキャンセルでは原本削除確認へ進まないこと。OS削除確認のキャンセルではdestinationの検証済みコピーとsource原本が両方残り、その状態が結果画面に明示されること。
- Motion一覧の移動対象は確定 `MOTION` だけで、`UNKNOWN` / `NOT_MOTION` やfilterで非表示の選択写真がMove Planへ混入しないこと。

## 技術構成

- Kotlin
- Jetpack Compose / Material 3
- AndroidX ExifInterface
- Storage Access Framework / DocumentsContract
- ContentResolver.loadThumbnail / bounded memory-only LRU
- SQLiteOpenHelper
- Gradle Kotlin DSL

`MainActivity` は依存関係の組み立てとCompose UIのホストに限定し、SAF走査、内容解析、重複分類、キャッシュはそれぞれ独立した境界に分離しています。
