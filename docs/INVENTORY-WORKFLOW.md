# Inventory workflow · version 1.5 preview

Update both the Windows receiver and Android app. The preview APK installs under
a separate Android package, so it leaves your current installation in place.

1. Start the receiver and choose a copy of the workbook. The receiver page
   shows the workbook, recent phone activity, and last confirmed cell.
2. Pair the phone on the same local network. Select an empty barcode cell.
   Turn on **Advance one row** to reopen the camera on the next empty cell
   after Excel confirms the previous scan. An occupied cell pauses the loop.
3. For Model, Serial and MAC in one row, select any cell in that row, then
   open **Batch / Device row** and **Configure device columns**. Capture in
   **One device, one row**, tap codes, and choose a field for each. Nothing
   is guessed or sent before **Done**. The layout is stored per sheet.
4. To fix an existing value, select it and tap **Edit text**. The full value
   is loaded rather than the truncated preview. Saving writes literal text;
   this is not an Excel formula editor. Copy and clear are in **Cell actions**.
5. If a save has no reply, use **Check Excel** before retrying. The phone
   retains its work locally, including across app restarts, and requires the
   same workbook path to resume. Re-pair if the receiver was restarted.
   A found value is verified against a saved Excel workbook; otherwise
   compare the current cell before retrying or reassigning.
6. To choose another workbook, use the receiver page and then refresh
   the worksheet list on the phone. Excel edits must be saved or undone first.

## Physical-device acceptance checks

- Scan 20 fictional barcodes down an empty column; insert a filled cell partway
  down and check that scan-down pauses instead of writing over it.
- Turn the torch on/off, then capture a dense label; check that tapping touching
  highlights only selects and that **Use this code** writes the visible choice.
- Assign all three device fields and drop Wi-Fi during a save. Reconnect,
  check that file first, and ensure confirmed writes are not automatically
  replayed. Repeat after killing and reopening the app.
- Switch between workbooks with identical names in different folders.
  Confirm a draft or an open preview for the previous workbook cannot write
  into the new workbook.
- With large fonts and TalkBack, navigate worksheet addresses, fixed headers,
  full edit text, and the list of codes as an alternative to image highlights.
