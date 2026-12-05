<div align="center">
  <img src="app/src/main/ic_launcher-playstore.png" alt="Galaxy Photo Inspector" width="120" />
  <h1>Galaxy Photo Inspector</h1>
  <p>Galaxyの写真を、もっと自分らしく整理する。</p>
  <p>
    <img alt="Version 2.2.1" src="https://img.shields.io/badge/version-2.2.1-2563eb" />
    <img alt="Android 16+" src="https://img.shields.io/badge/Android-16%2B-34a853?logo=android&logoColor=white" />
    <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-Compose-7f52ff?logo=kotlin&logoColor=white" />
    <img alt="Offline" src="https://img.shields.io/badge/動作-完全オフライン-475569" />
    <img alt="Development ended" src="https://img.shields.io/badge/開発-終了-6b7280" />
  </p>
  <a href="https://github.com/morbachev/GalaxyPhotoInspector/releases/download/v2.2.1/GalaxyPhotoInspector-v2.2.1.apk"><img alt="APKをダウンロード" src="https://img.shields.io/badge/APKをダウンロード-v2.2.1-2563eb?style=for-the-badge&logo=android&logoColor=white" /></a>
  <p><a href="https://github.com/morbachev/GalaxyPhotoInspector/releases/tag/v2.2.1">リリース情報</a> · <a href="#主な機能">主な機能</a> · <a href="#動作環境">動作環境</a></p>
</div>

---

## 概要

Galaxy Photo Inspector は、スマートフォンに保存された写真を分析し、整理するための Android アプリです。Galaxy S25 Ultra を主な検証端末として開発しました。

Motion Photo の判定、重複候補の検出、撮影元や容量による分類をひとつのアプリで行えます。写真の閲覧から選択、コピー、移動、削除まで、端末内で完結します。

## 主な機能

| 機能 | 内容 |
| :--- | :--- |
| Motion Photo | Google・Samsung の形式を構造から判定し、確定した Motion Photo を再生 |
| 重複候補 | 類似ファイル名・同一サイズから整理候補を抽出 |
| 圧縮候補 | 撮影元やファイルサイズから大容量写真を抽出 |
| 写真情報 | EXIF、撮影日時、解像度、容量、撮影機種などを表示 |
| ギャラリー | サムネイル一覧、絞り込み、並べ替え、全画面表示、拡大・スワイプ |
| コピー・移動 | 選択した写真を別フォルダへコピーし、サイズと SHA-256 で検証 |
| 写真の削除 | 明示的に選択した写真を Android 標準の確認画面を通して削除 |
| 技術診断 | Motion Photo のメタデータやファイル構造を詳しく表示 |
| 外観 | Material 3、ダークモード、Dynamic Color に対応 |

画像の圧縮・変換、画素による完全な重複判定には対応していません。形式や状態によっては Motion Photo を判定できない場合があります。

## プライバシー

- インターネット権限を要求せず、写真の解析を端末内で実行します。
- 広告、アクセス解析、テレメトリを搭載していません。
- 利用者が選択したローカルフォルダのみを解析対象にします。
- 解析用フォルダは読み取り専用で扱い、コピー・移動・削除は利用者の操作に基づいて行います。
- 写真本体やサムネイルを永続キャッシュに保存しません。

## 動作環境

| 項目 | 内容 |
| :--- | :--- |
| 対応 OS | Android 16（API 36）以上 |
| 主な検証端末 | Samsung Galaxy S25 Ultra |
| バージョン | 2.2.1（versionCode 14） |
| 配布形式 | 署名済み APK |
| 通信 | オフライン |

他の Android 端末での動作は保証していません。Galaxy S25 Ultra での厳密な Motion Photo 判定の最終実機確認など、一部検証は未完了です。

## ダウンロード・インストール

1. [GalaxyPhotoInspector-v2.2.1.apk](https://github.com/morbachev/GalaxyPhotoInspector/releases/download/v2.2.1/GalaxyPhotoInspector-v2.2.1.apk) を Android 端末にダウンロードします。
2. ダウンロードした APK を開き、必要に応じて使用するアプリからのインストールを許可します。
3. インストール完了後に Galaxy Photo Inspector を起動します。
4. 解析対象のフォルダを選択します。

APK の詳細と SHA-256 は [Releases](https://github.com/morbachev/GalaxyPhotoInspector/releases/tag/v2.2.1) を参照してください。Google Play での配布は行っていません。

## 技術構成

- Kotlin / Jetpack Compose / Material 3
- AndroidX ExifInterface
- Storage Access Framework / DocumentsContract
- SQLite / Coroutine
- Gradle Kotlin DSL

詳細な設計、判定ロジック、ファイルアクセス方針、実機確認項目は、[開発当時の技術仕様書](https://github.com/morbachev/GalaxyPhotoInspector/blob/e53266ec33b5c626e8b0e6c005bdaf1ea7ebbf7a/README.md) に保存しています。

## 開発状況

本プロジェクトは個人開発の成果として公開しています。開発は終了しており、今後の機能追加・不具合修正・OS への追従は予定していません。

配布 APK は 2026 年 8 月に作成した既存のリリースビルドです。ビルドに記録されたコミットは [`e53266e`](https://github.com/morbachev/GalaxyPhotoInspector/commit/e53266ec33b5c626e8b0e6c005bdaf1ea7ebbf7a) であり、公開時の README・アイコン等の変更後に再ビルドしたものではありません。

---

<div align="center">
  <sub>Galaxy Photo Inspector · Personal Android Project · 2026</sub>
</div>
