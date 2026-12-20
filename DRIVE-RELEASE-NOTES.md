# Drive integration release checklist

This is an independent Gadgetbridge-based build. It is not an official Gadgetbridge release. Do not use the upstream project's brand identity, OAuth application, or credentials without its maintainers' permission.

## Publisher setup (once per package/signing pair)
- Choose the publisher-owned Google Cloud project. Enable Google Drive API on the Standard Tier.
- Set Google Auth Platform Audience to External. Test a consenting account while the app is in Testing. For a public release select In production and complete applicable Google branding review. Do not use Personal mode for public accounts.
- Use this package and the SHA-1 measured from the exact distribution APK. Register an Android OAuth client with that pair. Android AuthorizationClient uses the installed app's package and signature, so users do not generate keys, create projects, or supply a client secret. Protect the actual signing keystore; do not publish it.
- Configure just https://www.googleapis.com/auth/drive.file. Do not select full Drive access. Add an accurate publisher support address, homepage and privacy disclosure under the publisher's control. The implementation requires working Google Play services, not the Google Drive Android app.
- Test two separate accounts; direct exports must land in each account's private Gadgetbridge Backups folder. Test connection, manual single FIT upload (with a Huawei source archive), Huawei sync-triggered FIT, a scheduled full/incremental analysis ZIP, switched-account rejection, revoked access, missing Play services, and shared-folder rejection. Confirm sync against the actual GT 5 Pro. Do not say the OAuth integration works worldwide based only on an APK build.

## Disclosure for a future publisher-controlled page
Users can opt to upload selected single-workout FIT files or workout ZIP bundles, automatically upload synced Huawei workouts (including available GPS and heart-rate samples), or independently enable scheduled full and incremental backups of the local database and persistent device files. These options are off by default; the full database can contain health and activity records beyond workouts. Google authorizes the app only for files and folders it creates or that a user explicitly authorizes. The app stores a local account/folder association and uses Google Play services to obtain access tokens; it does not persist access tokens or route uploaded files through the app publisher's servers. Uploads go to a private folder in the authorized user's Google Drive; the application refuses to write to a folder marked shared. Scheduled backup keeps a full baseline and creates incremental archives when anything changes. Turning off an export or clearing the local link stops future uploads; existing Drive files remain until the user deletes them. Google account settings can revoke the grant.

## Update and migrate without deleting data
Cloud Preview uses a stable application ID and signing certificate. Increase the version code for each update and verify both against the previous APK. Do not regenerate the signing key. The Pebble provider authority is scoped to the Cloud Preview package, so its registration no longer collides with a classic mainline installation. Third-party Pebble integrations that look for the legacy provider should continue to use the original mainline app.
The official Gadgetbridge release uses a different Android identity, so Gadgetbridge Cloud installs separately. Use the original app’s **Backup and Restore > Export ZIP** for a local, one-time transfer of database, files and preferences. This ZIP can contain health data and Bluetooth authentication information; keep it private. Import into the newly installed copy, not a copy already holding independent records. Keep the original installation and Bluetooth bond until the new copy can show the old workouts, display their route and reconnect to the watch. Reconnection and Android permission prompts need a real device to verify.

## Gadgetbridge Cloud 2026.11.1 (version code 261)

Changes in this release:

- **Huawei pairing:** The optional 17-digit Huawei account ID can be entered before pairing a supported watch. The prompt uses a numeric keyboard, validates the ID, and preserves the existing value when skipped. This does not bypass the watch's authorization.
- **Workout backfill:** Renavigating through the device filter is no longer required to reset the workout fetch date. The reset prefers the explicitly filtered device, then an eligible connected device. Confirming a date only changes the next workout fetch; tap Refresh or pull down to start it. The date filter controls display of local records only.
- **Single-workout exports:** Keep the existing FIT share action and show track actions when a supported track file is available. Fix the Huawei FIT export query for composite-primary-key SQLite tables without a rowid. The FIT source extension includes available Huawei samples, including recorded per-point cadence, and embeds the saved GPX when available. Generic FIT viewers may not display the source extension.
- **Drive backup folder:** Select or create a private, app-accessible Google Drive folder for whole-database full and incremental backups. The single-workout destination is unchanged. The app requests only the per-file Drive scope; the browser does not show every existing folder in the user's Drive.
- **Backup coverage:** A full backup archives the local Gadgetbridge database and its persistent companion files. It includes the daily health data and workouts already saved locally, including stored tracks. It does not fetch new records from the watch, and the workout list filters do not affect the backup.

The Preview 5 APK was built and its signature checked for the existing Cloud Preview package. The Huawei FIT query fix was verified against the table schema; live watch sync and Google Drive authorization/upload still need end-to-end Android testing.

## Huawei account ID hotfix (version code 262)

The pre-pairing dialog now accepts 17- and 18-digit Huawei account IDs and preserves the full value, including leading zeros. Use the original account ID; do not shorten it or delete the device to try again. This change fixes the input check, not every cause of Bluetooth authentication failure.


## Huawei WATCH GT 5 series: automatic authentication retry

For a registered GT 5 or GT 5 Pro, the Bluetooth connection service retries normal
authentication once after an error or stall, with a fresh connection to the same
device. It does not remove the device, change the Huawei account ID, clear the app
database, or invoke first-time pairing. A second authentication failure is reported
instead of looping. Android and the watch still enforce their existing access and
pairing requirements. If Huawei Health has invalidated the existing pairing,
re-authentication may still be necessary. This change needs validation on a watch.

## Stable Cloud build and migration

The stable Cloud build uses `nodomain.freeyourgadget.gadgetbridge.cloud`.
It can coexist with earlier builds using `.cloudpreview` or with upstream Gadgetbridge.
Before switching, export a backup from the old app and import it into the new one;
keep the old installation until records are verified. A watch may need to be paired again.
Android Google Drive authorization must be configured for the new package and release
certificate, and users authorize their own accounts again.

```sh
./gradlew :app:testMainlineCloudUnitTest --tests '*.HuaweiAuthRetryTest' :app:assembleMainlineCloud
scripts/sign-cloud-apk.sh unsigned.apk signed.apk encrypted-keystore.p12 password-file
```

Pass the assembled APK in place of `unsigned.apk`. Keep the encrypted key backup and
unlock password outside the repository and have separate recovery custody. The signing
script refuses APKs for another package or another signing certificate. Do not upload
a test fixture, an unsigned APK, or a signing credential to a GitHub Release.
