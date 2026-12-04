# Firmware research: NovaSight P3 (Shenju XK E13C-5, W20, fw 1.0.0)

Date: 2026-12-04. BLE/RF group, research only. Nothing was sent to the glasses or the phone, no firmware
or APK was downloaded, no OTA server was called, no account was used and nobody was contacted.

Rick's ask: "Update the firmware in the glasses. Use whatever bridge app software there is available."

Tags: **SEEN** = read directly in a source listed below (or in Rick's own logs); **INFERRED** = follows from
seen facts; **GUESS** = plausible, not backed. Source ids are in section 6.

## 0. Short answer

- **No newer firmware than 1.0.0 for the E13C-5 was found anywhere public.** No vendor page, release note,
  forum post or file lists any E13C-5 / NovaSight P3 firmware version. SEEN (absence, sections 1 and 6).
  That does not prove none exists: the only channel that can offer one is LensMoo's own in-app update check,
  which asks Shenju's server for the newest build for this product code. INFERRED (L).
- The newest *public* firmware number in this family is **1.0.2**, on other SKUs (E13C-1, XK One Pro). It is
  **not** for our E13C-5 and must not be treated as one. SEEN (S1, L).
- The only safe way to update is **LensMoo's own firmware-update screen**. P3 Companion must never flash.

## 1. Is there newer firmware than 1.0.0?

| Where | What was found | Tag |
|---|---|---|
| LensMoo app, firmware-update screen (`FwUpActivity`) | Asks `https://ota.shenjugroup.com/api/v1/release/last` for the newest build for `firmware_id` = product code (`E13C-5` here), sending the current `firmware_version`. On an E13C-1 at fw 1.0.2 (2026-11-13/14) it answered "no new versions". Nobody has run it on an E13C-5 in any public source. | SEEN (L), INFERRED for E13C-5 |
| `ota.shenjugroup.com/server/download/A202408233FM6E31I` | Public page lists **LensMoo app** APKs only: v1.8.1-5 (newest, about 2026-03-26, note "qwen model"), v1.8.0 (2026-01-13), 1.7.7, 1.7.6-2, 1.7.5-x, 1.7.4-x, 1.7.3-x. **No glasses firmware** is listed. Dates are from file names, not stated. | SEEN (W1) |
| Google Play listing of LensMoo (`com.lensmoo.app`, mirror) | Developer SHENJU TECHNOLOGY CO., LIMITED; updated 2026-01-13; description lists "firmware upgrades" under device management; names no model and no firmware version. | SEEN (W2) |
| `shenjugroup.com` W20 chip page | Chip features only; says nothing about OTA, partitions, secure boot or signing. | SEEN (W3) |
| WearableMaster listing for "xk one" (same W20 family) | "SHENJU W20", FreeRTOS, ROM 16 MB, RAM 64 KB, no external flash, "OTA Firmware Upgrade Supported", app LENSMOO. A seller's spec sheet, not a release. | SEEN (W4) |
| NovaSight support / manual / site | Nothing found for a "NovaSight P3": no support page, manual, FCC filing or download. Searches returned only unrelated brands. | SEEN (absence) |
| GitHub (`gh api search/...`) | `beneduzi/xk-one-pro-sdk` (fw 1.0.1/1.0.2, OTA out of scope), `joaosouz4dev/lensmoo-crash-fix` (E13C-1 fw 1.0.2, research only), `shenjudev/UNIWatchMate-Android-Sample` (SDK docs, no images). No firmware image for any SKU. | SEEN |
| Rick's own unit | `1001` reports `prod_mode E13C-5`, `soft_ver 1.0.0`; it did not report `hard_ver`/`chip_mode`. | SEEN (`HARDWARE-MAP.md` 9.1) |

Release notes, dates and version numbers for E13C-5 firmware: **none found**. INFERRED: Shenju does not
publish glasses firmware outside its app; a NovaSight-branded unit may also sit on its own product code and
release track, so E13C-1 results (1.0.2, "no new versions") say nothing certain about ours. GUESS: an
update for 1.0.0 may exist on the server, since sibling SKUs already run 1.0.2.

## 2. How updates are delivered and installed

| Question | Answer | Tag |
|---|---|---|
| Which app | LensMoo (Android/iOS), Device > firmware update screen. Opening the screen only *checks*; the install starts at the "upgrade" button, then a confirm dialog, then download, then the install starts **automatically** after the download's MD5 matches. | SEEN (L, static analysis of LensMoo 1.8.0) |
| Account | The check runs inside a signed-in LensMoo session (bearer token, user id, device id in the request). | SEEN (L) |
| Battery gate | The screen sets a **40% minimum** battery. | SEEN (L) |
| Transport | Over the same Bluetooth Classic SPP link the app uses for everything else, as a file transfer (`SJTransferFile`, CRC per block). The E13C family has no Wi-Fi radio. Not BLE DFU. | SEEN (L, W4: no Wi-Fi); INFERRED (no BLE DFU service is known on this unit, `docs/rf/09-ble-side.md`) |
| SDK call | Shenju's public SDK reference: `AbWmTransferFile.startTransfer(fileType: FileType, files: List<File>, appendixSize: Int = 0): Observable<WmTransferState>`; `FileType` has `OTA` and `OTA_UPEX` (also MUSIC, DIAL, DIAL_COVER, TXT, AVI, SPORT); `WmFunctionSupport.supportOtaState` is a feature flag. | SEEN (S3 Dokka pages) |
| File format | Two package kinds, `up` and `upex`, mapped to `OTA` / `OTA_UPEX`. Internal layout unknown. | SEEN (L, S3); layout UNKNOWN |
| Integrity checks | MD5 of the downloaded file against the server's value; CRC-16 on each link frame and per transfer block. | SEEN (L, S1) |
| Signature / board check by the glasses | **No evidence either way.** Nothing public shows a cryptographic signature or a bootloader board-match check. MD5/CRC only catch corruption, not a wrong or hostile image. | SEEN (absence in L, S1, W3); GUESS that the bootloader checks little |
| Protocol nodes | SDK data model ties `OtaCmdInfo{crc, offSet, payload}` to nodes `102A` `102C` `5610` `5620`, and `DivideInfo{divideType, payloadPackTotalLen}` to `1030`-`1032`. The same nodes are also listed with video-frame and time-sync entities, so the mapping is a catalogue, not a proven wire use. All of them are denylisted in P3 Companion (`FullRes`, `HARDWARE-MAP.md` row "Never send"). | SEEN (S1 `PAYLOADS.md`, `NODES.md`); mapping INFERRED |
| Our own logs | The 3.1 probe (since removed) sent `102A 01` (no answer, a `C107` event) and `102C 01` (reply `05`, rejected) on 2026-11-23. Nothing changed on the glasses afterwards. | SEEN (`LOG-2026-11-23.txt` lines 27-32) |
| Capability bit | `7100` is a watch-template mask; which bit is `supportOtaState` is unknown on this unit. | SEEN bytes, meaning UNKNOWN (`HARDWARE-MAP.md` 9.3) |

This section only describes; nothing here is a recipe and nothing will be implemented.

## 3. Risk and recovery

| Point | Finding | Tag |
|---|---|---|
| Dual bank / rollback | No source mentions A/B slots, rollback, a recovery image or a flash backup. The W20 page and the SDK are silent; LensMoo's install path has no such step. | SEEN (absence: L, S1, W3) |
| Recovery mode | None documented (no button combo, no USB DFU, no vendor tool). | SEEN (absence) |
| What a failed update does | The independent SDK author warns a malformed update "can permanently brick the device". With 16 MB ROM, no external flash and no documented recovery, a write that stops mid-way could leave the glasses unbootable. | SEEN (S1 warning); INFERRED (outcome) |
| Reset/unbind | Factory reset, unbind or reinstalling LensMoo do **not** restore old firmware. | SEEN (L) |
| Vendor service | No public RMA or support route for NovaSight or Shenju end users was found. The seller (where Rick bought the P3) is the only realistic one. | SEEN (absence); INFERRED |
| Bricking reports | No public report found for this family (searched LensMoo, XK, E13C, NovaSight). Absence of reports with a small user base means little. | SEEN (absence) |
| Battery | App minimum 40%. Recommend a full charge. | SEEN (L); recommendation ours |
| Other side effects | LensMoo will bind the glasses to its own account (`102E`) and holds the single SPP slot while open; P3 Companion can't connect at the same time. LensMoo 1.8.0 is known to crash on some Android phones (the reason `lensmoo-crash-fix` exists). A new firmware may also change behaviour P3 Companion depends on (node answers, live view, `0x1F` mic audio). | SEEN (`HARDWARE-MAP.md` 2, L/S2 repo description); INFERRED (behaviour change) |

## 4. Recommendation for Rick (plain words)

**Is it worth it?** Only if LensMoo actually offers an update. There's no public note saying what a newer build
fixes, so we can't promise better video or anything else.

**Safest path, if you want to check:**

1. Charge the glasses to 100% (the app won't start below 40%). Charge the phone too.
2. Close P3 Companion fully (or turn off its auto-connect), because only one app can hold the glasses at a time.
3. Install LensMoo from the Google Play Store (official listing by SHENJU TECHNOLOGY). It needs a LensMoo account;
   signing up is your call.
4. Connect the glasses in LensMoo and open the firmware-update screen. **Opening it only checks.** Note the
   version it shows and any release text. If it says no new version, stop here: you're already current.
5. If it offers one: off the charger, glasses on a table next to the phone, Wi-Fi on for the download, phone
   screen awake, don't touch the glasses or switch apps until it says done. Then press upgrade and confirm.
6. After it reboots, check the new version in LensMoo, then close LensMoo and turn off its background running
   (or uninstall it), and reconnect P3 Companion. Run P3 Companion's Hardware test T13 once so we log the new
   `1001`/`7100` and can see if anything changed.

**What we must NOT do:**

- Don't flash any file from a seller, forum or a different model (E13C-1, XK One Pro 1.0.2 files are not ours).
- Don't build our own flasher, don't send the OTA nodes (`102A` `102C` `5610` `5620` `1030`-`1032`), don't
  fake the product code or version to fish for other builds.
- Don't interrupt an update once it starts.

**Should P3 Companion ever do OTA itself?** **No.** Not unless Shenju publishes the update protocol and signed,
per-board images with a recovery path. Today none of that is public; the vendor app is the only route that
picks the right image for the board. P3 Companion can at most show the firmware version (`soft_ver`, already
shown) and tell the user to use LensMoo for updates.

## 5. Open questions

- Does LensMoo offer anything for `E13C-5` at 1.0.0? Only Rick's own check (step 4) can answer.
- Is the image signed, and does the bootloader check the board? Unknown.
- Does a new firmware keep the nodes P3 Companion uses? Re-run T13 after any update.

## 6. Sources

| Id | Source | Used for |
|---|---|---|
| L | `joaosouz4dev/lensmoo-crash-fix` `docs/FIRMWARE-RESEARCH.md` (local copy, E13C-1 fw 1.0.2, static analysis of LensMoo 1.8.0, MIT) | Update screen flow, 40% gate, MD5/CRC, `up`/`upex`, no rollback found, "no new versions" on E13C-1. Facts only; no code copied. |
| S1 | `beneduzi/xk-one-pro-sdk` `docs/PAYLOADS.md`, `docs/NODES.md`, `docs/HARDWARE.md` (MIT, fw 1.0.1/1.0.2) | OTA entity/node catalogue, brick warning, CRC-16 framing |
| S3 | `shenjudev/UNIWatchMate-Android-Sample` Dokka docs: `com.base.sdk.port/-file-type/index.md`, `-ab-wm-transfer-file/start-transfer.md`, search hit `-wm-function-support/support-ota-state.md` (no licence; names only) | `FileType.OTA`/`OTA_UPEX`, `startTransfer` signature, `supportOtaState` |
| W1 | https://ota.shenjugroup.com/server/download/A202408233FM6E31I (read 2026-12-04, nothing downloaded) | LensMoo app versions; no firmware listed |
| W2 | https://appwisp.com/app/android/com.lensmoo.app (Play listing mirror) | Developer, update date, "firmware upgrades" |
| W3 | https://www.shenjugroup.com/en-US/products/W20-15.html | W20 page silent on OTA/secure boot |
| W4 | https://www.wearablemaster.com/product/ai-smart-glasses-1080p-hd-camera-voice-assistant-wireless-transfer-xk-one-wearablemaster/ | W20, FreeRTOS, 16 MB ROM, no Wi-Fi, OTA supported, LENSMOO |
| R | This repo: `docs/HARDWARE-MAP.md`, `docs/PROTOCOL-NOTES.md`, `docs/PROTOCOL-RESEARCH.md`, `docs/LOG-2026-11-23.txt` | Unit identity, denylist, past `102A`/`102C` probe |

Not reachable this pass: the `supportOtaState` page itself (rate-limited) and repository contents through the
GitHub contents API (refused for this session); search results were used instead.
