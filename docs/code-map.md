# Emula code map

## Phone

| Start here | Responsibility |
| --- | --- |
| `MainActivity`, `UidByteGrid`, `UidCodec` | Card list and editor, NFC reading, setup and diagnostic actions. |
| `CardStore`, `SavedCard`, `CardPalette` | Local card storage, migration of older records and stable card colors. |
| `LegacyCardProfileRecovery` | On upgrade, restore a pending Android OEM profile from the former per-card editor. Saved SAK metadata can round-trip in older backups. Activation uses the device profile. |
| `QuickAccess`, `BackgroundNfcService`, `PhoneNfcRuntime`, `PhoneNfcSession` | Shortcuts, widgets and tile actions share the same serialized session as the foreground UI. |
| `PhoneNfcBackend`, `NfcActivationPolicy`, `RawNfcDeviceCatalog` | Firmware capabilities, activation path selection, saved originals and startup recovery. The phone menu and diagnostics use the same raw-only policy as card activation. |
| `OnePlusLegacyRecovery` | Recognizes legacy raw recovery flags on OnePlus 11, 12, 13 and 15 builds. An advancing boot count and a complete idle readback allow the phone to archive an old flag. New sessions on those paths bind the original settings to the firmware fingerprint. |
| `OemNfcController`, `LegacyNfcController`, `SamsungHostRouting` | OEM configuration, raw operations, Samsung Android 16 host-routing override (`NfcOemExtension`), controller readback and restoration. Device-specific recovery and vendor controllers live alongside these classes. |
| `StPhoneNfcController`, `StVendorSdk`, `StHceProfile` | Select the Fairphone 5 and Redmi sapphiren ST service, capture its HCE profile and verify the fields restored by the shared ST transaction. |
| `OnePlusAndroidRecovery`, `OnePlusRawRecovery` | On a stock OnePlus Android 16 to 17 update, match both firmware identities to the running product and device. Archiving requires matching inactive vendor settings and a complete known idle NFC profile. Same-build recovery, raw baselines and activation routing keep their own checks. |
| `NfcDiagnosticAssessment`, `NfcStackDiagnostics`, `LegacyNfcDiagnostics`, `RawOperationReport`, `OemOperationReport` | Interpret prerequisites and retain separate evidence for activation, recovery and the current read-only probe. On ziyi, `NfcFirmwareProfiles` identifies the reviewed raw service by APK hash before a new trial or diagnostic GET. |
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

## Checks

JVM tests live in `app/src/test` and `wear/src/test`. `UidEditorTestInstrumentation` covers Android input and phone storage. `WatchFlowInstrumentation` covers watch controls, gestures and error states. Hardware activation additionally needs an external reader. [Build and test commands](../CONTRIBUTING.md) · [Compatibility](compatibility.md)
