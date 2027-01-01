# Emula code map

## Phone

| Start here | Responsibility |
| --- | --- |
| `MainActivity`, `UidByteGrid`, `UidCodec` | Card list and editor, NFC reading, setup and diagnostic actions. |
| `CardStore`, `SavedCard`, `CardPalette` | Local card storage, migration of older records and stable card colors. |
| `CardDrag`, `MainActivity.moveCard`, `CardStore.move` | Long press on an unfiltered phone list, edge scrolling and accessibility actions. Only a drop or move action commits a `CardCatalog.move` by record ID. The row tag holds that ID so the drop animation can follow a card through a synchronous list rebuild. `CardCatalogTest` and `CardDragChecks` cover order, haptics, cancellation and tile selection. |
| `CardSakSession` | Apply a manual SAK through Android OEM, verify the seven NFC fields and restore the saved profile. Reads earlier recovery records. |
| `QuickAccess`, `BackgroundNfcService`, `PhoneNfcRuntime`, `PhoneNfcSession` | Shortcuts, widgets and tile actions share the foreground UI's serialized session. `QuickAccess.tileCardId` preserves the explicit tile choice (existing `last_card`) and uses `recent_card` until a choice is saved. `QuickAccessChecks` covers upgrades and duplicate UIDs. |
| `AutoStopButton`, `AutoStopDialog`, `PhoneAutoStop`, `PhoneStopAlarm` | The timer accepts up to two digits. Empty or zero means Off. `PhoneStopAlarm.configuredSeconds` caps older settings at 99 seconds for the toolbar, dialog and next activation. The shared session owns a unique token and an elapsed deadline. Awake and backup callbacks queue Stop through `PhoneNfcRuntime`. `PhoneNfcSessionTest` covers input, replacement, expiry and recovery. `MainActivity.activeBadge` holds zero while NFC restores. `UidEditorTestInstrumentation` checks the final tick, redraw, focus, selection and paste behavior. |
| `TimedCardActivity`, `CardActionActivity`, `CardTileService` | Timed quick actions that require foreground NFC use a compact window. When focus is lost, the timer waits for focus or a user-initiated Stop. An alarm never launches an Activity. `BackgroundNfcChecks` exercises settings, the notification, window life cycle and failed restoration with a fake backend. |
| `NfcNotificationState`, `BackgroundNfcService`, `PhoneNfcSession.retryRestore` | Retry checks for an unclaimed snapshot on the worker and leaves Auto off. For foreground recovery, `CardQuickActions` waits for focus and handles the request once on a new or existing screen. `verifySessionAction` repairs stale Auto and UID retry actions while the same session and notification are present. See `NfcNotificationStateTest`, `PhoneNfcSessionTest` and Android `BackgroundNfcChecks`. |
| `MainActivity.toggleLockCard`, `BackgroundNfcService.syncLockCard`, `PhoneNfcSession.stopAuto` | The OnePlus 15 card menu starts a process-local Auto session and retires the manual timer. Each lock activates the selected Auto SAK card through OEM without Raw fallback. Unlock restores the snapshot. Stop Auto checks the session ID. Successful manual switches and verified rollback to idle cancel Auto. A rejected switch that leaves the previous card active keeps unlock recovery. |
| `OnePlusVendorNfcController.checkRejectedAuto`, `PhoneNfcBackend.reconcileFailedOemChange` | After a rejected Auto activation, retain recovery unless the original settings and all seven NFC fields still match. `OnePlusRecoveryTest` covers partial changes, missing evidence and failed switches. |
| `PhoneNfcBackend`, `NfcActivationPolicy`, `RawNfcDeviceCatalog` | Firmware capabilities, activation path selection, saved originals and startup recovery. The phone menu and diagnostics use the same raw-only policy as card activation. |
| `OnePlusVendorNfcController.supportsLockCard`, `isTargetDevice` | Auto requires OnePlus, OP611FL1, Android 16 (API 36) and model CPH2745, CPH2747 or CPH2749. This identifies regional candidates without checking the OS skin or OTA build. Recovery still requires the saved firmware fingerprint. Existing manual vendor paths keep their own scope. `OnePlusVendorNfcControllerTest` checks eligibility, not reader compatibility. |
| `OnePlusVendorNfcController.captureLockBaseline`, `verifyLockActivation`, `verifyLockRestore`, `OnePlusRecoveryTest` | Two consecutive GETs must match all seven idle fields within five attempts before Auto saves the baseline. Activation requires a complete readback with the selected UID and saves the observed active profile. Two consecutive baseline matches confirm restoration. Only three consecutive matches to the confirmed seven-field pass with the expected UID, ATQA, SAK and unchanged vendor settings permit one additional disable. Older snapshots without this evidence skip the retry. An unverified restore retains recovery. |
| `OnePlusLegacyRecovery` | Recognizes legacy raw recovery flags on OnePlus 11, 12, 13, 15 and Nord 5 builds. An advancing boot count and a complete idle readback allow the phone to archive an old flag. New sessions on those paths bind the original settings to the firmware fingerprint. Stock Nord 5 (OP6131L1) on Android 15+ uses the same foreground UID-only Raw transaction as OnePlus 12. Older pending records keep their recorded restore path. |
| `OemNfcController`, `LegacyNfcController`, `SamsungHostRouting` | OEM configuration, raw operations, Samsung host-routing override (`NfcOemExtension`), controller readback and restoration. On Samsung phones running Android 16+, the OEM and full Raw paths check host routing when the routing API is available. Watches skip this step. Samsung routing requires an identifiable firmware build to save or reuse a baseline. After an update, the saved routes must match before and after controller recovery to clear the record without writing routes. `getRoutingStatus` can show staged routes, so `SamsungHostRouting.writeReportsCommit` uses a normal return from `overwriteRoutingTable` on One UI 8.5+ and requires forced commit status 0 on earlier versions. `OemNfcController.rollBackActivation` records profile deactivation and route restoration separately. A failed deactivation stays pending for the next start or card action. See `SamsungHostRoutingTest` and `OemRollbackTest`. |
| `NfcProfileOverride`, `NfcProfileOverrideTest` | Phone and watch settings select a listen profile. Default keeps the automatic device profile. A manual card SAK replaces only the SAK of the selected profile. UID-only sessions and the dedicated Watch7 path keep their own settings. UI labels come from each app’s resources. Diagnostics use English. |
| `RawNfcDeviceCatalog.useUidSnapshotTrial` | On realme GT Neo6 RMX3852 with Android 15 and later, the Raw path uses the shared foreground UID-only transaction. It retains all seven original settings under the current firmware fingerprint. Stop and rollback restore the saved UID and verify all seven fields. A pending session from an older build keeps its original recovery path. |
| `StPhoneNfcController`, `StVendorSdk`, `StHceProfile` | Select the Fairphone 5 and Redmi sapphiren ST service, capture its HCE profile and verify the fields restored by the shared ST transaction. Diagnostics on sapphiren explains how to select ST when Raw mode is enabled. |
| `OnePlusVendorNfcController`, `OemNfcController` | Auto tries OPlus HCE if the Android NFC-A method is absent on OnePlus CPH2745 / OP611FL1 and CPH2709 / OP6131L1 (API 36), OPPO CPH2505 / OP56EDL1 (API 35) and PGEM10 / OP528BL1 (API 36). A pending vendor snapshot owns Stop and startup recovery. CPH2747 and CPH2707 retain vendor priority. See `OnePlusVendorNfcControllerTest` and `OnePlusRecoveryTest`. |
| `NfcFirmwareProfiles.foregroundUidTrial`, `PhoneNfcBackend.uidPolling`, `LegacyNfcController.UidPolling` | On OPPO PGEM10 / OP528BL1 and vivo PD2502 / MT6993 (API 35+), experimental Raw requires firmware consent, a foreground Activity and a seven-field snapshot. Only the UID can change. New PD2502 sessions prefer the adapter's void pair, then the numeric OEM pair, then discovery control. Only the guarded PD2502 OEM trial accepts vendor polling result zero, records both results and checks focus and the remaining time before each write. This includes forced Raw. The saved method also governs rollback, Stop and recovery. Older sessions keep their original method. No automatic alternative follows invocation or write failure. See `LegacyNfcControllerTest` and `UidRetrySessionTest`. |
| `OnePlusVendorNfcController.UnchangedRejection`, `PhoneNfcBackend.retryOppoUid` | Find X6 Pro Auto can offer the existing Raw trial after a fresh vendor false with matching idle settings and seven controller fields. Approval rechecks the card, firmware, report and snapshot before the guarded UID transaction. See `OnePlusRecoveryTest`. `NfcDiagnosticAssessmentTest` separates UID-only rejection from grouped requests and unverified recovery. |
| `OemNfcController.automaticProfile` | Nothing A059P / Asteroids (API 37) tries ATQA 04 00 only during four-byte Android OEM activation with Auto SAK. Manual SAK, Stop and other UID lengths keep the existing profiles. `NfcFirmwareProfilesTest` covers the selection and the independent APK identification. |
| `OnePlusAndroidRecovery`, `OnePlusRawRecovery` | On a stock OnePlus Android 16 to 17 update, match both firmware identities to the running product and device. Archiving requires matching inactive vendor settings and a complete known idle NFC profile. Same-build recovery, raw baselines and activation routing keep their own checks. |
| `OnePlusListen`, `PhoneNfcRuntime` | On CPH2747 / OP611FL1 Android 17, `PhoneActivationEvidence.canListen` gates passive NFC-A on an active Android OEM match or verified Raw UID-only activation. The focused screen owns the request in the foreground. In the background the runtime tries a temporary null-Activity request. It releases the request before hardware jobs and reader mode. `OnePlusListenTest` covers ownership, eligibility and cleanup. Reports distinguish the two requests from reader evidence. |
| `NfcDiagnosticAssessment`, `NfcStackDiagnostics`, `LegacyNfcDiagnostics`, `RawOperationReport`, `OemOperationReport` | Interpret prerequisites and retain separate evidence for activation, recovery and the current read-only probe. On ziyi and marble, `NfcFirmwareProfiles` identifies reviewed raw service stubs by APK hash before a new trial or diagnostic GET. |
| `PhoneActivationEvidence` | Keeps the latest card activation evidence in the phone process after Stop. `NfcDiagnosticAssessment` reports the retained OEM attempt separately from the service response to Stop and labels idle samples. The existing read-only probe compares validated `LA_NFCID1` with the requested UID while that Android OEM activation is still active in Emula. |
| `PhoneNfcBackend.miniUidPath`, `NfcActivationPolicy.miniUidPath` | On vivo PD2419 / MT6991 from API 35, a complete foreground UID mismatch stops OEM and prompts for Raw consent if needed. Confirmation rechecks OEM and the UID. A consented retry uses a fresh snapshot after Stop and writes only the UID. `PhoneActivationEvidence.Attempt` preserves the OEM readback across the internal Stop. After a firmware change, recovery can clear the pending flag only if all seven fields already match, without a write. |
| `OemUidRetry`, `PhoneNfcBackend.checkAndroidUid/retryAndroidUid`, `MainActivity.offerUidRetry` | On foreground Auto card taps outside existing profiles, one batch GET after Android success can offer a UID-only retry. Cancel leaves Android active. The first successful approved retry saves `oem_uid_retry_fingerprint` separately from general Raw consent. It covers all Auto cards on this firmware until revoked in the menu. Every retry still requires the same active card, report and repeated mismatch before Stop. A fresh snapshot after Stop owns recovery. OemUidRetryTest covers consent, manual SAK edits and stale offers. |
| `AppDialogs.uidRetry`, `PhoneNfcBackend.keepAndroidForReader`, `OemUidRetry.recordRecheck` | On vivo PD2502 / MT6993, Keep active requests one optional read for the same OEM activation. It never grants Raw consent. The activation report retains the second UID comparison, its timing and whether it preceded a Raw retry. Reader verification remains separate. See `OemUidRetryTest` and `BackgroundNfcChecks`. |
| `UidRetrySession`, `LegacyNfcController.UidRetryGuard` | New generic retries store the target UID and an opaque session ID with the original snapshot. Every SET requires the expected seven fields before and during the polling pause. A conflict before any SET cancels the journal. Otherwise recovery stays pending until verified. Earlier snapshots retain their existing restore path. UidRetrySessionTest covers conflicts and restart. |
| `NfcFirmwareProfiles.aristotleUidTrial`, `UidRetryGuard.confirmOriginalUid` | Xiaomi 13T (aristotle, MT6895, API 35+) uses guarded foreground UID-only Raw with firmware consent. Only the reviewed no-op service loses OEM priority. At startup only, two identical valid snapshots with the exact saved UID can close a same-firmware guarded UID journal despite other changed fields. No SET or pause in that case. Stop, rollback and restores that write still require the complete original profile. See UidRetrySessionTest and NfcFirmwareProfilesTest. |
| `AristotleUidRecovery`, `LegacyNfcController.UidStartupCheck` | For a third UID on this phone, a same-firmware guarded startup can archive a stale journal if two stable reads on each side of an advancing boot count match the observed idle profile. This path cannot write NFC. The original and target UID remain in the private archive. A 13T UID record missing its target can only clear when the complete original is already present. See AristotleUidRecoveryTest. |
| `BackgroundNfcService`, `CardQuickActions`, `PhoneNfcSession.stopUidRetry` | The notification opens a trusted, foreground Stop for the exact generic retry ID. Startup recovery and stale notifications cannot toggle a card. Short jobs coalesce working notifications. The service rechecks a stale Stop action for the same retry after a burst. BackgroundNfcChecks exercises the notification with a fake backend. |
| `LegacyNfcDiagnostics.ProbeMode`, `RawNciCodec` | Optional UID checks have a 350 ms response budget including synchronous send time. Android may block the send for longer. Optional checks and retry snapshots use a single batch. Diagnostic fallbacks keep their existing timeouts. Duplicate parameters and trailing GET data are rejected. |
| `NfcFirmwareProfiles.zornTrial`, `NfcActivationPolicy.requiresRawTrial` | POCO F7 Pro 24117RK2CG (zorn, qcom) offers Raw on API 35+. API 37 skips the OEM stub on a normal tap with the existing experimental approval and snapshot. NfcActivationPolicyTest covers eligibility. |
| `NfcFirmwareProfiles`, `NfcStackDiagnostics.reviewedOemIsNoOp` | A match with a reviewed Xiaomi 17T Pro or vivo X200 Pro NFC service APK identifies an OEM method that returns success without applying the UID. On vivo X200 Pro with Android 15 and later, an absent OEM path can also select the raw trial on a normal card tap. The trial requires a complete firmware-bound snapshot and uses the existing restoration checks. Failed snapshot reads remain in the activation report. |
| `PocoTmsController`, `PocoTmsSession`, `PocoTmsClient` | Saved-card activation and recovery on malachite and Redmi 25080RABDG. On lapis, retain existing Raw sessions and successful Raw selection. Require two matching reads and firmware-specific approval even for an idle profile. On malachite these extra checks apply to the observed THN31-03 profile. Stop verifies all four saved fields. |
| `DiagnosticsEmail`, `CardTransfer`, `CardCsv` | Sharing diagnostics and importing or exporting cards. |

## Watch and shared code

| Start here | Responsibility |
| --- | --- |
| `wear/…/WatchActivity`, `WatchCardSwipe`, `WatchCardColors`, `WatchUidInput` | Compact (64 dp minimum) and large (104 dp minimum) cards, gestures, byte grouping and editor. The watch saves the size locally. `WatchFlowInstrumentation` covers both sizes, SAK, colors and session changes. |
| `WatchResumeCheck`, `WatchHardwareBackend.readOnResume`, `WatchResumeCheckTest` | On Samsung, compare one foreground GET with the untimed OEM session's original readback. A failed check stops only that revision. Keep recovery if Stop fails. |
| `WatchActivationPolicy`, `WatchHardwareBackend` | Watch capabilities, activation, readback and recovery. |
| `WatchNfcAProfile`, `WatchNfcAProfileTest` | Automatic Galaxy Watch7 profile for 4-, 7- and 10-byte UIDs. Save nine parameters, update NFCID1 and bit 0 of NFCC_CONFIG_CONTROL as needed. Only an explicit SAK differing from the snapshot permits a SAK write, including during recovery. Auto and older records leave SAK alone. Verify after polling resumes and retain recovery on read failure. |
| `WatchCardTileService`, `WatchTileLayout`, `WatchTileAction` | Wear tile, card selection and replay-safe actions. The app and tile use the same path without a profile switch. See `WatchTileActionTest` and `WatchFlowInstrumentation`. |
| `WatchNfcRuntime`, `WatchNfcSession`, `WatchSessionStore`, `WatchStopAlarm` | Shared watch NFC queue, durable session and optional timed restoration. Galaxy Watch7 can retry Raw once on an explicit profile failure before writing or after verified recovery. Save a fresh six-parameter snapshot and keep the original deadline. |
| `WatchNotification.sync`, `WatchStopAlarm`, `WatchActivity.exitCards` | Publish only committed active sessions. Stop checks the session revision on the shared queue. Background actions require background polling for Raw. Back only stops the current window’s own session. |
| `WatchActivationPolicyTest`, `WatchNfcSessionTest` | Automatic Watch7 selection and retry, SAK validation before switching cards, stale Stop actions and timed recovery. Other watches default to OEM and require firmware approval for direct experimental Raw. |
| `app/…/WatchCardSender`, `WatchCardPacket`, `LocalWatchLink` | Paired Bluetooth transfer and optional colors. `CardStore.save` preserves the latest stored color unless the editor supplies a new one. `applyReceivedColors` skips cards with a local `manualColor` flag. That flag stays on the watch. |
| `WatchReportPacket`, `WatchReportLink`, `WatchReportReceiver` | A separate paired transfer for a user-selected diagnostic report. |
| `wear/build.gradle.kts` | Selects shared phone sources and launcher resources for the watch build. |
| `wear-diagnostics/` | Standalone read-only watch diagnostic app. |

All phone editors store an optional byte in `SavedCard.sak`. Blank selects Auto.
`MainActivity.onTagDiscovered` uses `NfcAObservation` to show cached ATQA and SAK
and flag four-byte random IDs. Reading never changes the manual SAK field.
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
`GarnetNfc` prefers Raw when available outside the verified Raw stub. `PhoneNfcBackend`
uses the existing experimental consent and Raw transaction, requiring all seven
fields and storing the firmware with the snapshot. Only a rejected startup removal
without a saved reset command can start garnet's read-only restart check. Both
reads must match the inactive profile on the same firmware. The archive retains
the marker and grants no consent. `XiaomiNfcControllerTest` covers the decision and
restart checks. `XiaomiNxpConfigChecks` exercises the Android store.
`NfcStackDiagnostics.transitRestartBlocked` checks for the reviewed garnet and
diting service implementations before activation and verifies the garnet blocker
on both sides of a recovery restart. `NfcFirmwareProfilesTest`
distinguishes a blocked transit restart from a stubbed Raw service.
`NfcStackDiagnostics.reviewedOemIsNoOp` identifies known ineffective NFC services
on klimt and warhol by complete service APK hash. Other versions keep OEM priority.
When OEM is missing or known ineffective, a Raw trial requires the Raw API and
firmware-specific consent. `OppoNxpRawController` accepts regional PLE110
stock builds on Android 16 subject to its service, JNI and chip checks.

## App languages

The phone and watch share `app/src/main/res/xml/locales_config.xml` through
`syncWatchLauncherResources`. English is the fallback in each module’s
`res/values/strings.xml`. For a new locale, translate both modules in matching
`values-…` directories, keep format arguments and plural forms, and add its
language tag to the shared list. Leave entries marked `translatable="false"` alone.

`MainActivity.showAppMenu` opens Android’s per-app language settings.
`WatchActivity.renderLanguage` uses the same Android locale service on the watch.
Each device follows its system language until a user chooses an override.
`ReportLanguage` keeps exported technical details in English.

## Checks

JVM tests live in `app/src/test` and `wear/src/test`. `UidEditorTestInstrumentation` covers Android input and phone storage. `WatchFlowInstrumentation` covers watch controls, gestures and error states. Hardware activation additionally needs an external reader. [Build and test commands](../CONTRIBUTING.md) · [Compatibility](compatibility.md)
