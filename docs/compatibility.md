# NFC compatibility

Emula runs on Android 15 (API 35) and later. The NFC service, controller and
reader all affect compatibility. Emula normally tries the OEM interface first.
[Galaxy Watch7](../wear/README.md#galaxy-watch7) can automatically use the
watch’s NFC-A settings. Experimental Raw sessions on uncatalogued devices
require approval for the current firmware and a saved configuration for recovery.

## Device observations

| Device | Observation |
| --- | --- |
| Google Pixel 8 Pro | An external reader saw the selected UID on Android 17. |
| Samsung Galaxy A16 | OEM activation was confirmed on Android 16 QPR2 / One UI 8.5. |
| OPPO Reno8 T 5G CPH2505 | Android 15 could not read the initial Raw settings. Emula 1.0.78 can try OPlus HCE with automatic SAK and Force raw mode off. Reader results and restoration are pending. |
| OPPO Find X6 Pro PGEM10 | After earlier failures on Android 16, the owner reported that emulation worked in a newer build. The exact build, working mode, reader UID and ordinary NFC after Stop remain unverified. Since 1.0.82, Emula can offer a UID-only Raw retry if OPlus HCE declines activation and NFC settings stay unchanged. Keep Emula open and leave SAK on Auto. |
| Samsung Galaxy S24+ SM-S926U1 (`e2quew`) | On One UI 8.0 (`S926U1UES4CZA1`, Android 16), both a smart door lock and a SOYAL MIFARE access-control reader accepted a four-byte UID in Raw mode using `MIFARE_ISO_DEP` (`ATQA 04 00`, controller `SAK 0x28`) after routing default, ISO-DEP and empty-AID listen traffic from `eSE` to `DH` via `NfcOemExtension` (an independent Android 16 reader reported `ATQA 04 00` with `SAK 0x20` and `SAK 0x08` in separate activation events). Saved `eSE` routing and NCI listen settings were restored and verified on Stop. On One UI 8.5 (`S926U1UEU5DZDR`, Android 16), activation, card switching and Stop completed on both the Android OEM extension and Raw paths, and the phone read a physical card afterward. No external reader was tested on that build. |
| Samsung Galaxy S26 Ultra SM-S948U1 (`m3quew`) | On One UI 8.5 (`S948U1UES4AZG3_OYM4AZG3`, Android 16), both a smart door lock and a SOYAL MIFARE access-control reader accepted a four-byte UID on the Android OEM extension path (`emulateNfcTechnologyATag`, without Raw mode) using the `MIFARE-compatible` profile (`ATQA 04 00`, `SAK 0x28`, `RATS 0x40`) with automatic `SamsungHostRouting` switching default listen traffic from `eSE` to `DH`. Saved `eSE` routes were restored and verified on Stop. On One UI 9.0 (`S948U1UEU4BZID_OYM4BZID`, Android 17), the same two readers accepted the card with the same path and profile. Card switching, Stop and recovery after a force stop also completed, and the phone read a physical card after Stop. |
| OnePlus 15 CPH2745 | After a failed Raw activation in 1.0.76, the owner confirmed that emulation worked on Android 16 and reported success with OnePlus HCE in their own build. Since 1.0.77, Emula tries OnePlus HCE on OP611FL1 with Android 16 when the Android NFC-A method is unavailable. Leave SAK blank (Auto) and Force raw mode off. External UID comparison and ordinary NFC after Stop remain unverified. |
| OnePlus 15 CPH2747 | A reader confirmed the vendor path on Android 16. On Android 17, one owner confirmed four-byte UID emulation in normal mode (Android OEM). Another owner reported reliable seven-byte reads with Emula open in normal mode, intermittent reads in Raw and failures after minimizing Emula. They later confirmed stable UID emulation and said the Quick Settings tile kept the selected card even when Emula was closed. The follow-up did not specify the NFC mode or confirm background reads. |
| OnePlus Nord 5 CPH2709 | The tested Android 16 build rejected both the full Raw profile and a separate UID write. On OP6131L1 with Android 16 and no Android NFC-A method, Emula can try OnePlus HCE. Leave SAK blank (Auto) and Force raw mode off. Reader results and NFC operation after Stop still need verification. |
| Nothing Phone (3a) Pro A059P | An owner confirmed that emulation worked with a four-byte UID on Android 17. Starting with Emula 1.0.77, normal mode uses ATQA `04 00` for four-byte UIDs with SAK set to Auto. Ordinary NFC operation after Stop still needs verification. |
| Xiaomi 13T 2306EPN60G (`aristotle`) | The owner confirmed four-byte UID emulation in Emula 1.0.86 (106) with Force raw mode on, using Android 17 and HyperOS 4 (`OS4.0.2.0.XMFEUXM`). Emula archived the old recovery record, cleared the startup block and verified the UID after polling resumed. An independent reader comparison and NFC restoration after Stop remain unverified. |
| POCO X7 | An owner reported that UID emulation worked. |
| POCO F8 Ultra 25102PCBEG (`myron`) | On Xiaomi.eu 3.0.310.0 (Android 16), a reader accepted the four-byte UID activated with Emula 1.0.39’s experimental raw fallback. After Stop, the reader rejected the phone and MIFARE Classic Tool could read cards again. When HyperOS killed Emula, the card stayed active until the user reopened the app with NFC on. Emula then restored the saved settings automatically and verified them against the controller. [Reader test](https://github.com/ch3sh1re/Emula/issues/14) · [Startup recovery test](https://github.com/ch3sh1re/Emula/issues/14#issuecomment-7208369551) |
| Google Pixel Watch 3 | A Pixel 8 Pro read the selected four-byte UID with the Pixel Watch profile. On Android 17, a phone also read two cards started from the Wear OS tile. It saw the usual UID again after manual Stop and after the 10-second timer expired on the watch face. |
| Samsung Galaxy Watch7 SM-L310 | On Android 16 (`L310XXS2BZF4`), [the owner confirmed](https://github.com/ch3sh1re/Emula/issues/25#issuecomment-7734391811) that both readers accepted the automatic profile in 1.0.8-wear-rc.1 and that Stop restored the original NFC settings. |
| Samsung Galaxy Watch9 SM-L355F | A user confirmed a four-byte UID with a reader on Android 17 using the OEM path. |
| Samsung Galaxy Watch8 SM-L320 (`fresh8bs`) | On Android 17 (`L320XXU2BZJ7`), a door lock accepted a four-byte UID on the Android OEM extension path (`emulateNfcTechnologyATag`) using the `MIFARE-compatible` profile (`ATQA 04 00`, `SAK 0x28`, `RATS 0x40`) with default `host` routing and read-only raw NCI probe returning `OK` (7 parameters). Stop restored cleanly. |
| Samsung Galaxy Watch SM-L705F | A reader accepted a four-byte UID in Raw mode on Android 16. The saved NFC settings and normal operation were restored after Stop. [Report #3](https://github.com/ch3sh1re/Emula/issues/3) |

The watch app selects a dedicated NFC-A profile on Google watches. Pixel Watch 5 reader behavior is still being checked. [Report #15](https://github.com/ch3sh1re/Emula/issues/15)

## Firmware limitations

The Xiaomi 13 Lite (`ziyi`) on HyperOS OS3.0.8.0.VLLEUXM (Android 15) has no working UID activation path identified for Emula. Its active NFC service returns success for raw commands without forwarding them to the controller. The Android NFC-A OEM method is absent. Emula recognizes the reviewed service by its APK hash and retries the normal checks if Xiaomi changes it. [Firmware](https://xmfirmwareupdater.com/hyperos/ziyi/stable/OS3.0.8.0.VLLEUXM/)

The POCO F5 (`marble`) on HyperOS OS3.0.3.0.VMRIDXM (Android 15) has the same Raw transport symptom. The reviewed NFC service returns zero without sending the command and leaves vendor callback registration empty. Emula recognizes the reviewed APK before a fresh Raw activation or diagnostic probe. [Firmware](https://bn.d.miui.com/OS3.0.3.0.VMRIDXM/marble_id_global-ota_full-OS3.0.3.0.VMRIDXM-user-15.0-ac8646cee6.zip)

## Checking your device

Activate a saved card, keep Emula open and check the UID with an independent reader. Tap the active card again to stop, then check ordinary NFC operation. Emula can store 4-, 7- and 10-byte UIDs. A result for one UID length applies to that length on the tested firmware.

If activation or restoration fails, prepare a diagnostic in Emula. Include the app version, device, OS, reader model and what the reader observed. Review the report for card UIDs and personal information before sharing it.

## Xiaomi startup recovery

On Xiaomi 13T (`aristotle`), if Emula asks you to restart, open the app with
NFC on after restarting. Keep the phone away from cards and readers during
both checks. Emula can archive a stale UID recovery record when the controller
reports the expected idle settings before and after the restart. This check
does not write to NFC.

On the Xiaomi garnet and diting experimental vendor paths, Stop requests firmware defaults. If you rely on custom NFC or transit settings, take this into account before enabling the trial.

On Redmi Note 13 Pro 5G (2312DRA50G, `garnet`), Emula tries Raw mode when the
controller answers and the normal OEM interface is unavailable. For a stuck
startup reset, restart once **after** Emula asks, then open it with NFC on and
away from cards or readers. Emula can archive the pending record if it verifies the
affected NFC service and seven inactive settings before and after the restart. The app cannot
verify deletion of the transit file or restore a previous wallet override.
The NFC service shared by OS3.0.303.0.WNREUXM and OS3.0.304.0.WNRMIXM cannot
restart NFC for a transit activation from Emula. On OS2.0.206.0.VNRMIXM, the
reviewed service ignores Raw commands. Its NXP trial remains unverified.

The reviewed Xiaomi 12T Pro (`diting`) NFC service in OS3.0.6.0.VLFEUXM and
OS3.0.7.0.VLFMIXM checks an empty package name when restarting NFC and ignores
Raw commands. Emula skips new transit activations on that service. Saved recovery
commands keep their original restoration procedure.

## Redmi Note 15 Pro 5G

On Redmi Note 15 Pro 5G (25080RABDG, lapis, MT6878, Android 16 or later),
Auto SAK can try the TMS service if Android's normal API is absent and Raw
has not already worked on this firmware. A live THN31 response, two matching
reads of a recognized profile and approval on this firmware are required.
Only approve if no wallet or other app uses the current profile. Stop may
return a different UID. Emula retains recovery until the original settings
are verified. Reader acceptance and restoration on this model are unverified.
