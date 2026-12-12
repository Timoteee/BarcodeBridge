<img src="docs/assets/barcode-bridge.svg" alt="Barcode Bridge logo" width="76">

# Barcode Bridge

**Use your Android camera as a barcode scanner for desktop Excel.** Preview the workbook on your phone, choose the exact worksheet cell, and scan. No account, cloud upload, Excel add-in, or clipboard relay.

[Download the latest release](../../releases/latest) · [Quick start](docs/START-HERE.txt) · [Build from source](CONTRIBUTING.md)

| Scan one | Scan a batch |
| --- | --- |
| Pick a cell in the worksheet preview, then scan a barcode. | Capture several barcodes in one frame. Assign cells only to the codes you want, then tap **Done**. Unselected codes are skipped. |

See [Inventory workflow and test checklist](docs/INVENTORY-WORKFLOW.md) for the 1.5 preview. The UI illustrations below show version 1.4.

## Interface previews

Illustrations with fictional data, not captures from a physical device.

| Android worksheet | Choose a barcode |
| --- | --- |
| <img src="docs/assets/worksheet.png" width="310" alt="Worksheet preview with selected cell and Clear cell action"> | <img src="docs/assets/picker.png" width="310" alt="Frozen scan with numbered barcode highlights"> |

[Windows pairing preview](docs/assets/windows.png)

## Try it

1. On your **Windows PC**, extract the Windows ZIP, open `BarcodeBridge.exe`, and choose a local workbook. Start with a copy.
2. On **Android**, install the APK. Put both devices on the same trusted local network.
3. Tap **Scan pairing QR** and point your phone at the QR on your PC. Choose a worksheet and go to a cell, or tap **Scan multiple barcodes**.

Requires Android 7+, 64-bit Windows 10/11, and desktop Microsoft Excel. The Windows executable is not commercially code-signed. No iPhone, web Excel, or Google Sheets support yet.

## What it does

- **Clear cell** removes contents after confirmation, without moving cells or changing formatting.
- If a single scan sees multiple codes, it freezes the frame so you can tap a numbered highlight or select a decoded value.
- Shows worksheet values, row numbers and column letters. Jump directly to a cell such as `C42`.
- **Copy text** copies the selected cell to your phone clipboard. **Copy from above** repeats the value one row up, without copying a formula or formatting.
- Reads sideways and angled linear labels, including UPC/EAN, Code 39/128, QR, Data Matrix and other ZXing formats. Decoding runs on the phone.
- **Enter text** fills a blank cell. **Edit text** opens a filled cell with its full current value, ready to change.
- Preserves leading zeroes and writes literal text. Asks before overwriting and refuses a write if the cell changed since preview.
- Uses encrypted local pairing. The PC receiver starts a fresh session on launch; stop it when you're done.

Batch saves are confirmed one cell at a time. If a save fails, confirmed writes stay in Excel and remaining codes can be reviewed. Layout, lighting, and print quality affect how many codes one frame can read.

## Under the hood

`android/` contains the native Java client and decoder tests. `receiver/` contains the Go receiver and the PowerShell bridge to Excel. The phone pins the receiver certificate from the pairing QR. See [SECURITY.md](SECURITY.md) for reporting and pairing precautions.

PRs are welcome, especially for device compatibility, accessibility, and reproducible camera fixtures. If this saves you retyping, a ⭐ helps others find it.

MIT license. Third-party notices are in [docs](docs/).
