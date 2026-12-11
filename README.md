# SiteLock

Restricts web browsing to an allowlist, managed only from a computer over adb.

- Installs as **Sites**, a minimal browser that only loads allowlisted sites
  (a site includes its subdomains). Pages can still pull images/CDNs/fonts from
  anywhere; only navigation is restricted.
- As **device owner**, `lock` hides every other browser (Vanadium included) and blocks
  new users / Private Space / safe mode. Apps can still be installed and updated, but
  while locked any newly installed app is hidden as soon as it lands (by a background
  service) until you `allow` it; browsers are never allowed.
- Control is an adb-only broadcast receiver protected by the `DUMP` permission,
  which ordinary apps can't hold. `sitelock.sh` wraps it.

## Build

```
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleDebug
```

Signed with `../debug.keystore` so any machine can build updates.

## Setup (once)

```sh
adb install -t app/build/outputs/apk/debug/app-debug.apk   # -t: test-only app
./sitelock.sh add kcalvin.olio.lol
```

Android only allows a device owner to be set while the phone has **no accounts**.
Back up Signal (Settings → Chats → Backups) and WhatsApp, remove all accounts in
Settings → Passwords & accounts, then:

```sh
adb shell dpm set-device-owner dev.sitelock/.AdminReceiver
```

Re-add the Google account, and open Signal / WhatsApp / Aura so they recreate
theirs. Then:

```sh
./sitelock.sh lock
adb shell cmd role add-role-holder android.app.role.BROWSER dev.sitelock
```

## Day to day

```sh
./sitelock.sh status
./sitelock.sh add example.com
./sitelock.sh remove example.com
./sitelock.sh allow com.example.app   # use an app installed while locked
./sitelock.sh unlock    # unhide browsers and new apps; relocks by itself after 4h
./sitelock.sh unlock --expiry=30m   # or 2h, or never
./sitelock.sh lock      # relock now
./sitelock.sh org "Name"  # lock screen: "This device belongs to Name"
```

Updating SiteLock itself: `adb install -r -t ...` (works while locked).

## Removing it

`./sitelock.sh release`, or `adb shell dpm remove-active-admin dev.sitelock/.AdminReceiver`
(works because the app is test-only). Then uninstall normally.
