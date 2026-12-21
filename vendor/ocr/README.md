# レシート読み取り用のファイル

端末内でレシートの文字を読み取るためのファイルです。写真はこの端末の中だけで処理し、保存や送信はしません。
「レシートを撮って記録」を初めて使うときにだけ読み込みます。

| ファイル | 内容 | ライセンス |
|---|---|---|
| tesseract.min.js, worker.min.js | tesseract.js 5.1.1 | Apache-2.0（LICENSE-tesseract.js.md） |
| tesseract-core-simd-lstm.wasm.js, tesseract-core-lstm.wasm.js | tesseract.js-core 5.1.1（端末に合わせてどちらか一方を使用） | Apache-2.0（LICENSE-tesseract.js-core.txt） |
| jpn.traineddata.gz | Tesseract 日本語データ（tessdata_best の整数版, @tesseract.js-data/jpn 4.0.0_best_int） | Apache-2.0 |

同梱ライブラリが含むほかのライセンス表記は THIRD-PARTY-NOTICES.txt にあります。
