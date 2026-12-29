# Android 1.2: reliability and Seedance video fusion

## Safe sync and data
* Camera clip completion requires non-empty, structurally complete/decodeable MJPEG. Partial data is staged; a recovery journal persists capture time (including its estimated flag) before finalized media and the Room record are acknowledged.
* The camera firmware may delete acknowledged files, so acknowledgment only advances a contiguous **committed** prefix. A zero-byte entry or unmatched phone/camera ID must not advance it. Old unidentified orphan files are kept rather than blindly indexed.
* Phone captures now use negative IDs to avoid collisions with positive camera IDs.
* Database v3 → v4 preserves all existing diary, video and RPG rows. Old capture times are flagged as estimates because v3 had no provenance. No destructive fallback; an unsupported older schema fails closed rather than erasing records. Test the actual database version and backup data before installing an updated build.
* Diary and RPG analysis are per-clip; only valid results are committed. RPG uses a separate per-clip ledger and atomic XP/stats/label application. Existing snapshots seed the ledger; old duplicates are not retroactively corrected.
* Automatic cloud analysis is off by default; enabling it explicitly allows clip upload to the configured provider. API keys remain encrypted; existing plaintext fallback keys are migrated on successful encrypted save. No cleartext API traffic or ordinary Android cloud backup.

## Video fusion (Seedance)
The image fusion flow remains. Open a clip in the timeline and choose 融合视频; configure the Seedance model/endpoint/key independently. Reference image(s) come from the character profile. The official all-modal endpoint is asynchronous (submit task, retrieve status, then download result).
Reference video must be a provider-accessible HTTPS link or an authorized asset token; a device-only file path or video Base64 is not accepted. The app can prepare a camera MJPEG locally as a 24 fps MP4 (frame repetition, not motion interpolation) and preview/export it. Either provide a valid reference link/asset or explicitly upload the selected prepared clip using a matching pre-signed HTTPS PUT/GET pair. No public ACL or provider credential is sent to storage. Use controlled, appropriately scoped/expiring links and only submit materials you are authorized to use. The provider has restrictions on real-person faces. Do not make paid requests simply to test the app.
Official docs: https://docs.volcengine.com/docs/ark/create-video-generation-task-api?lang=zh

## Verification
- Unit tests: `gradle testDebugUnitTest` (BLE commit-prefix and validation, model output identity, Seedance protocol).
- Assemble: `gradle assembleDebug` with JDK17, SDK34, CMake 3.22.1 and the configured NDK. Add `-PuseChinaMirrors=true` to use the optional Chinese mirrors.
- Instrumentation: `gradle connectedDebugAndroidTest` on a compatible disposable device. The migration test constructs a fixture matching the prior v3 entities, verifies retained media metadata/labels/skill records and RPG processing order. It does not use personal footage.
- Hardware acceptance (not a unit test): use disposable SD/recordings. Kill the app before DB commit and after commit/before acknowledgment; reconnect and verify exactly one timeline row. Test a failed/empty clip followed by a good clip, recovery on zero-new sync, explicit source deletion, and a camera/phone ID mismatch. Do not test against the only copy of footage.
- Seedance live validation needs a configured, entitled provider account and authorized reference material; no real API calls or costs are part of automated tests.
