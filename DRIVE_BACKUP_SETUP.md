# Google Drive backup: one-time setup

The Drive backup needs Google to recognise your app. There is no key or secret inside the code. Google checks the
app's **package name** and the **SHA-1 fingerprint of the key that signed the APK**. You register those once.

## 1. Google Cloud project
1. Open <https://console.cloud.google.com> and create a project (any name, e.g. "SkY Touch").
2. **APIs & Services → Library → Google Drive API → Enable.**

## 2. Consent screen
1. **APIs & Services → OAuth consent screen** (now called *Google Auth Platform*): user type **External**,
   app name "SkY Touch", your email.
2. **Data access / Scopes → Add:** `.../auth/drive.appdata` (and `email`). `drive.appdata` only reaches a hidden
   folder that belongs to this app, so Google treats it as a low-risk scope.
3. **Audience:** set the publishing status to **In production**. If you leave it on *Testing*, add your Google
   account as a test user, and expect Google to ask you to allow access again about every 7 days.

## 3. Android OAuth client (this is the part that ties it to your APK)
**Credentials → Create credentials → OAuth client ID → Application type: Android**

* Package name: `com.skytouch.sk`
* SHA-1: the fingerprint of the key that signs your APK:

```
# your release key
keytool -list -v -keystore my-upload-key.jks -alias upload

# the standard debug key (only if you also install debug builds)
keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android
```

Make one Android client per signing key. It can take a few minutes before Google accepts a new client.

## 4. GitHub builds: use your own signing key
If the GitHub build has no signing secrets, it signs with a throw-away debug key whose SHA-1 is different on every
build, and Google sign-in will fail ("not set up for this build"). Add these four repository secrets
(Settings → Secrets and variables → Actions) so every build uses the same key:

`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`

Note: Android will not update an installed app with an APK signed by a different key. Switching keys means
uninstalling first, which wipes settings, so export a backup file (or run a Drive backup) before switching.

## Using it
**Backup & Restore → Google Drive backup → switch on.** Pick your Google account and allow access.

* Any change to a setting is uploaded about 30 seconds later (waits for internet, retries by itself).
* **Back up now** uploads immediately. **Restore** replaces this phone's settings with the Drive copy and restarts the app.
* Turning it on with a backup from another phone already in Drive asks you whether to restore it or replace it.

## Troubleshooting
| Message | Fix |
|---|---|
| "not set up for this build of the app" | Package name or SHA-1 in step 3 does not match the APK you installed (see step 4). |
| "Google Drive API is not enabled" | Step 1.2. |
| "access has to be allowed again" | Turn the switch off and on. |
