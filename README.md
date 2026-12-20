# InstaDeck Suite — Android source

This project packages the supplied InstaDeck HTML app in an Android WebView and adds native Google Drive backup/restore, native biometric authentication, and a GitHub Actions APK build.

## Google Cloud OAuth setup (required for Drive)

1. Open [Google Cloud Console](https://console.cloud.google.com/) and create/select a project.
2. Enable **Google Drive API** for that project.
3. Configure **Google Auth Platform** / OAuth consent screen. Add the app name and support email. While the app is in Testing, add the Google accounts that will test it.
4. Create an OAuth client with application type **Android**.
   - Package name: `com.instadeck.suite`
   - SHA-1: the SHA-1 certificate fingerprint for the certificate that signs the APK you install.
5. Install that APK and use **Profile → Connect & Backup to Drive**. Google will ask the user to select an account and grant the `drive.file` permission.

This app uses Google Identity Services `AuthorizationClient` on Android and the narrow `drive.file` scope. It does not embed a client secret, does not store access tokens in local storage, and requests a fresh authorization result when the user starts a backup or restore. Backups are JSON files created by this app in the user's Drive; restore selects the latest file whose name starts with `instadeck_backup`. Device password/biometric credentials are intentionally excluded from backup files and remain local to each device.

### SHA-1 fingerprint notes

- For a local Android Studio debug build, run `./gradlew signingReport` (or use Android Studio's Gradle signingReport task) and register the `debug` SHA-1 in the Android OAuth client.
- GitHub-hosted runners generate a different debug signing key unless you configure a stable CI keystore. If you want Drive OAuth to work in the CI-built APK, add these GitHub repository Actions secrets:
  - `ANDROID_KEYSTORE_BASE64`: base64-encoded `.jks`/`.keystore` file
  - `ANDROID_KEYSTORE_PASSWORD`
  - `ANDROID_KEY_ALIAS`
  - `ANDROID_KEY_PASSWORD`
- Register the SHA-1 of that same CI keystore in Google Cloud under an Android OAuth client for package `com.instadeck.suite`. The workflow uses the stable key for its debug APK whenever `ANDROID_KEYSTORE_BASE64` is present. Without it, CI still builds an installable debug APK, but its generated debug certificate is not stable across fresh runners and must not be relied on for OAuth.

Do not commit a production keystore or passwords to the repository.

## GitHub Actions APK pipeline

The workflow is `.github/workflows/android.yml`. It runs on pushes to `main`/`master`, pull requests, and manual `workflow_dispatch` runs. It installs JDK 17 and Gradle 8.9, generates the Gradle wrapper (the supplied source had no wrapper JAR), builds `assembleDebug`, and uploads `app-debug.apk` as the `InstaDeckSuite-debug-apk` artifact for 30 days.

To download an APK: open the repository's **Actions** tab → select a successful **Android APK** run → download **InstaDeckSuite-debug-apk**.

## Local build

Open this folder in Android Studio and allow Gradle sync. Or, with Gradle 8.9 and JDK 17 installed:

```bash
gradle wrapper --gradle-version 8.9 --distribution-type bin
./gradlew assembleDebug
```

APK output: `app/build/outputs/apk/debug/app-debug.apk`.

## Project notes

- Package: `com.instadeck.suite`
- Minimum Android: API 28
- Compile/target SDK: 35
- Google Play services auth: `com.google.android.gms:play-services-auth:21.3.0`
- The HTML app remains in `app/src/main/assets/index.html`.
- Local JSON export/import remains available as an offline alternative to Drive.
