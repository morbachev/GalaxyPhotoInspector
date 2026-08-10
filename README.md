# Galaxy Photo Inspector

Samsung Galaxy内の写真をMediaStore、EXIF、Motion Photoメタデータから読み取り、写真整理の判断材料を端末内だけで可視化するAndroidアプリです。

## 対応方針

- 検証端末はGalaxy S25 Ultraとする。
- `minSdk`はAPI 36とし、過去のGalaxyとの互換性は要件に含めない。
- Galaxy S26以降でも動作できるよう、端末名・モデル番号・製品コードによる分岐を禁止する。
- Android APIレベル、利用可能なMediaStore列、MIMEタイプ、EXIF/XMP、ファイルコンテナの内容から機能を判定する。
- 未知の写真形式やメタデータはクラッシュの原因にせず、「未対応」または「判定不能」として扱う。

## プライバシー方針

- アプリは完全ローカルで動作し、ネットワーク接続機能を持たない。
- `android.permission.INTERNET` を最終Manifestに含めない。
- ビルド時にマージ後のManifestを検査し、通信関連権限があれば失敗させる。
- 広告、解析、クラッシュ送信、テレメトリー、リモート設定を導入しない。
- クラウドバックアップ、端末間転送、クロスプラットフォーム転送を利用しない。
- 元の写真をアプリ専用領域へ複製しない。
- 再生成可能な解析結果やサムネイルは、バックアップ対象外のローカルキャッシュとして扱う。

### バックアップと転送

- Manifestでは `allowBackup=false` を明示し、cloud backup、Android端末間転送、旧形式のfull backupについて全アプリデータ領域を除外する。
- API 36.1以降のcross-platform transferはopt-in機能のため、`cross-platform-transfer` を宣言しない。対応するiOSアプリがないので、架空のbundle IDやteam IDも設定しない。
- 将来、再生成可能な解析キャッシュを追加する場合は `noBackupFilesDir` または `cacheDir` だけに保存する。写真本体はアプリ内部へ保存しない。
- Android公式仕様上、一部メーカーの端末間移行は `allowBackup=false` だけでは停止できない場合がある。このためXMLでも全領域を除外するが、Samsung独自移行機能の最終挙動は実機確認事項とする。

## 開発方針

- `MainActivity`はCompose UIのホストに限定し、写真取得・解析処理を直接実装しない。
- MediaStore、EXIF、Motion Photoの解析はそれぞれ独立した境界を持たせる。
- Samsung固有データを扱う場合も、メーカー名や端末名ではなく実データの形式を検出する。
- 依存ライブラリ追加時は、通信機能とManifestへ追加される権限を確認する。

## 現在の実装

- 写真アクセスの全許可・一部許可・拒否を判定する。
- MediaStoreから写真のURI、名前、MIMEタイプ、サイズ、解像度、日時、相対パスを読み取る。
- アクセス可能な写真をComposeのサムネイルグリッドに表示する。
- バックグラウンドで一覧とサムネイルを読み込み、権限変更や読み込み失敗を画面状態として扱う。

EXIF詳細解析、Motion Photo解析、集計・可視化、写真詳細画面は未実装です。

## ビルド種別

- `debug` は開発・テスト用で、debuggableかつローカルのAndroid debug鍵で署名される。
- `release` はGalaxyへ入れる最終候補で、debuggableではない。署名情報はリポジトリに置かないため、署名環境を別途用意しない限り `app-release-unsigned.apk` が生成される。
