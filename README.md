# Galaxy Photo Inspector

Samsung Galaxy内でユーザーが選択したフォルダの写真メタデータを読み取り、写真整理の判断材料を端末内だけで可視化するAndroidアプリです。

## 対応方針

- 検証端末はGalaxy S25 Ultraとする。
- `minSdk`はAPI 36とし、過去のGalaxyとの互換性は要件に含めない。
- Galaxy S26以降でも動作できるよう、端末名・モデル番号・製品コードによる分岐を禁止する。
- Android APIレベル、利用可能なメタデータ、MIMEタイプ、EXIF/XMP、ファイルコンテナの内容から機能を判定する。
- 未知の写真形式やメタデータはクラッシュの原因にせず、「未対応」または「判定不能」として扱う。

## プライバシー方針

- アプリは完全ローカルで動作し、ネットワーク接続機能を持たない。
- `android.permission.INTERNET` を最終Manifestに含めない。
- ビルド時にマージ後のManifestを検査し、通信関連権限があれば失敗させる。
- 広告、解析、クラッシュ送信、テレメトリー、リモート設定を導入しない。
- クラウドバックアップ、端末間転送、クロスプラットフォーム転送を利用しない。
- 元の写真をアプリ専用領域へ複製しない。
- 再生成可能な解析結果は、バックアップ対象外のローカルキャッシュとして扱う。

### バックアップと転送

- Manifestでは `allowBackup=false` を明示し、cloud backup、Android端末間転送、旧形式のfull backupについて全アプリデータ領域を除外する。
- API 36.1以降のcross-platform transferはopt-in機能のため、`cross-platform-transfer` を宣言しない。対応するiOSアプリがないので、架空のbundle IDやteam IDも設定しない。
- 将来、再生成可能な解析キャッシュを追加する場合は `noBackupFilesDir` または `cacheDir` だけに保存する。写真本体はアプリ内部へ保存しない。
- Android公式仕様上、一部メーカーの端末間移行は `allowBackup=false` だけでは停止できない場合がある。このためXMLでも全領域を除外するが、Samsung独自移行機能の最終挙動は実機確認事項とする。

## 開発方針

- `MainActivity`はCompose UIのホストに限定し、写真取得・解析処理を直接実装しない。
- Storage Access Framework、EXIF、Motion Photoの解析はそれぞれ独立した境界を持たせる。
- Samsung固有データを扱う場合も、メーカー名や端末名ではなく実データの形式を検出する。
- 依存ライブラリ追加時は、通信機能とManifestへ追加される権限を確認する。

## 現在の実装

- `ACTION_OPEN_DOCUMENT_TREE` でユーザーが明示的に選んだローカルフォルダの読み取り権限だけを永続化する。
- 初期状態ではフォルダ未選択とし、選択したフォルダと配下以外は走査しない。
- `DocumentsContract` からファイル名、MIMEタイプ、サイズ、更新日時だけをバックグラウンドで読み取る。
- ファイル名の類似、サイズの完全一致、および両方が一致する高確率の3カテゴリで「重複候補」を表示する。
- 写真本体のハッシュ計算、画像解析、変更、削除は行わない。

EXIF詳細解析、Motion Photo解析、追加の集計・可視化、写真詳細画面は未実装です。

## ビルド種別

- `debug` は開発・テスト用で、debuggableかつローカルのAndroid debug鍵で署名される。
- `release` はGalaxyへ入れる最終候補で、debuggableではない。署名情報はリポジトリに置かないため、署名環境を別途用意しない限り `app-release-unsigned.apk` が生成される。
