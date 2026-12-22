# Emula code map

## Phone

| Start here | Responsibility |
| --- | --- |
| `MainActivity`, `UidByteGrid`, `UidCodec` | Card list and editor, NFC reading, setup and diagnostic actions. |
| `CardStore`, `SavedCard`, `CardPalette` | Local card storage, migration of older records and stable card colors. |
| `CardSakSession` | Apply a manual SAK through Android OEM, verify the seven NFC fields and restore the saved profile. Reads earlier recovery records. |
| `QuickAccess`, `BackgroundNfcService`, `PhoneNfcRuntime`, `PhoneNfcSession` | Shortcuts, widgets and tile actions share the same serialized session as the foreground UI. |
| `NfcNotificationState`, `BackgroundNfcService`, `PhoneNfcSession.retryRestore` | Show the last session state and a separate recovery alert for an unclaimed snapshot. Retry rechecks ownership on the worker, restores through startup recovery and leaves Auto off. `NfcNotificationStateTest`, `PhoneNfcSessionTest` and Android `BackgroundNfcChecks` cover states and actions. |
| `MainActivity.toggleLockCard`, `BackgroundNfcService.syncLockCard`, `PhoneNfcSessionTest` | The OnePlus 15 card menu arms a process-local session. The foreground service samples the keyguard on screen changes. Lock activates the selected Auto SAK card through OEM without Raw fallback. Unlock restores the snapshot. Manual changes and Stop cancel automation. |
| `PhoneNfcBackend`, `NfcActivationPolicy`, `RawNfcDeviceCatalog` | Firmware capabilities, activation path selection, saved originals and startup recovery. The phone menu and diagnostics use the same raw-only policy as card activation. |
| `OnePlusVendorNfcController.supportsLockCard`, `isTargetDevice` | Auto and vendor probing use OnePlus, OP611FL1, Android 16 (API 36) and model CPH2745, CPH2747 or CPH2749. This identifies regional candidates without checking the OS skin or OTA build. Recovery still requires the saved firmware fingerprint. Existing manual vendor paths keep their own scope. `OnePlusVendorNfcControllerTest` checks eligibility, not reader compatibility. |
| `OnePlusVendorNfcController.captureLockBaseline`, `verifyLockRestore`, `OnePlusRecoveryTest` | Before saving an Auto snapshot, two consecutive GETs must match all seven reported idle fields within five attempts. The second live read supplies the baseline. Two consecutive matching GETs confirm restoration. A stale pass with the selected UID and profile permits one additional vendor disable. An unverified restore retains recovery. |
| `OnePlusLegacyRecovery` | Recognizes legacy raw recovery flags on OnePlus 11, 12, 13, 15 and Nord 5 builds. An advancing boot count and a complete idle readback allow the phone to archive an old flag. New sessions on those paths bind the original settings to the firmware fingerprint. Stock Nord 5 (OP6131L1) on Android 15+ uses the same foreground UID-only Raw transaction as OnePlus 12. Older pending records keep their recorded restore path. |
| `OemNfcController`, `LegacyNfcController`, `SamsungHostRouting` | OEM configuration, raw operations, Samsung host-routing override (`NfcOemExtension`), controller readback and restoration. On the raw path, SM-S926U1 and SM-S9310 use the MIFARE_ISO_DEP listen profile with Device Host routing overrides only on SM-S926U1. Saved routes from earlier builds are restored on either model. Device-specific recovery and vendor controllers live alongside these classes. |
| `RawNfcDeviceCatalog.useUidSnapshotTrial` | On realme GT Neo6 RMX3852 with Android 15 and later, the Raw path uses the shared foreground UID-only transaction. It retains all seven original settings under the current firmware fingerprint. Stop and rollback restore the saved UID and verify all seven fields. A pending session from an older build keeps its original recovery path. |
| `StPhoneNfcController`, `StVendorSdk`, `StHceProfile` | Select the Fairphone 5 and Redmi sapphiren ST service, capture its HCE profile and verify the fields restored by the shared ST transaction. Diagnostics on sapphiren explains how to select ST when Raw mode is enabled. |
| `OnePlusAndroidRecovery`, `OnePlusRawRecovery` | On a stock OnePlus Android 16 to 17 update, match both firmware identities to the running product and device. Archiving requires matching inactive vendor settings and a complete known idle NFC profile. Same-build recovery, raw baselines and activation routing keep their own checks. |
| `NfcDiagnosticAssessment`, `NfcStackDiagnostics`, `LegacyNfcDiagnostics`, `RawOperationReport`, `OemOperationReport` | Interpret prerequisites and retain separate evidence for activation, recovery and the current read-only probe. On ziyi and marble, `NfcFirmwareProfiles` identifies reviewed raw service stubs by APK hash before a new trial or diagnostic GET. |
| `PhoneActivationEvidence` | Keeps the latest card activation evidence in the phone process after Stop. The existing read-only probe compares validated `LA_NFCID1` with the requested UID while that Android OEM activation is still active in Emula. |
| `NfcFirmwareProfiles`, `NfcStackDiagnostics.reviewedOemIsNoOp` | A match with a reviewed Xiaomi 17T Pro or vivo X200 Pro NFC service APK identifies an OEM method that returns success without applying the UID. On vivo X200 Pro with Android 15 and later, an absent OEM path can also select the raw trial on a normal card tap. The trial requires a complete firmware-bound snapshot and uses the existing restoration checks. Failed snapshot reads remain in the activation report. |
| `PocoTmsController`, `PocoTmsSession`, `PocoTmsClient` | Saved-card activation and recovery on POCO X7 with TMS. The observed four-byte THN31-03 profile requires two matching reads and a one-time inline confirmation for the current firmware. Stop compares all four fields with the saved snapshot. |
| `DiagnosticsEmail`, `CardTransfer`, `CardCsv` | Sharing diagnostics and importing or exporting cards. |

## Watch and shared code

| Start here | Responsibility |
| --- | --- |
| `wear/…/WatchActivity`, `WatchCardSwipe` | Card list, gestures, editor, setup and diagnostics. |
| `WatchActivationPolicy`, `WatchHardwareBackend` | Watch capabilities, activation, readback and recovery. |
| `WatchCardTileService`, `WatchTileLayout`, `WatchTileAction` | Wear tile, saved-card selection and replay-safe actions. |
| `WatchNfcRuntime`, `WatchNfcSession`, `WatchSessionStore`, `WatchStopAlarm` | Shared watch NFC queue, durable session and optional timed restoration. |
| `app/…/WatchCardSender`, `WatchCardPacket`, `LocalWatchLink` | Paired Bluetooth card transfer, acknowledgements and optional color exchange. |
| `WatchReportPacket`, `WatchReportLink`, `WatchReportReceiver` | A separate paired transfer for a user-selected diagnostic report. |
| `wear/build.gradle.kts` | Selects shared phone sources and launcher resources for the watch build. |
| `wear-diagnostics/` | Standalone read-only watch diagnostic app. |

All phone editors store an optional byte in `SavedCard.sak`. Blank selects Auto.
`CardStore` reads an older JSON `sak` into `archivedSak` for inactive storage.
Only `manualSak` is active. Setting a manual value discards the old byte and
clearing it returns to Auto. CSV carries only explicit values. The Android test
`oldFourByteCardsSurviveNewSaves` covers an old byte, rename, override and clear.
`PhoneNfcBackend` uses the Android extension or a full Raw profile after a snapshot.
UID-only and fixed profiles reject manual values. `CardSakSession` rejects empty
initial OEM UIDs before writing. It records a normalized SAK only on immediate
readback with the other six requested fields intact and a changed UID.
`CardSakSessionTest` covers readback, rollback and restart.
`CardSakSessionChecks` checks upgrade recovery on Android.

`XiaomiNfcController` selects garnet, diting and tanzanite by model and device.
`NfcStackDiagnostics.reviewedOemIsNoOp` identifies known ineffective NFC services
on klimt and warhol by complete service APK hash. Other versions keep OEM priority.
When OEM is missing or known ineffective, a Raw trial requires the Raw API and
firmware-specific consent. `OppoNxpRawController` accepts regional PLE110
stock builds on Android 16 subject to its service, JNI and chip checks.

## Checks

JVM tests live in `app/src/test` and `wear/src/test`. `UidEditorTestInstrumentation` covers Android input and phone storage. `WatchFlowInstrumentation` covers watch controls, gestures and error states. Hardware activation additionally needs an external reader. [Build and test commands](../CONTRIBUTING.md) · [Compatibility](compatibility.md)
