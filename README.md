# Kumo Browser

Android 用の軽量ブラウザです。Android System WebView（オープンソースの Chromium エンジン）上に構築しています。

## 主な機能

### 🎬 ピクチャーインピクチャー (PiP)
- 動画再生中にホームボタンを押すと自動で小窓再生（設定でオフ可）
- メニュー →「ピクチャーインピクチャー」で手動でも切り替え可能
- 小窓には 前へ / 再生・一時停止 / 次へ ボタン付き
- ページ内の動画だけを小窓いっぱいに表示（iframe 埋め込み動画にも対応）

### 🎧 バックグラウンド再生
- アプリを閉じても、画面を消しても YouTube などの動画・音楽が止まりません
  （ページの Page Visibility API を偽装し、勝手に一時停止されないようにしています）
- 通知・ロック画面・Bluetooth ヘッドセットから操作できるメディアコントロール
- サイトが `navigator.mediaSession` を使っていれば、曲名・アーティスト・ジャケット画像を表示し、次の曲／前の曲に対応

### 📲 どんなサイトでもアプリとしてインストール
- メニュー →「アプリとしてインストール」で、**PWA 非対応のサイトでも**ホーム画面にアプリとして追加できます
- アイコンは manifest → apple-touch-icon → favicon の順で自動取得し、無ければ頭文字アイコンを生成
- インストールしたアプリは
  - アドレスバー無しの全画面で起動
  - 最近のアプリ画面で個別のタスクとして表示（アプリ名・アイコン付き）
  - サイトの theme-color をステータスバーに反映
  - サイト外のページに移動すると、閉じるボタン付きの細いバーを表示
  - PiP・バックグラウンド再生にも対応
- オプション: ナビゲーションバー表示 / トップページから起動 / PC版サイトで開く
- 管理: メニュー →「インストール済みのWebアプリ」

### 🛡️ 広告ブロック（YouTube / YouTube Music 対応）
- **YouTube / YouTube Music**: プレーヤーに届く広告データを削除するので、広告がそもそも再生されません。
  すり抜けた広告は自動でミュートし、早送りして「スキップ」を押します。Premium 勧誘ポップアップやフィード内の広告も非表示にします。
- **一般サイト**: 広告・トラッカーのドメインをネットワークレベルでブロックし、広告枠を非表示にします
- フィルターリストは内蔵リスト + ダウンロード型（Peter Lowe / StevenBlack / AdAway から選択、週1回自動更新）
- メニューの「広告ブロック」で、サイトごとにオン・オフを切り替えられます（ブロックした件数も表示）
- 設定 → 広告ブロック で全体のオン・オフ、リストの選択や更新

### その他
タブ（終了時に復元）、PC 版サイト表示、ページ内検索、ダウンロード、ファイルのアップロード、全画面動画、
検索エンジンの選択（Google / DuckDuckGo / Bing / Yahoo! JAPAN / Brave）、既定のブラウザに設定、共有メニューから開く、ダークモード

## インストール

`dist/KumoBrowser-2.0.0.apk` を端末にコピーして開いてください（「提供元不明のアプリ」の許可が必要です）。
対応: Android 8.0 以上

## ビルド

```sh
# Android SDK のパスを local.properties に書く
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

自分の署名鍵を使う場合はプロジェクト直下に `keystore.properties` を作成します（git には含めません）:

```properties
storeFile=release.jks
storePassword=****
keyAlias=kumo
keyPassword=****
```

無い場合はビルドした環境の debug 鍵で署名されます。署名鍵が違う APK は上書きインストールできないので、
継続して使う場合は自分の鍵を作っておくことをおすすめします。

## 構成

| ファイル | 役割 |
|---|---|
| `MainActivity.kt` | ブラウザ本体（タブ、アドレスバー、メニュー） |
| `WebAppActivity.kt` | インストールしたサイトを単独アプリとして実行 |
| `WebAppInstaller.kt` / `WebAppStore.kt` | サイト情報・アイコンの取得、ホーム画面へのショートカット追加 |
| `BaseWebActivity.kt` | PiP、全画面動画、バックグラウンド再生、ダウンロード（両 Activity で共通） |
| `MediaPlaybackService.kt` | フォアグラウンドサービス + MediaSession（通知・ロック画面の操作） |
| `MediaHub.kt` | 再生中のページ（フレーム）とネイティブ側の橋渡し |
| `AdBlocker.kt` / `assets/adblock.js` | 広告ブロック（ドメインのブロック、YouTube 広告の除去・スキップ、広告枠の非表示） |
| `assets/media_bridge.js` | 全フレームに注入するスクリプト（可視状態の偽装、再生状態の通知、PiP 用レイアウト） |
