---
name: deploy
description: Release a new version of kdtv (TV app and/or phone app) to family and friends - Google Play internal testing first, then the APK on omt.dresdell.com, then git. Only when Ken types /deploy.
disable-model-invocation: true
---

# /deploy - release kdtv

Ken types `/deploy` (maybe with "tv", "phone" or a short note). Do every step, in order.
Talk to Ken in short plain English; stop only where a step says "Ken".

## 0. What ships
- Look at what changed since the last "Release ..." commit on master (`git log`, `git diff`).
- Ship the TV app (`app/`) if anything under `app/` changed, the phone app (`android-app/`) if anything under `android-app/` changed. Ken can force one with "tv" or "phone".
- Write the release notes: 1-3 short plain sentences for a non-technical friend (same tone as the "notes" already in `../../OMT/data/version.json`).

## 1. Version
- In each shipped module's `build.gradle.kts`: `versionCode` +1, `versionName` +0.01 (TV 0.33 -> 0.34, phone 0.22 -> 0.23).
- Google Play refuses a versionCode it has already seen, so never reuse one.

## 2. Build (always with Android Studio's Java)
```
JAVA_HOME=/opt/android-studio/jbr ./gradlew assembleApkRelease bundlePlayRelease
```
The system JDK breaks this build (jlink error) - never use it here.
Outputs:
- TV  APK: `app/build/outputs/apk/apk/release/app-apk-release.apk`
- TV  Play: `app/build/outputs/bundle/playRelease/app-play-release.aab`
- Phone APK: `android-app/build/outputs/apk/apk/release/android-app-apk-release.apk`
- Phone Play: `android-app/build/outputs/bundle/playRelease/android-app-play-release.aab`

Check before going on: the Play `.aab` must NOT contain `REQUEST_INSTALL_PACKAGES`
(`unzip -p <aab> base/manifest/AndroidManifest.xml | grep -ac REQUEST_INSTALL` = 0). Google bans apps that install their own updates.

## 3. Google Play FIRST
Upload each shipped `.aab` to its app's **Internal testing** track in Play Console
(TV app = package `com.kdresdell.iptvtv`, phone app = `com.kdresdell.iptvtv.phone`), with the same release notes.
- Until the upload script exists: open Play Console in the browser, fill in what you can, and tell Ken exactly which file to drop where. Ken clicks the final "Start rollout".
- Wait until Play Console says the release is **available to internal testers** before step 4.
  Why: step 4 makes the "Update available" popup appear; the Play version's Update button sends people to Google Play, so Google must already have the new version.

## 4. APK server (omt.dresdell.com)
In `~/Documents/DEV/OMT/data/` (no restart needed):
- TV: copy the TV APK to `latest.apk`, then update `version.json` (`versionCode`, `versionName`, `notes`; keep `url`).
- Phone: copy the phone APK to `phone-latest.apk`, then update `phone-version.json` the same way.
Copy the APK before touching the version file, so the popup never points at an old file.

## 5. Git (Ken asked /deploy to do this part too)
- Branch from master: `release/tv-0.34` (or `release/phone-0.23`, or `release/tv-0.34-phone-0.23`).
- Commit with the same title style as the history:
  `Release TV 0.34 (versionCode 40) and phone 0.23: <short summary>`
- Push, open a PR with `gh`, squash-merge it, delete the branch, back to an up-to-date master.

## 6. Tell Ken
One short message: what shipped (TV/phone, version), the notes friends will see, and that the Play and APK versions are both live.
