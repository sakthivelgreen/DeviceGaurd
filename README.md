# DeviceGuard MDM

**Author:** Sakthivel J
**Package:** `com.devguard.mdm` · **Version:** 3.3 (versionCode 8) · **Min Android:** 10 (API 29) · **Target/Compile:** Android 16 (API 36)
**Language:** Kotlin · **UI:** Android Views built in code (no XML layouts) with Material 3 components

DeviceGuard MDM is a single-phone Mobile Device Management app. It runs as Android **Device Owner**, which lets it block social media apps, put locked daily limits on apps, force a Private DNS website filter, control the Play Store and apps, lock down device settings and clean up bloatware. You manage the phone behind an admin PIN; no server is needed.

**PC-locked policies (3.0):** the **social media block** (every social app except WhatsApp and Snapchat) can't be changed in the app at all, not even with the PIN. The **Private DNS filter** can only be switched between the family filters (AdGuard Family, Cloudflare Family) there; turning it off or using a custom host needs the PC. The **site timer lock** (Digital Wellbeing's limits for sites in Chrome) is PC-only. **Daily app limits (3.1)** are set in the app, but once set the app can only make them stricter: removing a limit, raising it or giving extra time needs the PC. Only ADB commands from a PC do that (§0 J); **DeviceGuard Desktop** (`D:\Android\MDM_Desktop`) runs them from a window.

**Known issues and planned fixes:** kept locally in `ISSUES.md` (not in git; reference the issue ID, e.g. `B-01`, in commit messages)

---

## Contents

0. [Quick reference: install, Device Owner, update, uninstall](#0-quick-reference-install-device-owner-update-uninstall) (incl. **I. Reset a forgotten admin PIN** and **J. PC-only controls (ADB)**)
1. [Features](#1-features)
2. [Requirements](#2-requirements)
3. [Set up the build environment (from scratch)](#3-set-up-the-build-environment-from-scratch)
4. [Build, install, update](#4-build-install-update)
5. [Connect the phone with ADB](#5-connect-the-phone-with-adb)
6. [Provision Device Owner (factory reset)](#6-provision-device-owner-factory-reset)
7. [Using the app](#7-using-the-app)
8. [Recovery and escape hatches](#8-recovery-and-escape-hatches)
9. [Developer guide: architecture](#9-developer-guide-architecture)
10. [Developer guide: how to change things](#10-developer-guide-how-to-change-things)
11. [Android and vivo gotchas](#11-android-and-vivo-gotchas)
12. [Troubleshooting](#12-troubleshooting)
13. [Known limitations](#13-known-limitations)
14. [Change log](#14-change-log)

---

## 0. Quick reference: install, Device Owner, update, uninstall

All commands are run in **PowerShell on the PC**, **from the project root `D:\TV_CLEANUP\MDM_App`**. ADB is included in the project (`MDM_App\platform-tools`), so all paths are relative and the whole folder can be copied to another PC or drive. First go to the root and set the shortcuts:

```powershell
cd D:\TV_CLEANUP\MDM_App           # project root (change if you moved the folder)
$adb = ".\platform-tools\adb.exe"
$apk = ".\app\build\outputs\apk\debug\app-debug.apk"
& $adb devices        # phone must show as "device". If it's listed twice, add  -s <serial>  after & $adb
```

> Not built yet? Run `cd D:\TV_CLEANUP\MDM_App; .\gradlew.bat assembleDebug` first (§4).

### A. Install the app (as a normal app, no Device Owner)
Good for previewing the UI on any phone. Controls stay disabled ("Setup needed").
```powershell
& $adb install -t $apk
& $adb shell am start -n com.devguard.mdm/.MainActivity
```
`-t` is required because the app is built as `testOnly` (that's the ADB escape hatch, §8).

### B. Make it Device Owner (full control)
**Before you start:** the phone must have **0 accounts**, **only user 0** and **no owner**. This normally means a factory reset where you **skip all sign-ins** in setup (full walkthrough in §6).

1. Check the phone is ready:
   ```powershell
   & $adb shell pm list users                                  # must list ONLY user 0
   & $adb shell dumpsys account | Select-String "Accounts:"    # must be 0
   & $adb shell dpm list-owners                                # must say "no owners"
   ```
2. Install (if not already) and set Device Owner:
   ```powershell
   & $adb install -t $apk
   & $adb shell dpm set-device-owner com.devguard.mdm/.AdminReceiver
   ```
   ✅ Expected: `Success: Device owner set to package com.devguard.mdm/.AdminReceiver`
3. Verify:
   ```powershell
   & $adb shell dpm list-owners
   # → User 0: admin=com.devguard.mdm/.AdminReceiver,DeviceOwner,Affiliated
   ```
4. Two one-time grants (they survive app updates with `install -r`, but have to be run again after an uninstall or reset):
   ```powershell
   & $adb shell pm grant com.devguard.mdm android.permission.WRITE_SECURE_SETTINGS   # Private DNS: instant put-back + Wi-Fi fallback
   & $adb shell appops set com.devguard.mdm GET_USAGE_STATS allow                   # Screen time: REQUIRED for daily limits
   ```
   Without usage access the daily limits can't be counted, so **apps with a limit stay paused** until it's given (fail closed). Usage access can also be turned on in Settings → Usage access → DeviceGuard.
   Without `WRITE_SECURE_SETTINGS` the Private DNS lock still works through the Device Owner API (put back within about a minute), but the Wi-Fi fallback (§7 Websites) is off.
5. On the phone: open **DeviceGuard MDM** → create the **admin PIN**. The dashboard card turns blue: **"Device protected"**.
6. Now sign in to Google and other accounts and reinstall your apps, before turning on account/install restrictions.
7. The PC-locked policies are already on: social media block, Private DNS = the host stored on the phone (or AdGuard Family). Check them with `STATUS` (§0 J).

If step 2 fails, see §12 (errors such as *already some accounts* or *several users*).

### C. Check status at any time
```powershell
& $adb shell dpm list-owners                          # is it Device Owner?
& $adb shell pm list packages com.devguard.mdm        # is it installed?
& $adb shell dumpsys package com.devguard.mdm | Select-String "versionName"
```

### D. Update to a new build (keeps Device Owner and all settings)
```powershell
cd D:\TV_CLEANUP\MDM_App; .\gradlew.bat assembleDebug
& $adb install -t -r $apk
& $adb shell dpm list-owners                          # should still show DeviceOwner
```
- Turn off **Block all installs** in the app first if it's on.
- The new APK must be signed with the **same key**: `keys\deviceguard.keystore` via `keystore.properties` (§10.9). Keep both backed up.

### E. Remove Device Owner (keep the app installed)
Since 3.0 this is **PC-only**, like the other locked policies (otherwise the PIN alone would undo all of them). The in-app **Danger zone → Remove Device Owner (from the PC)** only shows the command. Pick one:
- **Release everything (recommended, any build):** undoes every restriction, unpauses and unhides apps, turns the social media block and Private DNS filter off (daily limits stop with Device Owner), then gives up ownership.
  ```powershell
  & $adb shell am broadcast -a com.devguard.mdm.RELEASE -n com.devguard.mdm/.AdbReceiver
  # → data="Device Owner removed: every policy was released. DeviceGuard can now be uninstalled."
  ```
- **Debug (`testOnly`) builds only**, if the app misbehaves:
  ```powershell
  & $adb shell dpm remove-active-admin com.devguard.mdm/.AdminReceiver
  ```
  ⚠️ This route **doesn't undo policies** the app set (paused/hidden apps, Private DNS). Prefer `RELEASE`, or re-enable things by hand afterwards.

> After removal, making it Device Owner again needs a phone with no accounts or extra users, which usually means another factory reset.

### F. Uninstall the app completely
Android won't uninstall an active Device Owner, so **remove Device Owner first (E)**, then:
```powershell
& $adb uninstall com.devguard.mdm
```
or on the phone: Settings → Apps → DeviceGuard MDM → Uninstall.

If uninstall says `DELETE_FAILED_DEVICE_POLICY_MANAGER`, Device Owner is still active; do step E first.

### G. Move to a new or another phone
1. Back up that phone and factory reset it (skip all sign-ins).
2. Turn on Developer options → USB debugging (and Install via USB on vivo), then connect ADB (§5).
3. Do **B** (install, set Device Owner, set the PIN).
4. Configure the policies again (the settings live on each phone, not on the PC). The PC-locked policies start with their defaults (§0 J).

### H. Lost access?
| Situation | Way out |
|---|---|
| Forgot PIN, have the **recovery code** | Lock screen → **Forgot PIN? → Use my recovery code** → enter `XXXX-XXXX-XXXX-XXXX` → create a new PIN |
| Forgot PIN, PC available | `& $adb shell am broadcast -a com.devguard.mdm.RESET_PIN -n com.devguard.mdm/.PinResetReceiver`, then open the app and create a new PIN (all protections stay on) |
| Forgot PIN, nothing else works but ADB does | **E** via ADB, then **F** |
| Forgot PIN **and** "Block Developer options & USB debugging" is on | Use the **recovery code**. If that's lost too: recovery-mode factory reset (power off → Power + Volume Up → Wipe data). With "Block factory reset" on, only the Android recovery menu works. |

### I. Reset a forgotten admin PIN

There are two ways. Both **only remove the PIN**: every protection, Device Owner and all data stay as they are.

**Option 1: Recovery code (on the phone, no PC)**
1. Open DeviceGuard → lock screen → **Forgot PIN?**
2. Tap **Use my recovery code**.
3. Enter the code you saved (`XXXX-XXXX-XXXX-XXXX`; dashes and capitals don't matter) → **Reset PIN**.
4. The app shows **Create admin PIN**. Set a new PIN.
5. A **new recovery code** is shown. Save it, because the old one no longer works.

**Option 2: ADB reset (from the PC)**
Needs: USB debugging on, phone connected, and this PC already allowed ("Allow USB debugging?").
```powershell
$adb = ".\platform-tools\adb.exe"
& $adb devices                     # phone must show as "device"
& $adb shell am broadcast -a com.devguard.mdm.RESET_PIN -n com.devguard.mdm/.PinResetReceiver
```
Expected output ends with: `result=0, data="DeviceGuard PIN cleared. Open the app on the phone to create a new PIN."`
Then open DeviceGuard on the phone → **Create admin PIN** → set a new PIN → save the new recovery code.

| | Recovery code | ADB reset |
|---|---|---|
| Needs | The saved code | PC + cable + USB debugging |
| Works if "Block Developer options & USB debugging" is on | ✅ | ❌ |
| Works if the code is lost | ❌ | ✅ |
| Removes protections or data | No | No |

Security: the ADB reset only accepts the ADB shell (the receiver requires the `DUMP` permission), so other apps can't trigger it. Wrong answers: after 5 wrong answers (PIN, recovery code or two-factor code, counted together) each further wrong answer waits 30 s, 1 min, 2 min … up to 1 hour; closing the app doesn't reset it.

### J. PC-only controls (ADB): social media, daily limits, Private DNS

The **social media block** and the **site timer lock** can't be changed on the phone (no switch, no PIN, not by a profile import). The **Private DNS filter** can only be switched between the family filters (AdGuard Family, Cloudflare Family) on the phone (Websites); off or a custom host is PC-only. **Daily limits** are added in the app (Screen time) and can only be made stricter there; removing, raising or extending them needs these commands. Neither goes into a profile export or import. They are broadcasts to `.AdbReceiver`, which requires the `DUMP` permission: only the ADB shell (and the system) holds it, so other apps on the phone can't send them. USB debugging must be on and this PC allowed. The phone answers on the last line as `data="…"`.

```powershell
$adb = ".\platform-tools\adb.exe"
$r   = "com.devguard.mdm/.AdbReceiver"
& $adb shell am broadcast -a com.devguard.mdm.STATUS -n $r                  # show everything
```

**Social media block** (on by default; blocks every app on the built-in list, §7 Social apps; WhatsApp and Snapchat are not on it):
```powershell
& $adb shell am broadcast -a com.devguard.mdm.SOCIAL_BLOCK_OFF -n $r        # DISABLE the whole block (paused social apps open again)
& $adb shell am broadcast -a com.devguard.mdm.SOCIAL_BLOCK_ON  -n $r        # ENABLE it again

# Unblock (allow) ONE app, by package name or Play Store link:
& $adb shell am broadcast -a com.devguard.mdm.SOCIAL_ALLOW -n $r --es pkg org.telegram.messenger   # Telegram
& $adb shell am broadcast -a com.devguard.mdm.SOCIAL_ALLOW -n $r --es pkg com.linkedin.android      # LinkedIn
# Block ONE app again (also works for apps that aren't on the list, e.g. Snapchat or WhatsApp):
& $adb shell am broadcast -a com.devguard.mdm.SOCIAL_BLOCK -n $r --es pkg org.telegram.messenger
```
An app that's installed when it gets blocked is **paused** (data kept); a blocked app that gets **installed** is removed at once.

**Blocked apps and Tor** (an app can be blocked on the phone too, but only these commands unblock it):
```powershell
& $adb shell am broadcast -a com.devguard.mdm.APP_BLOCK     -n $r --es pkg com.example.app   # package name or Play Store link; needn't be installed
& $adb shell am broadcast -a com.devguard.mdm.APP_UNBLOCK   -n $r --es pkg com.example.app
& $adb shell am broadcast -a com.devguard.mdm.TOR_BLOCK_OFF -n $r                            # Tor is blocked by default
& $adb shell am broadcast -a com.devguard.mdm.TOR_BLOCK_ON  -n $r
```
A blocked app on the phone is paused (data kept); one that gets installed is removed at once. Tor Browser, Orbot and Tor VPN are removed when installed; ones already there, and other apps that contain Tor's engine, are paused.

**Daily app limits** (3.1; set in the app under Screen time; reset at midnight). `STATUS` lists each limit with its package name:
```powershell
& $adb shell am broadcast -a com.devguard.mdm.LIMIT_REMOVE -n $r --es pkg com.google.android.youtube                 # REMOVE a limit
& $adb shell am broadcast -a com.devguard.mdm.LIMIT_SET    -n $r --es pkg com.google.android.youtube --ei minutes 90  # SET / RAISE / lower (1–1440)
& $adb shell am broadcast -a com.devguard.mdm.LIMIT_EXTRA  -n $r --es pkg com.google.android.youtube --ei minutes 30  # EXTRA TIME today
```
Extra time is added to today's limit and counted as time in the app, so it doesn't run out while the app is closed; it adds up if given twice. An app without a daily limit gets clock time instead (for schedules).

The Snapchat limit of 3.0 is gone: Snapchat has no limit unless you add one.

**Private DNS filter** (on by default: the host that was stored on the phone, otherwise AdGuard Family):
```powershell
& $adb shell am broadcast -a com.devguard.mdm.DNS_SET -n $r --es host family.adguard-dns.com     # ENABLE / change the filter
& $adb shell am broadcast -a com.devguard.mdm.DNS_SET -n $r --es host family.cloudflare-dns.com  # another filter
& $adb shell am broadcast -a com.devguard.mdm.DNS_OFF -n $r                                      # DISABLE (Private DNS → Automatic, unlocked)

# Wi-Fi fallback: on a Wi-Fi that blocks the filter's port 853, switch to Automatic there (on by default)
& $adb shell am broadcast -a com.devguard.mdm.DNS_FALLBACK_OFF -n $r       # DISABLE: filter on every network (such a Wi-Fi then has no internet)
& $adb shell am broadcast -a com.devguard.mdm.DNS_FALLBACK_ON  -n $r       # ENABLE again
```

**Site timer lock** (Digital Wellbeing's daily limits for sites in Chrome; off by default): while on, Digital Wellbeing's screens close as soon as they open, its data and Chrome's can't be cleared, and Chrome has no incognito mode. Needs usage access.
```powershell
& $adb shell am broadcast -a com.devguard.mdm.SITE_LOCK_ON  -n $r       # LOCK
& $adb shell am broadcast -a com.devguard.mdm.SITE_LOCK_OFF -n $r       # UNLOCK, to change a timer
```

**Remove Device Owner** (releases everything, §0 E):
```powershell
& $adb shell am broadcast -a com.devguard.mdm.RELEASE -n $r
```

| Feature | Enable | Disable |
|---|---|---|
| Social media block (all) | `SOCIAL_BLOCK_ON` | `SOCIAL_BLOCK_OFF` |
| One app | `SOCIAL_BLOCK --es pkg <package>` | `SOCIAL_ALLOW --es pkg <package>` |
| Block any app | app, or `APP_BLOCK --es pkg <package>` | `APP_UNBLOCK --es pkg <package>` |
| Tor block | `TOR_BLOCK_ON` | `TOR_BLOCK_OFF` |
| Daily limit (one app) | app, or `LIMIT_SET --es pkg <package> --ei minutes N` | `LIMIT_REMOVE --es pkg <package>` |
| Private DNS filter | `DNS_SET --es host <host>` | `DNS_OFF` |
| Wi-Fi fallback | `DNS_FALLBACK_ON` | `DNS_FALLBACK_OFF` |
| Site timer lock | `SITE_LOCK_ON` | `SITE_LOCK_OFF` |
| Device Owner | `dpm set-device-owner` (§0 B) | `RELEASE` |

Example `STATUS` answer:
```
Broadcast completed: result=0, data="DeviceGuard 3.1 (6) · Device Owner: yes
Social media block: ON · allowed: WhatsApp, Snapchat
  blocked apps on the phone (paused): LinkedIn, Telegram
Blocked apps: 1 · Tor block: ON
  com.example.app (Example) · paused
Daily limits: 2 · usage access: yes
  com.google.android.youtube (YouTube): 60 min/day · used today: 1 h 2 min · limit today: 90 min
  com.snapchat.android (Snapchat): 30 min/day · used today: 12 min
Private DNS: family.adguard-dns.com (locked) · Android now: family.adguard-dns.com · fallback: ON · WRITE_SECURE_SETTINGS: yes"
```
- Not Device Owner → every command except `STATUS` answers `DeviceGuard is not Device Owner, so nothing was changed.`
- With **Restrictions → Block Developer options & USB debugging** on, ADB is cut off, so these policies can't be changed until that switch is turned off in the app.
- No `data=` in the answer: see §12. Usually the phone (vivo and others) froze DeviceGuard in the background and held the broadcast: open DeviceGuard on the phone and send it again (DeviceGuard Desktop does this by itself).

---

## 1. Features

| Area | What you can do |
|---|---|
| **Dashboard** | Gradient status card (protected / setup needed) with pills (social block, app limits, DNS, restriction count) and rounded square tiles in 3 columns. **Manage:** Apps, Social apps, Websites, Screen time, Restrictions, Bloatware, Settings. **Quick actions:** Lock now, Reboot, Lock panel. **Danger zone** button. |
| **Social media block** 🔒 | Every social media app on the built-in list (Instagram, Facebook, Messenger, Threads, X, TikTok, Reddit, Pinterest, LinkedIn, Discord, Telegram, ShareChat, Moj, Josh…) is blocked; **WhatsApp and Snapchat are allowed**. A blocked app that gets installed is **uninstalled at once**; one that was already on the phone is **paused** (data kept). Changed **only over ADB** (§0 J). |
| **Block app** 🔒 | Any app, from Apps → tap it → Actions… → Block app, or by a pasted Play Store link even if it isn't installed. Only ADB unblocks it. |
| **Tor block** 🔒 | On by default: Tor Browser, Orbot, Tor VPN and apps that contain Tor's engine. Changed only over ADB. Not covered: apps inside Android's Private Space, and Tor built by hand in a terminal app. |
| **Daily limits** 🔒 | Set a daily limit for any app in Screen time (paused until midnight after that). In the app a limit can only be added or made shorter; only ADB removes or raises it or gives extra time. |
| **Website filter** 🔒 | Private DNS forced to a filtering resolver and locked; the host stored on the phone is used (AdGuard Family if none). Wi-Fi fallback for networks that block port 853. The phone can switch between the family filters (AdGuard Family, Cloudflare Family); off or a custom host **only over ADB**. |
| **Play Store** | **Allow** or **Hide** (icon removed, can't open). *Suspend is not possible on this phone: the Play Store is Android's required package verifier, which Android never lets anyone pause. The app explains this and offers Hide.* |
| **Install control** | **Approved apps only**: new installs are paused until you approve them (apps installed while the admin panel is unlocked are approved automatically). **Block all installs**: nothing can be installed, including over ADB. |
| **Per-app control** | For any app: Hidden, Suspended, Block uninstall, Approved, plus silent **Uninstall** for user-installed apps and per-app permissions. |
| **Device restrictions** | Camera, screenshots, factory reset, safe mode, add users, accounts, app settings, developer options/ADB, installs/uninstalls, sideloading, Wi-Fi, mobile network, hotspot, Bluetooth, VPN, USB file transfer, SD card, date/time, location, calls, SMS. (The Private DNS lock follows the filter automatically.) |
| **Bloatware** | Every built-in app rated **Safe / Caution / Keep / Unknown** in 2×2 tabs. **Per-app on/off switch**, restore, and copyable ADB "remove completely" command. PC script `tools\debloat.ps1` for bulk list/disable/remove/restore with an undo log. |
| **Screen time** | **Daily app limits** (app paused until midnight), **schedules** (pause apps at set times, e.g. study or bedtime), **temporary unlock** (+15/30/60 min, only for apps without a daily limit), **usage dashboard** (today + last 7 days). Needs one-time Usage access. |
| **Two-factor unlock** | PIN + 6-digit code from Zoho OneAuth or Google Authenticator (TOTP, offline). |
| **App permissions** | Per app and per permission group: let the user decide / always allow / always deny (location, camera, microphone, contacts, SMS…). |
| **Wi-Fi allowlist** | Only the listed Wi-Fi networks can be joined (Android 13+). |
| **System updates** | Phone default / install automatically / install at night / postpone 30 days. |
| **Profile backup** | Export your settings to a JSON file and import them again, e.g. after a reset. Secrets and the PC-locked policies aren't included. |
| **QR provisioning** | Set up another phone as Device Owner by scanning a QR code during setup, with no PC. |
| **Lock screen & branding** | "Managed by **Sakthivel J**" instead of "your organization", plus your own lock screen line and the message shown when something is blocked. The managed notice itself can't be hidden. |
| **App updates** | Silent auto-update from GitHub Releases (`build-<versionCode>` tags). `tools\release.ps1` builds and publishes. |
| **Device actions** | Lock now, reboot, factory reset; release Device Owner from the PC (§0 E). |
| **Self-protection** | The MDM can't be uninstalled, force-stopped or have its data cleared while it is Device Owner. Admin PIN of 6–12 digits (salted PBKDF2-SHA256, 100,000 rounds; no all-same or in-a-row PINs), 5-minute session, growing lockout: after 5 wrong answers (PIN, recovery code or two-factor code, counted together) each further wrong answer waits 30 s, 1 min, 2 min … up to 1 hour; closing the app doesn't reset it. |

---

## 2. Requirements

### To build
| Item | Required | Used here |
|---|---|---|
| OS | Windows 10/11 (also works on macOS/Linux with `./gradlew`) | Windows 11 Pro |
| JDK | **17 or newer** | JDK 21.0.12.1, `C:\Program Files\Java\jdk-21.0.12.1` |
| Android SDK | **Platform 36** + **Build-tools 36.0.0** | `D:\TV_CLEANUP\android-sdk` |
| Gradle | Wrapper included (no install needed) | 8.14.3 (wrapper) |
| Internet | First build downloads AGP, Kotlin and AndroidX (~300 MB, cached in `%USERPROFILE%\.gradle`) | — |
| IDE (optional) | Android Studio, or any editor (VS Code used) | — |

### Libraries (`app/build.gradle.kts`)
| Library | Version | Used for |
|---|---|---|
| Android Gradle Plugin | 8.11.1 | Build |
| Kotlin Android plugin | 2.1.21 | Language |
| `androidx.core:core-ktx` | 1.13.1 | Insets, text watchers |
| `androidx.appcompat:appcompat` | 1.7.0 | Base activity |
| `com.google.android.material:material` | 1.12.0 | Cards, switches, buttons, dialogs |
| `androidx.recyclerview:recyclerview` | 1.3.2 | App list |
| `com.google.zxing:core` | 3.5.3 | QR codes (authenticator setup, provisioning) |

### To run
| Item | Requirement |
|---|---|
| Phone | Android 10+ (tested on Android 16) |
| Device Owner | Phone must have **no accounts and no extra users** when provisioning, so a factory reset is usually needed (§6) |
| PC tools | ADB, included in the project: `platform-tools\adb.exe` (v37) |
| Phone settings | Developer options → USB debugging (and Wireless debugging for Wi-Fi ADB) |

---

## 3. Set up the build environment (from scratch)

Only needed on a new PC. On this PC everything is already installed.

```powershell
# 1. JDK 17+: install Temurin/Oracle JDK, then check
java -version

# 2. Android SDK command-line tools (no Android Studio needed)
mkdir D:\TV_CLEANUP\android-sdk\cmdline-tools
# Download https://dl.google.com/android/repository/commandlinetools-win-13114758_latest.zip
# Unzip it so that this path exists: D:\TV_CLEANUP\android-sdk\cmdline-tools\latest\bin\sdkmanager.bat

# 3. Accept licenses and install the platform and build tools
$sdk = "D:\TV_CLEANUP\android-sdk"
& "$sdk\cmdline-tools\latest\bin\sdkmanager.bat" --sdk_root=$sdk --licenses
& "$sdk\cmdline-tools\latest\bin\sdkmanager.bat" --sdk_root=$sdk "platforms;android-36" "build-tools;36.0.0"

# 4. Point the project at the SDK (already present in local.properties)
#    sdk.dir=D\:\\TV_CLEANUP\\android-sdk

# 5. ADB is already included in MDM_App\platform-tools. To update it: download "SDK Platform-Tools for Windows" and unzip it over MDM_App\platform-tools
```

> `local.properties` is machine-specific. On another PC, change `sdk.dir` to that PC's SDK path.

---

## 4. Build, install, update

```powershell
cd D:\TV_CLEANUP\MDM_App
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.12.1"   # only if JAVA_HOME isn't set
.\gradlew.bat assembleDebug
```
Output: `app\build\outputs\apk\debug\app-debug.apk` (about 12 MB)

**Install or update on the phone.** Device Owner and all settings are kept on update:
```powershell
$adb = ".\platform-tools\adb.exe"
& $adb devices                                   # if the phone is listed twice, add -s <serial> to each command
& $adb install -t -r app\build\outputs\apk\debug\app-debug.apk
& $adb shell am start -n com.devguard.mdm/.MainActivity
```

- `-t` is needed because the manifest sets `android:testOnly="true"` (see §8). `-r` replaces the installed app.
- If **Block all installs** is on, turn it off in the app first; it also blocks ADB installs.
- Useful while developing:
  ```powershell
  & $adb logcat -s AndroidRuntime:E               # crashes
  & $adb logcat -d -b crash | Select-String devguard
  & $adb shell dpm list-owners                    # confirm still Device Owner
  & $adb shell run-as com.devguard.mdm cat shared_prefs/policy.xml   # app settings (debug build only)
  ```

**Clean build:** `.\gradlew.bat clean assembleDebug`

**Unit tests** (pure logic: schedules, two-factor codes, blocked-app links, website names, PIN rules): `.\gradlew.bat testDebugUnitTest`. Report: `app\build\reports\tests\testDebugUnitTest\index.html`.

**R8:** release builds are shrunk and obfuscated (keep rules: `app\proguard-rules.pro`). To try the R8 build on the phone and keep the ADB escape hatch, build `.\gradlew.bat assembleDebug -PminifyDebug` and install it as above. `tools\release.ps1` also saves each release's R8 mapping as `dist\mapping-<version>.txt`: it turns that release's crash stack traces back into readable names, so back it up with the keystore.

**Maven Central is blocked on the development network** (`repo.maven.apache.org` answers 404). `settings.gradle.kts` lists Google's mirror of Maven Central first, so builds work there. Never run `--refresh-dependencies` with only Maven Central listed: Gradle then marks every cached library as missing and every build fails.

**Release build and publishing** (for QR provisioning and auto-update): raise `versionCode`/`versionName` in `app\build.gradle.kts`, then:
```powershell
cd D:\TV_CLEANUP\MDM_App\tools
.\release.ps1                                    # builds dist\DeviceGuard.apk (release, not testOnly)
$env:GITHUB_TOKEN = "github_pat_..."             # Contents: Read and write on the repo
.\release.ps1 -Upload -Notes "What's new"        # creates release build-<versionCode> with DeviceGuard.apk
```
Debug and release builds are signed with the **same key** (`keys\deviceguard.keystore`, described by `keystore.properties`; both git-ignored, §10.9), so either can update the other. Keep installing the **debug** build on the phone while developing: only it has the `testOnly` ADB escape hatch.

---

## 5. Connect the phone with ADB

The phone's IP address is in Settings → About → Status, or on the Wireless debugging screen (it can change after a reset).

**Wireless:**
1. Phone: Settings → Developer options → **Wireless debugging → ON**.
2. Tap **Pair device with pairing code**. Keep the dialog open and immediately run:
   ```powershell
   .\platform-tools\adb.exe pair <IP>:<PAIRING_PORT> <6-DIGIT-CODE>
   ```
   The code expires as soon as the dialog closes. Pairing is needed once per PC.
3. Connect with the port shown on the main Wireless debugging screen (it changes every time wireless debugging is toggled):
   ```powershell
   .\platform-tools\adb.exe connect <IP>:<PORT>
   ```
   `adb mdns services` lists the current pairing and connect ports.

**USB:** plug in the cable and accept **Allow USB debugging**.

> If `adb devices` shows the phone twice (e.g. `…cyUdef` and `…cyUdef (2)`), use `adb -s <serial> …`.

---

## 6. Provision Device Owner (factory reset)

Android only lets an app become **Device Owner** when the phone has **no accounts**, **no extra users/profiles** (Private Space, App Clone, Guest, work profile) and **no existing owner**. In practice that means a factory reset. Back up first: chats, authenticator apps (turn on sync or export the accounts), banking/UPI logins and MPINs, photos and files. Private Space is erased too.

1. **Factory reset:** Settings → System → Reset → Erase all data.
2. **Setup wizard:** Wi-Fi only. **Skip** Google sign-in, **skip** vivo account, **don't restore** anything.
3. **Developer options:** Settings → About phone → Software information → tap **Version** 7×.
4. Turn on **USB debugging**, **Wireless debugging** and **Install via USB** (vivo).
5. Connect ADB (§5), then check the phone is clean:
   ```powershell
   $adb = ".\platform-tools\adb.exe"
   & $adb shell pm list users                                  # only user 0
   & $adb shell dumpsys account | Select-String "Accounts:"    # 0
   & $adb shell dpm list-owners                                # no owners
   ```
6. Install and provision:
   ```powershell
   & $adb install -t .\app\build\outputs\apk\debug\app-debug.apk
   & $adb shell dpm set-device-owner com.devguard.mdm/.AdminReceiver
   & $adb shell dpm list-owners      # → admin=com.devguard.mdm/.AdminReceiver,DeviceOwner,Affiliated
   ```
7. Open the app and **create the admin PIN**.
8. **Then** add your Google account and reinstall your apps, before turning on any account or install restrictions.

---

## 7. Using the app

Open **DeviceGuard MDM** and enter the PIN. The session locks after 5 minutes of inactivity, or when you tap **Lock panel**.

### Admin PIN & recovery
- **Recovery code:** after setting the PIN, the app shows a one-time **recovery code** (`XXXX-XXXX-XXXX-XXXX`). Write it down and keep it off the phone. Only its hash is stored. A new code is made every time the PIN is set. If you don't have one yet, the dashboard shows a reminder card.
- **Forgot PIN?** (button on the lock screen):
  1. **Use my recovery code** → the PIN is cleared → create a new PIN (and you get a new recovery code).
  2. **Reset from the PC (ADB):** with USB debugging on, run `adb shell am broadcast -a com.devguard.mdm.RESET_PIN -n com.devguard.mdm/.PinResetReceiver`. Only the ADB shell can send this (the receiver is protected by the `DUMP` permission).
- Wrong answers: after 5 wrong answers (PIN, recovery code or two-factor code, counted together) each further wrong answer waits 30 s, 1 min, 2 min … up to 1 hour; closing the app doesn't reset it.
- Dashboard → **Settings** → Admin PIN & recovery: change PIN, create a new recovery code, PC reset help.
- **Two-factor unlock** (Settings): after the PIN, also enter the 6-digit code from Zoho OneAuth or Google Authenticator. Turn on → scan the QR → enter one code. The recovery code and the PC reset also turn two-factor off, in case the authenticator phone is lost.
- Resetting the PIN never turns any protection off.

### Dashboard
- **Status card:** blue "Device protected" when Device Owner, orange "Setup needed" otherwise. Pills show the social media block, the number of app limits, the DNS filter and the active restriction count.
- **Manage tiles:** Apps · Social apps · Websites · Screen time · Restrictions · Bloatware · Settings. 🔒 on a tile = PC-locked policy.
- **Quick actions:** Lock now · Reboot · Lock panel
- **Danger zone** (red button): Remove Device Owner (shows the PC command, §0 E) · Factory reset (type `WIPE`)

### Apps
- **Play Store tiles:** Allow / Suspend / Hide, with the current one highlighted. On this phone Suspend isn't allowed (see §11), so tapping it offers **Hide** instead.
- **Approved apps only:** everything installed when you switch it on counts as approved. Later installs are paused, and you approve them by tapping the app and ticking **Approved**. Apps you install within 5 minutes of entering the PIN are approved automatically.
- **Block all installs:** blocks every install.
- **Tap an app** for checkboxes: Hidden, Suspended, Block uninstall, Approved. **Actions…** → Permissions…, plus **Uninstall** (silent) for user apps or a link to **Bloatware** for system apps.
- **Blocked apps 🔒:** *Block by Play Store link* (paste a link or package name; the app needn't be installed), or tap an app → **Actions…** → **Block app**. Only the PC can unblock it (§0 J).
- Row tags: HIDDEN, SUSPENDED, NO-UNINSTALL, **BLOCKED (PC unlock only)**, **SOCIAL-BLOCKED** (paused by the social media block), **LIMIT-LOCKED** (has a daily limit, which only the PC removes), UNAPPROVED, system. Unticking *Suspended* on a social-blocked app only removes your own pause; the app says "Still paused by: Social media block".
- **Show system apps** includes built-in apps.

### Social apps (PC-locked)
Dashboard → **Social apps** (read-only). Every app on the built-in list in `SocialBlock.kt` is blocked; **WhatsApp and Snapchat are not on it** and stay allowed.

| Group | Apps on the list |
|---|---|
| Meta | Instagram, Instagram Lite, Threads, Facebook, Facebook Lite, Messenger, Messenger Lite |
| Short video / feeds | TikTok (3 variants), Likee, Lemon8, Moj, Josh, Chingari, MX TakaTak, Roposo, Triller-type apps are not listed |
| Networks / communities | X (Twitter), Reddit, Pinterest, LinkedIn, Tumblr, Quora, Bluesky, Mastodon, Koo, VK, ShareChat, BeReal, Yubo, Clubhouse |
| Chat with public channels | Telegram, Telegram (web version), Telegram X, Discord, WeChat, LINE, Kik, Hike |
| Live streaming | Bigo Live, Tango, Twitch |

- **Installing a blocked app** (Play Store, APK, anything): it's **uninstalled straight away**, with a "… is not allowed" notification. Android can't show "not allowed" inside the Play Store without managed Google Play.
- **A blocked app already on the phone** (when the block starts, after an update, a system app, or an app that was just unhidden) is **paused**: greyed out, can't be opened, its data is kept. Allowing it from the PC restores it as it was.
- The screen shows whether the block is on, the blocked apps on this phone, the current blocked list (without apps allowed from the PC) and the PC commands (tap to copy). It updates while open when the PC changes something.
- **Nothing can be changed on the phone.** Allow or block one app, or turn the whole block off, with the commands in §0 J. Any app (also one not on the list) can be blocked from the PC by package name.
- Updating from 2.x: social apps that are installed (e.g. Telegram, LinkedIn) are **paused, not deleted**.

### Websites
Dashboard → **Websites**: switch between the family filters (AdGuard Family, Cloudflare Family), and see the site timer lock. The screen updates by itself while open. 3.0 keeps **only the Private DNS filter**; the blocked-site list, quick-add presets, search keyword blocker, Chrome rules (incl. Allow only Chrome, SafeSites, SafeSearch, YouTube restricted, no incognito) and the filter guard were removed.

- **What it does:** forces the phone's Private DNS (DNS-over-TLS) to a filtering service and locks it. It works in every app and browser, incognito included.
- **Which filter:** on the first start of 3.0, DeviceGuard takes the Private DNS host **already stored on the phone** (Settings → Private DNS, even if Private DNS was off); if none is stored, **AdGuard Family**. After that it's switched between the family filters (AdGuard Family, Cloudflare Family) on the phone (*Choose the filter*), or set to any host or off from the PC (`DNS_SET` / `DNS_OFF`, §0 J). A `DNS_OFF` stays off until a filter is chosen.

  | Filter | Private DNS host | Blocks |
  |---|---|---|
  | Cloudflare Family | `family.cloudflare-dns.com` | Adult content and malware |
  | Cloudflare Security | `security.cloudflare-dns.com` | Malware |
  | AdGuard Family | `family.adguard-dns.com` | Adult content, ads, trackers; SafeSearch |
  | Any other | e.g. `dns.example.com` | Any DNS-over-TLS filter |

- **Lock:** if Private DNS is changed on the phone (also in vivo Settings, which ignores Android's lock restriction), it's put back with a "Private DNS is locked" notification: **at once** with the one-time `WRITE_SECURE_SETTINGS` grant (§0 B step 4), otherwise through the Device Owner API (usually within a minute). The "Lock Private DNS" restriction is set while a filter is set and isn't a switch in Restrictions any more.
- The screen shows the host set from the PC, what Android is using now, the lock state, the one-time grant command if it's missing, and the PC commands.

**Wi-Fi fallback (Smart DNS, on by default, PC switch `DNS_FALLBACK_ON/OFF`).** Some Wi-Fi networks, often office Wi-Fi, block the filter's secure DNS port **853**. With a strict Private DNS filter the internet then stops working there. DeviceGuard switches **Private DNS to Automatic on that Wi-Fi only**. On mobile data the filter is mandatory: it never switches to Automatic. No VPN is used. Needs the `WRITE_SECURE_SETTINGS` grant.

| Situation | What happens | Internet gap |
|---|---|---|
| Port 853 works (home Wi-Fi) | Normal Private DNS filter | none |
| A Wi-Fi network blocks 853 | Detected on connect (TLS test to the filter, 2–4 s, one retry) → Private DNS set to **Automatic** on that Wi-Fi | ~2–4 s, once |
| Same Wi-Fi again | Remembered → switches instantly, then re-checked in the background | ~0–2 s |
| While on Automatic on that Wi-Fi | Re-checked **every 3 minutes** and when the screen turns on; filter back as soon as it connects | none |
| **Wi-Fi turned off or disconnected** | `WIFI_STATE_CHANGED` / default network lost → the filter is **enforced at once** | none |
| **Mobile data** (or any non-Wi-Fi network) | Filter always enforced, never Automatic | none |

- A notification "Private DNS on Automatic" shows while a Wi-Fi network has it on Automatic; the Websites screen shows "Filter paused on this Wi-Fi".
- On such a network nothing filters websites (there are no Chrome rules any more). Turn the fallback off with `DNS_FALLBACK_OFF` if that matters more than internet on that Wi-Fi.
- Wi-Fi login pages (captive portals) are left alone until you've logged in.
- Setting a new filter with `DNS_SET` forgets the remembered networks.

### Restrictions
Switches grouped in cards. Recommended baseline: Block factory reset, Block safe mode, Block adding users, Block Private Space, Block app settings changes, Lock VPN settings. (There's no "Lock Private DNS" switch: it follows the PC-set filter.)
⚠️ **Block Developer options & USB debugging** cuts off ADB, so the PC-locked policies (§0 J) can't be changed until it's turned off here again.

### Bloatware
- **2×2 tabs:** 🟢 Safe · 🟠 Caution · 🔴 Keep · ⚪ Unknown, with app counts.
- **Each app has its own on/off switch** (ON = active, OFF = disabled by the MDM). Keep and Unknown apps ask for confirmation. There's no "disable all"; you choose app by app.
- **Tap the app's name** for details: Disable/Enable/Restore, plus copyable ADB commands for *remove completely* (`pm uninstall -k --user 0`), disable, enable and restore.
- Apps that vivo ships disabled (Meet, YouTube, i Music) show a greyed-out switch. Use the ADB enable command for those.

**PC script** (works even without Device Owner), run from `MDM_App\tools` (it uses `MDM_App\platform-tools\adb.exe` automatically):
```powershell
.\debloat.ps1 -Action list [-Category SAFE|CAUTION|KEEP]
.\debloat.ps1 -Action disable -Category SAFE          # asks you to type YES
.\debloat.ps1 -Action remove  -Package com.vivo.browser
.\debloat.ps1 -Action restore -Package com.vivo.browser
.\debloat.ps1 -Action restore -FromLog                # undo everything the script did
```
Bulk actions are allowed only for SAFE or CAUTION. Every change is logged in `tools\debloat-log.csv`.

### Screen time
Dashboard → **Screen time**. Needs Usage access (one-time, see §0 B); schedules work without it.
- **Today:** time per app with a progress bar against its limit; ⛔ = paused.
- **Daily limits 🔒 (PC-locked, 3.1):** *Add a daily limit* → pick an app → 15 min … 4 h (you confirm once). When the limit is reached the app is **paused until midnight** (Android's "app paused" screen) and a notification says why. Once set, a limit can only be **made shorter** in the app (tap it → *Make the limit shorter…*). **Removing it, raising it or extra time needs the PC:** `LIMIT_REMOVE` / `LIMIT_SET` / `LIMIT_EXTRA` (§0 J, or DeviceGuard Desktop → Time limits); tapping a limited app shows the commands. **Without usage access every limited app stays paused** (the time can't be counted, so it fails closed).
- **Extra time:** tap an app without a daily limit (e.g. one paused by a schedule) → *Allow 15/30 more minutes / 1 more hour*. For an app with a daily limit only the PC gives extra time.
- **Schedules:** *Add a schedule* → name, days, start and end time (overnight works, e.g. 22:00–06:00), apps to pause. Switch a schedule on/off, or tap *Edit* to change or delete it. (Websites in schedules were removed with the Chrome rules; old schedules keep their apps.)
- **Last 7 days:** total per day and the most-used apps of the week.
- **Automatic date & time stays on** while screen time has limits or schedules: limits count by the clock, so changing the date would reset them. If it's turned off, DeviceGuard turns it back on within seconds and shows a notification.
- Checked every minute while the screen is on, and on screen on. Apps paused by another feature (approved-apps mode) stay paused. Protected apps (launcher, keyboard, SMS, phone, core system) can't be limited.

### App permissions
Apps → tap an app → **Actions… → Permissions…** → each group the app asks for (Location, Camera, Microphone, Contacts, Phone, Call log, SMS, Photos & media, Calendar, Nearby devices, Body sensors, Notifications) → **Let the user decide / Always allow / Always deny**. "Always deny" also stops the user granting it in Settings. Android may refuse some changes for some apps (shown as a message).

### Wi-Fi allowlist & system updates
Restrictions → **Wi-Fi networks**: add the current network or one by name, then **Only allow these networks**. Other networks can't be joined. If the current Wi-Fi isn't in the list, you're asked before it disconnects. Seeing the current Wi-Fi name needs Location turned on.
Restrictions → **System updates**: phone default / install automatically / install at night (02:00–04:00) / postpone 30 days.

### Settings
Dashboard → **Settings**:
- **Admin PIN & recovery**, **Two-factor unlock** (above).
- **Lock screen & branding:** tap a text to change it (empty = hidden), or *Reset to defaults*. Defaults:
  | Text | Default | Where it shows |
  |---|---|---|
  | Organization name | Sakthivel J | Lock screen / quick settings / Settings: "This device is managed by Sakthivel J" |
  | Lock screen message | Managed by Sakthivel J | Extra line on the lock screen |
  | Message when something is blocked | Blocked by Sakthivel J | Pop-up when a blocked setting is tapped |
  | Device admin info | This phone is managed by Sakthivel J with DeviceGuard MDM. | Settings → Security → Device admin apps |
  Android always shows that a Device Owner manages the phone. Only these texts can change. They're applied at every start, after updates and after a profile import; lock screen changes show after the screen turns off and on.
- **Backup & restore profile:** *Export profile…* saves a `deviceguard-profile-YYYYMMDD.json` (restrictions, your hidden/suspended/uninstall-blocked apps, screen-time limits and schedules, Wi-Fi list, update policy, branding). *Import profile…* applies one. PIN, recovery code, authenticator secret and tokens are never exported, and the **PC-locked policies** (social media block, daily limits, Private DNS) are neither exported nor imported, so a profile can't change them. Settings of removed 2.x features in an old profile are ignored.
- **Set up another phone (QR code):** the APK link is filled in with the newest GitHub release (`https://github.com/sakthivelgreen/DeviceGaurd/releases/latest/download/DeviceGuard.apk`); add Wi-Fi if needed, then *Show QR*. On the new phone: welcome screen → tap 6 times → scan. Android downloads DeviceGuard, checks its signature and makes it Device Owner. Then set the PIN and import your profile. The QR code carries this app's signing-key fingerprint, so only your APK is accepted.
- **App updates:** repository (default `sakthivelgreen/DeviceGaurd`, public, so no token). The check uses github.com's `releases/latest` redirect, not GitHub's API (which allows only 60 calls an hour per network); only APKs signed with this app's key, newer than the installed version and matching the `build-<versionCode>` tag are installed. *Check for updates now*, or turn on *Check daily (auto-install)*. Updates install silently as Device Owner. Debug builds never install a release (the development phone keeps its ADB escape hatch).

---

## 8. Recovery and escape hatches

| Problem | Fix |
|---|---|
| Remove the MDM completely | PC: `adb shell am broadcast -a com.devguard.mdm.RELEASE -n com.devguard.mdm/.AdbReceiver` (§0 E), then uninstall normally. |
| Forgot the PIN | **Recovery code** (lock screen → Forgot PIN?) or **ADB reset** `adb shell am broadcast -a com.devguard.mdm.RESET_PIN -n com.devguard.mdm/.PinResetReceiver`. Both keep every protection. Step by step in §0 I. |
| App stuck / must remove it (ADB still on) | `adb shell dpm remove-active-admin com.devguard.mdm/.AdminReceiver` (works only because the app is `testOnly`), then `adb uninstall com.devguard.mdm`. |
| A bloatware app is needed again | Bloatware → switch ON / Restore, or `adb shell cmd package install-existing <pkg>` |
| A blocked social app is needed | PC: `SOCIAL_ALLOW --es pkg <package>` (§0 J) |
| A daily limit must go / be raised | PC: `LIMIT_REMOVE --es pkg <package>` or `LIMIT_SET --es pkg <package> --ei minutes N` (§0 J), or DeviceGuard Desktop → Time limits |
| Internet broken by the DNS filter | PC: `DNS_OFF` (§0 J), or `DNS_SET` with another host |
| ADB was blocked by the "Developer options" restriction | Turn it off in the app (Restrictions). Without the PIN, only a factory reset helps. |

> **Keep `testOnly="true"` while developing.** It is the ADB escape hatch. Release builds don't have it; there the way out is `RELEASE` over ADB (or a factory reset).

---

## 9. Developer guide: architecture

### 9.1 Project layout
```
MDM_App/
├── README.md                  ← this file
├── ISSUES.md                  ← local issue tracker (git-ignored): bugs, security, cleanup, DRY, architecture
├── build.gradle.kts           ← root: plugin versions (AGP, Kotlin)
├── settings.gradle.kts        ← repositories, module list
├── gradle.properties          ← JVM args, AndroidX flags
├── local.properties           ← sdk.dir (machine-specific)
├── gradlew(.bat), gradle/     ← Gradle wrapper 8.14.3
├── .gitignore                 ← build outputs, dist/, local.properties, keys/ and keystore.properties are not committed
├── keys/deviceguard.keystore  ← signing key (NOT in git; back it up with keystore.properties)
├── keystore.properties        ← keystore path + password (NOT in git)
├── platform-tools/            ← ADB (adb.exe v37 + DLLs), bundled so every command uses .\platform-tools\adb.exe
├── tools/
│   ├── debloat.ps1            ← PC bloatware tool (reads app/src/main/assets/bloat.csv)
│   ├── release.ps1            ← build release APK (+ publish GitHub release build-<versionCode>)
│   └── debloat-log.csv        ← created by the script (undo log)
└── app/
    ├── build.gradle.kts       ← SDK levels, version, dependencies
    └── src/main/
        ├── AndroidManifest.xml
        ├── assets/bloat.csv   ← bloatware catalogue (shared by app + script)
        ├── res/
        │   ├── drawable/      ← ic_*.xml Material icons (white, tinted in code), launcher foreground
        │   ├── mipmap-anydpi-v26/ic_launcher.xml   ← adaptive icon
        │   ├── values/strings.xml                  ← app_name, author
        │   ├── values/themes.xml, values-night/    ← Material 3 DayNight theme, brand colour
        │   └── xml/device_admin.xml                ← device-admin policies
        └── java/com/devguard/mdm/
            ├── MainActivity.kt          PIN gate (setup/login) + tile dashboard + danger zone
            ├── AppsActivity.kt          Play Store tiles, install policy, RecyclerView app list, per-app dialog, uninstall
            ├── SocialActivity.kt        Social apps screen (read-only: status, blocked/allowed lists, PC commands)
            ├── WebActivity.kt           Websites screen (switch family filters; Private DNS state, site timer lock, PC commands)
            ├── RestrictionsActivity.kt  Restriction switches (from RESTRICTION_GROUPS)
            ├── BloatActivity.kt         Bloatware tabs + per-app switches
            ├── AboutActivity.kt         App info and author
            ├── Mdm.kt                   AdminReceiver, RESTRICTION_GROUPS, Mdm (DevicePolicyManager wrapper), releaseAll()
            ├── AdbReceiver.kt           PC-only controls (DUMP-protected broadcasts): social block, daily limits, DNS, release, status
            ├── AppBlock.kt              Block app (PC-only unblock) and the Tor block: lists, Tor detection, sweep(), onInstalled()
            ├── SocialBlock.kt           Social media block: built-in list, PC allow/block lists, sweep(), onInstalled()
            ├── Legacy.kt                One-time cleanup of removed 2.x features on update (Chrome policies, hidden browsers, kiosk, old keys)
            ├── PrivateDns.kt            Private DNS filter: seed from the phone's stored host, apply(), direct write, enforce() lock
            ├── SmartDns.kt              Falls back to Automatic on networks that block port 853; DoT test
            ├── Approval.kt              Approved-apps-only mode
            ├── Bloat.kt                 BloatCat, bloat.csv loader, app state, ADB command builders
            ├── Services.kt              GuardService (install watcher, network/settings observers), BootReceiver
            ├── Prefs.kt                 SharedPreferences store, PIN + recovery-code hashing, Session (timeout/lockout)
            ├── PinResetReceiver.kt      ADB-only forgotten-PIN reset (protected by DUMP permission)
            ├── AppControl.kt            Protected-app check (never pause DeviceGuard, launcher, dialer…), silent uninstall
            ├── Notify.kt                Notification channels + helper; InstallResultReceiver (uninstall/update failures)
            ├── Secrets.kt               Encrypts the two-factor secret (Android Keystore, AES-256-GCM)
            ├── Holds.kt                 Who wants each app paused/hidden (manual, approval, screen time, social block); applies the combined result
            ├── ScreenTime.kt            PC-locked daily limits, schedules, temporary unlock, usage queries, engine (evaluate)
            ├── ScreenTimeActivity.kt    Screen time screen + schedule editor
            ├── Totp.kt                  Two-factor TOTP (RFC 6238) + QR bitmap helper (zxing)
            ├── DeviceGuardApp.kt        Application: one-time setup at process start (notification channels)
            ├── Apps.kt                  Installed apps, cached names, background icon loading (one place for all screens)
            ├── AdminUi.kt               Shared dialogs: recovery code, PC reset, change PIN, TOTP prompt/setup
            ├── SettingsActivity.kt      PIN/2FA, profile export/import, provisioning QR, app updates
            ├── Device.kt                Wi-Fi allowlist, system update policy, per-app permissions, provisioning JSON
            ├── Branding.kt              Organization name, lock screen message, support messages (defaults: Sakthivel J)
            ├── Profile.kt               Policy profile export/import (JSON)
            ├── Updater.kt               GitHub Releases auto-update (silent PackageInstaller install)
            └── Ui.kt                    UI kit: pages, cards, tiles, tabs, switches, dialogs, palette
```

### 9.2 How the pieces fit

```
                 ┌────────── MainActivity (PIN gate → dashboard tiles) ──────────┐
                 │                                                                │
   AppsActivity  SocialActivity  WebActivity  ScreenTimeActivity  RestrictionsActivity  BloatActivity
        │             │  (read-only)  │ (read-only)     │                  │                 │
        └─────────────┴───────────────┴──────┬──────────┴──────────────────┴─────────────────┘
                                             ▼
     SocialBlock · ScreenTime · PrivateDns · SmartDns · Approval · Holds · Bloat.kt
                 ▲                           ▼
   AdbReceiver ──┘ (PC only)     Mdm.kt  →  android.app.admin.DevicePolicyManager (as Device Owner)
                                             │
     Prefs.kt (state we must remember)          Services.kt
     - PIN hash, Session                        - GuardService : foreground service
     - PC-locked keys (social lists,                PACKAGE_ADDED → SocialBlock.onInstalled / Approval.onInstalled
       daily limits, DNS host)                      settings observer → PrivateDns.enforce
     - approved list, schedules, flags              network callback → SmartDns
                                                    TIME_TICK / SCREEN_ON → ScreenTime.evaluate, enforce
                                                - BootReceiver : re-applies baseline, restarts watchers
```

- **DevicePolicyManager stores most policies itself** (restrictions, hidden/suspended apps, Private DNS). Screens read the live state from `Mdm` and don't cache it.
- **Prefs** stores only what DPM doesn't: PIN, the social allow/block lists, the daily limits, the DNS host, approved apps, schedules and feature flags. The PC-locked keys (`Prefs.ADB_ONLY_KEYS`) are written only by `AdbReceiver` and never exported or imported.
- **The Social apps screen is read-only, and Websites only switches between the family filters** (`PrivateDns.switchTo`). Everything else about these policies changes only through `AdbReceiver`, which is exported but protected by `android.permission.DUMP` (granted to the ADB shell, not to apps). Every action except `STATUS` needs Device Owner; the answer goes back as the broadcast's result data (`adb` prints `data="…"`).
- **GuardService** runs only while it's needed (`GuardService.needed()` = social block on, approval mode, screen time, a DNS filter set, the Wi-Fi fallback active, or auto-update). Call `GuardService.refresh(ctx)` after changing any of them.
- **Updating from 2.x:** `Mdm.ensureBaseline()` runs `Legacy.cleanup()`, which removes the old Chrome policies, unhides browsers and blocklist apps hidden by removed features (unless another feature still holds them), clears kiosk/lock task and deletes the old settings, once.

### 9.3 Key components (where to look)

| Need | File → symbol |
|---|---|
| Any DPM call | `Mdm.kt` → `class Mdm` (`setHidden`, `setSuspended`, `setRestriction`, `isOwner`…) |
| Restriction switches | `Mdm.kt` → `RESTRICTION_GROUPS` |
| Undo everything | `Mdm.kt` → `releaseAll()` |
| Auto-switch on blocking networks | `SmartDns.kt` → `SmartDns` (`check`, `enterFallback` = Private DNS → Automatic, `exitFallback`, `bootstrap`, `dotReachable`); network watcher in `GuardService` (`registerDefaultNetworkCallback`). |
| PIN recovery | `Prefs.kt` → `newRecoveryCode/checkRecovery/clearPin`, `Session.tryRecovery`; `MainActivity` → `forgotPin`, `showRecoveryCode`, `securityMenu`; `PinResetReceiver.kt` (ADB reset) |
| Private DNS filter | `PrivateDns.kt` → `PrivateDns` (`ensureDefault()` seeds from the phone's stored host once, `apply()` does a network check so run it off the main thread, `enforce()` puts it back) |
| PC-only commands | `AdbReceiver.kt` → `AdbReceiver` (`onReceive` action switch, `status()`, `command()` builds the copyable command lines); actions listed in `AndroidManifest.xml` |
| Social media block | `SocialBlock.kt` → `SocialBlock` (`APPS`, `blockedSet()`, `sweep()`, `onInstalled()`, `allow()/block()/setEnabled()`) |
| Daily limits (PC-locked) | `ScreenTime.kt` → `appMayChange()`, `setLimit(fromPc)`, `allowFor(fromPc)`; `evaluate()` fails closed without usage access; `AdbReceiver` `LIMIT_*` |
| Approved-apps mode | `Approval.kt` → `Approval` |
| 2.x cleanup on update | `Legacy.kt` → `Legacy.cleanup()`, `Legacy.KEYS` |
| Bloat list and logic | `assets/bloat.csv`, `Bloat.kt` |
| PIN and session | `Prefs.kt` → `Prefs.setPin/checkPin`, `Session` |
| Page and widget builders | `Ui.kt` |

### 9.4 UI kit (`Ui.kt`)
All screens are built in code with these helpers. They keep the look consistent and handle insets, scroll and theming.

| Helper | What it makes |
|---|---|
| `scrollPage(title, back, subtitle, keepScroll) { … }` | Full page: header, scroll view, system-bar padding; **keeps the scroll position** on re-render |
| `setPage(view)` | Content with system-bar/IME padding (re-applies insets on every render) |
| `pageHeader(activity, title, subtitle, back)` | 26sp title and optional rounded back button |
| `card(title) { … }` | Rounded surface card (22dp radius) |
| `section(text)` | Section heading |
| `tileGrid(tiles, columns = 3)` | Rounded **square** tiles (`SquareCard`), icon box, label, sub-label |
| `tabGrid(tabs, selected, columns = 2)` | Compact rounded tabs; the selected one gets a coloured border |
| `statusCard(ok, headline, detail, pills)` | Gradient hero card with pills |
| `switchRow(title, sub, checked, enabled) { sw, on -> Boolean }` | Title, subtitle and `MaterialSwitch`; returning `false` reverts the switch |
| `button(label, outlined)` / `materialButton()` | Material buttons |
| `confirm()`, `askPin()`, `pinField()`, `padded()` | Dialogs and inputs |
| `act { }` | Runs code and shows any exception as a toast instead of crashing |
| `EditText.keepText(key)` | Marks an on-page text field so typed text, cursor and focus survive a page redraw |
| `inBackground(work) { result -> }` | Runs slow work (many system calls, files) off the main thread, then hands the result back on the main thread only if the screen is still open; errors become a toast |
| `Palette` | Brand colours: BLUE, GREEN, PURPLE, ORANGE, TEAL, PINK, INDIGO, SLATE, RED |
| `BaseActivity` | Sends you back to the PIN screen if the session expired; extends the session on touch |

**Pattern for a screen:** `onResume()` → `render()` → `scrollPage { … }`. After any change, call `render()` again; scroll position and insets are preserved automatically.

**Keep system calls off the main thread.** Every `Mdm` / `DevicePolicyManager` / `PackageManager` question is a call into Android's system process. In `render()`, read each value once (`val owner = m.isOwner`, `val rs = m.restrictions()`), never per row or per switch. Anything that loops over installed apps goes through `inBackground` (Apps list status, export, release).

---

## 10. Developer guide: how to change things

### 10.1 Add a device restriction
Add a line to the right group in `Mdm.kt → RESTRICTION_GROUPS`:
```kotlin
Restriction(UserManager.DISALLOW_CONFIG_SCREEN_TIMEOUT, "Lock screen timeout", "Optional note"),
```
It appears automatically on the Restrictions screen, in the dashboard count, and in `releaseAll()`. Use `danger = true` to require a confirmation.

### 10.2 Add or recategorise bloatware
Edit `app/src/main/assets/bloat.csv` (`package,category,name,note`, where category is `SAFE`, `CAUTION` or `KEEP`). The note may contain commas; the first three fields may not. Both the app and `tools\debloat.ps1` use it. To list the phone's built-in packages: `adb shell pm list packages -s`.

### 10.3 Add an app to the social media block list
`SocialBlock.kt → SocialBlock.APPS`: `"com.example.app" to "Name",`. Never add WhatsApp or Snapchat (a unit test checks that). Installed copies are paused at the next sweep (service start, or any PC change). For one phone only, block it from the PC instead: `SOCIAL_BLOCK --es pkg com.example.app`.

### 10.4 Add a Private DNS provider name
`PrivateDns.kt → PrivateDns.PROVIDERS` (only names the host on the screens; any DNS-over-TLS host on port 853 works with `DNS_SET`).

### 10.5 Add a PC-only command
1. Add the action to `AdbReceiver.onReceive` (check `Mdm(c).isOwner` first, return a one-line answer).
2. Add the action to the receiver's `<intent-filter>` in `AndroidManifest.xml` too, so the manifest lists every command (the commands are explicit broadcasts with `-n`).
3. Keep its state keys in `Prefs.ADB_ONLY_KEYS` so profiles can't change it, show it read-only on its screen with `commandRow(...)`, and document it in §0 J.

### 10.6 Add a new screen
1. Create `XyzActivity : BaseActivity()` with `onResume { if (!isFinishing) render() }` and `render() = scrollPage("Title", back = true) { card("…") { … } }`.
2. Register it in `AndroidManifest.xml`: `<activity android:name=".XyzActivity" android:exported="false" />`.
3. Add a `Tile(...)` in `MainActivity.dashboard()`, in the **Manage** grid. Keep tile counts a multiple of 3 so the grid stays even.

### 10.7 Add an icon
Create `res/drawable/ic_name.xml` as a 24dp vector with a white fill (copy any `ic_*.xml`; Material icon path data works). Tiles tint it automatically.

### 10.8 Change look and behaviour
| What | Where |
|---|---|
| App name / author | `res/values/strings.xml` (`app_name`, `author`) |
| Brand colour | `res/values/themes.xml` (`brand`, `colorPrimary`) and `Ui.kt → Palette` |
| Tile/card roundness | `Ui.kt`: `tileView` radius 24dp, `card` 22dp, `tabView` 18dp |
| Grid columns | `tileGrid(…, columns = 3)` |
| PIN timeout / lockout | `Prefs.kt → Session` (`TIMEOUT_MS`, `FREE_TRIES`, `BASE_LOCK_MS`, `MAX_LOCK_MS`); PIN length `Prefs.PIN_MIN` / `PIN_MAX` |
| Launcher icon | `res/drawable/ic_launcher_fg.xml`, `res/values/themes.xml → icon_bg` |

### 10.9 Version bump and release build
1. In `app/build.gradle.kts`, increase `versionCode` (it must go up for every update) and `versionName`.
2. **Signing key (already set up, 2026-11-23).** Every build (debug and release) is signed with ONE key:

   | File | Where | In git? |
   |---|---|---|
   | `deviceguard.keystore` (PKCS12, alias `androiddebugkey`) | `MDM_App\keys\` | ❌ git-ignored (`keys/`) |
   | `keystore.properties` (path + password) | `MDM_App\` root | ❌ git-ignored |

   Certificate SHA-256: `E8:92:FC:E3:C9:4D:1E:D0:2A:39:25:2A:E6:8D:EE:17:EF:2D:59:31:FE:38:22:53:4A:90:FE:4A:88:4C:DE:E2`. That's the key of the app installed on the phone, originally the PC's debug key, now with its own strong password. `app/build.gradle.kts` reads `keystore.properties`; without it, builds fall back to `%USERPROFILE%\.android\debug.keystore` (same key, password `android`).

   ⚠️ **Never generate a new key for this app.** Android only installs updates signed with the same key. A different key means uninstalling, releasing Device Owner, and setting it up again (no accounts on the phone, in practice a factory reset). **Keep both files backed up together** in at least two places off this PC.

   **Restore on a new PC:** copy `deviceguard.keystore` to `MDM_App\keys\` (`storeFile=keys/deviceguard.keystore` is relative to `MDM_App`; an absolute path also works), copy `keystore.properties` to the `MDM_App` root, build, then check:
   ```powershell
   & "D:\TV_CLEANUP\android-sdk\build-tools\36.0.0\apksigner.bat" verify --print-certs app\build\outputs\apk\release\app-release.apk
   ```
   The SHA-256 must start with `e892fce3`. If an install fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, you're using the wrong key: stop, don't uninstall the app on the phone.
3. `testOnly="true"` stays on for debug builds (ADB escape hatch, §8). Release builds have it off.

### 10.10 Test checklist after a change
- [ ] `.\gradlew.bat assembleDebug` succeeds
- [ ] `adb install -t -r …` succeeds and `dpm list-owners` still shows DeviceOwner
- [ ] PIN screen → dashboard; go into each section and back (title must not overlap the status bar)
- [ ] Toggle a switch far down a list (the page must not jump to the top)
- [ ] `adb logcat -d -b crash | Select-String devguard` is empty
- [ ] Update this README (features, layout, change log)

---

## 11. Android and vivo gotchas

| Gotcha | Explanation / how the code handles it |
|---|---|
| **Play Store can't be suspended** | On Google phones `com.android.vending` is the *required package verifier*; Android rejects suspending it (`dumpsys package` → `Verifiers: Required: com.android.vending`). The app offers **Hide** instead. |
| **No "admin blocked" message in the Play Store** | Needs managed Google Play (EMM), which custom DPCs can't register for, so `SocialBlock` uninstalls blocked apps right after install. |
| **Edge-to-edge (target SDK 36)** | Android draws behind the status bar. `setPage()` pads by the system-bar insets and **re-applies them on every re-render**; otherwise the title overlaps the status bar when coming back to a screen. |
| **Scroll jumping to the top** | Re-rendering builds a new ScrollView. `scrollPage()` copies the old `scrollY` and blocks auto-focus on text fields. The Apps RecyclerView updates only the changed row. |
| **`setGlobalPrivateDnsModeSpecifiedHost` blocks** | It tests the host over the network, so it's called on a background thread. |
| **System calls are slow on the main thread** | Each DPM/PackageManager call crosses into the system process. The dashboard, Restrictions page and Apps rows read each value once per render; loops over all ~400 packages (Apps status, export, release) run in `inBackground` (P-01). |
| **Maven Central blocked on the development network** | `repo.maven.apache.org` answers 404 (Cloudflare, `Retry-After`). `settings.gradle.kts` lists Google's mirror (`maven-central.storage-download.googleapis.com/maven2`) before `mavenCentral()` for plugins and libraries. |
| **Implicit broadcasts** | `PACKAGE_ADDED` can't be received by a manifest receiver, so `GuardService` (foreground, `specialUse`) registers it at runtime. |
| **"Unaffiliated users" error (Private DNS filter)** | Phone-wide policies such as Private DNS need **every user to be affiliated** with the Device Owner. Private Space can never be affiliated (Android doesn't allow an admin inside it), so the app can't set Private DNS while it exists. **Workaround that keeps Private Space:** grant `WRITE_SECURE_SETTINGS` (§0 B step 4); DeviceGuard then writes Private DNS directly instead of through the Device Owner API. Check users with `adb shell pm list users`. |
| **vivo ignores "Lock Private DNS"** | The restriction is applied (`dumpsys device_policy` shows `disallow_config_private_dns = true`), but vivo's custom Private DNS screen doesn't check it. Fix: `WRITE_SECURE_SETTINGS` granted over ADB. `GuardService` watches `private_dns_mode`/`private_dns_specifier` with a `ContentObserver` and restores the chosen host (`PrivateDns.enforce`). |
| **"Lock Private DNS" also blocks DeviceGuard** | While `DISALLOW_CONFIG_PRIVATE_DNS` is on, Android's SettingsProvider **silently ignores** writes to `private_dns_*` from every app and from `adb shell settings put` (only the system Settings app is exempt, which is how vivo Settings can switch it off). `PrivateDns.write()` lifts the restriction for a moment, writes, reads it back to check, and re-applies it. To change Private DNS from the PC use `DNS_SET` / `DNS_OFF` (§0 J), not `settings put`. |
| **Secrets are encrypted** | The two-factor secret is stored as `enc1:…` (AES-256-GCM, key in the Android Keystore, never exportable). Read/write them only through `Secrets.get` / `Secrets.put`. Wiping the app's data deletes the Keystore key, so these must be entered again. Profile export never includes them. |
| **One paused/hidden flag, many features** | Android has a single suspended flag and a single hidden flag per app, but manual Apps controls, Approved apps only, Screen time and the social media block all use them. `Holds.kt` keeps one list per feature; an app stays paused/hidden while any list has it. Always change pause/hide through `Holds.set(...)`, never `Mdm.setSuspended/setHidden` directly. |
| **Unhiding an app looks like an install** | Android sends `PACKAGE_ADDED` when a hidden app is unhidden. `Holds` notes each unhide (`noteUnhide`, 10 s window) and `SocialBlock.onInstalled` pauses such an app instead of uninstalling it. |
| **PC-only broadcasts** | `AdbReceiver` is exported with `android:permission="android.permission.DUMP"`: the ADB shell holds DUMP, normal apps can't get it. Use an explicit component (`-n com.devguard.mdm/.AdbReceiver`). Work runs on a background thread with `goAsync()`, so the answer may take a second (DNS_SET tests the host). |
| **Networks that block port 853** | Strict Private DNS has no fallback, so the internet dies. `SmartDns` tests 853 with bootstrap IPs (no DNS needed) and switches Private DNS to Automatic on that network. The earlier VPN/DoH backup was removed because many apps failed to open through the VPN. |
| **testOnly per build type** | The manifest uses `android:testOnly="${testOnly}"`: `true` for debug (ADB escape hatch), `false` for release (needed for QR provisioning and auto-update, because Android refuses to install testOnly APKs there). |
| **Usage access is ADB/Settings only** | Device Owner can't grant itself usage access: `appops set com.devguard.mdm GET_USAGE_STATS allow` (one-time). Without it the daily limits fail closed (limited apps stay paused). |
| **Public GitHub repo** | The auto-updater and QR provisioning download releases without a token. Publishing (`tools\release.ps1 -Upload`) still needs your write token, kept on the PC; a release can't install on the phone unless it's signed with your keystore. |
| **Payment apps vs accessibility** | Banking and payment apps refuse to open while a third-party accessibility service is on, so DeviceGuard has none (and removes an old one on update). |
| **Duplicate ADB device entries** | Wireless debugging can list the phone twice; use `adb -s <serial>`. |
| **vivo account / App Clone / Private Space** | These count as accounts/users and block `set-device-owner`. Skip them in setup. |
| **vivo "Install via USB"** | Needed for `adb install` on vivo. |
| **System apps can't be uninstalled** | The social media block **pauses** them and Bloatware **hides** them instead; full removal for user 0 is ADB-only (`pm uninstall -k --user 0`). |

---

## 12. Troubleshooting

### `dpm set-device-owner` errors
| Error | Fix |
|---|---|
| `…already some accounts on the device` | Remove the account in Settings → Accounts, or reset and skip sign-in. |
| `…already several users on the device` | Remove Private Space, App Clone, Guest or the work profile, or reset. |
| `…device owner is already set` | Already done; check `dpm list-owners`. |
| `Unknown admin` | The APK isn't installed; run `adb install -t` first. |

### Other
| Symptom | Fix |
|---|---|
| `adb: more than one device/emulator` | `adb devices`, then `adb -s <serial> …` |
| `INSTALL_FAILED_TEST_ONLY` | Use `adb install -t`. |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | Different signing key. Restore `deviceguard.keystore` + `keystore.properties` from your backup (§10.9). Don't uninstall the app. |
| Install blocked | Turn off **Block all installs** in the app. |
| `DNS_SET` → "unaffiliated users" | Private Space / App Clone exists. Grant `WRITE_SECURE_SETTINGS` (§0 B step 4) and run `DNS_SET` again. |
| Site still opens | Close and reopen the browser (DNS cache). Check Websites → "Android is using now"; on a Wi-Fi that blocks port 853 the filter is paused by the fallback. |
| `am broadcast` prints `result=0` and no `data=` | The phone froze DeviceGuard in the background (vivo does this even with its foreground service) and held the broadcast: open DeviceGuard on the phone and send it again; allowing DeviceGuard to run in the background (vivo: Battery → Background power consumption management) helps. Otherwise: wrong receiver name (case-sensitive) or an old build without `AdbReceiver`. A wrong action answers `data="Unknown command"`. Copy the command from the app screen. |
| Answer "DeviceGuard is not Device Owner…" | Nothing was changed. Set it up again (§0 B). `STATUS` works anyway. |
| An app is paused before its limit | Usage access is missing (`STATUS` shows `usage access: NO`): grant it (§0 B step 4). |
| Gradle can't find SDK | Fix `sdk.dir` in `local.properties`. |
| `JAVA_HOME` errors | `$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.12.1"` |

---

## 13. Known limitations

- Website blocking is DNS-based (Private DNS only): apps with their own DNS-over-HTTPS or hard-coded IPs can get around it, and on a Wi-Fi where the fallback is active nothing filters.
- Blocked social apps are removed *after* installing (Play Store still shows Install). The block goes by package name: a renamed copy or an app not on the list isn't caught until it's blocked from the PC.
- The PC-locked policies need a PC with ADB to change. If USB debugging is blocked or turned off on the phone, they can't be changed until it's on again.
- Management happens on the phone only; there's no remote console yet.
- vivo battery management can delay the install watcher after a reboot. It catches up via the boot sweep and when the panel is opened.

---

## 14. Change log

| Date | Change |
|---|---|
| 2026-11-09 | v1.0: first build. Device Owner MDM with PIN, apps and Play Store control, approved-apps mode, VPN DNS filter, restrictions, kiosk. |
| 2026-11-09 | Website blocking without VPN: Private DNS family filters and Chrome enterprise policies; hide other browsers. |
| 2026-11-09 | Modern UI: gradient status card, rounded square tiles, cards, back headers. |
| 2026-11-09 | Bloatware manager (Safe/Caution/Keep/Unknown, `bloat.csv`) and `tools\debloat.ps1`. |
| 2026-11-09 | Phone factory reset; app provisioned as Device Owner. |
| 2026-11-09 | Bloatware: 2×2 tabs (labels were clipped), per-app switches instead of "disable all". |
| 2026-11-09 | Keep scroll position on re-render; Apps list updates only the changed row. |
| 2026-11-09 | Blocked apps (auto-uninstall on install); Play Store Suspend explains the verifier limit and offers Hide; dashboard regrouped. |
| 2026-11-09 | Fixed title overlapping the status bar when returning to a screen (insets re-applied). README rewritten with requirements and developer guide. |
| 2026-11-10 | Private DNS: clear message for the "unaffiliated users" error (caused by Private Space); new restrictions Block Private Space, Block App Clone, Block work profile. Workaround keeping Private Space: Private DNS set over ADB (app now detects and shows it), or VPN filter + family-safe upstream. |
| 2026-11-10 | Private DNS lock that really works on vivo: one-time `WRITE_SECURE_SETTINGS` grant; the app writes Private DNS itself (works with Private Space) and auto-reverts edits. New **Allow only Chrome** switch: hides other browsers now and on install. |
| 2026-11-10 | Fix: auto-revert couldn't write while the lock restriction was on (writes were silently dropped). The app now lifts the lock, writes, checks and re-locks. Checked on the phone: Private DNS `family.adguard-dns.com`, validated, lock re-applied. |
| 2026-11-10 | **Office network backup (Smart DNS):** network watcher, port-853 test on connect, remembered blocking networks, backup VPN filter over DoH, office domains (split DNS), status card. **PIN recovery:** one-time recovery code, "Forgot PIN?" on the lock screen, ADB reset receiver, dashboard reminder, PIN & recovery tile. |
| 2026-11-13 | Fix: switching to the VPN filter cleared the Private DNS filter before the VPN started, so a cancelled or stopped VPN left **no filter at all**. Now the Private DNS filter is only replaced after the VPN really starts. "No website filter is active" warning (dashboard tile turns red). Disable incognito also turns on Allow only Chrome (incognito can't be disabled in other browsers). |
| 2026-11-13 | **Filter guard:** typing puzzle (no paste) + maths + optional cooling-off wait before weakening any website filter (Websites screen only). Code in `Guard.kt`. |
| 2026-11-13 | **Background apps:** force stop any app; per-app "no background running" (stopped 10 s after screen off); Android Restricted mode commands + `tools\background.ps1`; Apps dialog gets "Actions…" (Force stop / Uninstall / Bloatware) and NO-BG/STOPPED tags; dashboard Play Store tile replaced by Background. |
| 2026-11-13 | **v2.0:** Screen time (daily limits, schedules for apps and sites, temporary unlock, 7-day usage); two-factor unlock (TOTP); per-app permission control; Wi-Fi allowlist; system update policy; profile export/import; QR provisioning; NextDNS categories; GitHub Releases auto-update + `tools\release.ps1`; release build (not testOnly, same signing key); `.gitignore` for build outputs. Dashboard: Screen time + Settings tiles. |
| 2026-11-23 | **No VPN backup:** on networks that block the filter's DNS (port 853), Private DNS now switches to **Automatic** instead of starting the VPN (many apps failed to open through it); the filter returns on other networks. Office-domain (split DNS) settings removed from the UI. Filter guard removed from the VPN filter switches. |
| 2026-11-23 | **NextDNS:** filter guard removed from the NextDNS switches; new **Stop using NextDNS** button switches back to AdGuard Family or Cloudflare Family (last used first). |
| 2026-11-23 | Fix: leaving NextDNS failed with "didn't respond as a DNS-over-TLS server". NextDNS *Block bypass methods* blocks the names of other DNS services, so Android's pre-check failed. Built-in filters are now tested by their fixed IPs and written directly. |
| 2026-11-23 | **Auto-fallback on any failure:** if the filter's DNS stops responding on the current network (detected when Android marks the connection not validated), Private DNS switches to Automatic within seconds. On mobile data it's re-checked every 3 minutes and on screen on, and the filter returns as soon as it connects. |
| 2026-11-23 | **Lock screen & branding** (Settings): organization name, lock screen message and support messages, default "Sakthivel J" (`Branding.kt`, applied from `ensureBaseline`). |
| 2026-11-23 | **Signing key:** the app's key moved to `keys\deviceguard.keystore` (in the project, git-ignored) with a strong password (same key, fingerprint `E8:92:FC:E3…`). `keystore.properties` (git-ignored) points to it; debug and release builds both use it. README §10.9 rewritten (the old advice to generate a new key would have broken updates).
| 2026-11-24 | **Fixes from ISSUES.md:** B-01 VPN filter no longer blocks IPv6 (`allowFamily(AF_INET6)`); B-03 the filter guard's cooling-off confirms only the action that started it; S-02 importing a profile goes through the filter guard.
| 2026-11-24 | **B-02 fixed (Holds):** features no longer undo each other's pauses/hides. Each feature has its own list; an app is released only when no feature wants it (e.g. a schedule ending no longer un-pauses an app you paused by hand). Apps/Bloatware tell you who still holds an app. One-time migration recorded existing hides (39 on this phone) as manual. Profile export/import now saves only your own pauses/hides.
| 2026-11-24 | **Group 2 fixes:** B-05 automatic date & time kept on while screen time is in use (policy + direct write + instant revert); S-04 PIN 6–12 digits, PBKDF2 hashes (old hashes upgrade on next unlock), stored growing lockout shared by PIN, recovery and two-factor codes, session on the boot clock; B-06 uninstall/update failures now show a notification (`InstallResultReceiver`); B-08 locked read-modify-write for saved lists and screen-time data; D-01 one notification helper (`Notify.kt`); D-04 one unlock flow and credential reset; R-01/R-02 dead office-DNS/DoH code and unused helpers removed.
| 2026-11-25 | **S-03:** NextDNS API key, GitHub token and two-factor secret are encrypted with an Android Keystore key (`Secrets.kt`); existing plain-text values were encrypted automatically on update. Two-factor check now fails closed if its secret can't be read (recovery code / PC reset still work).
| 2026-11-25 | **P-01:** system calls moved off the main thread. Dashboard ~70 → ~4 calls per open (baseline writes in the background); Restrictions page reads all restrictions once (~100 → ~3 per redraw); Apps rows make no system calls while scrolling (status read in the background); export and Danger zone → Release run in the background, Release behind a dialog that can't be dismissed, with a `releasing` guard so nothing re-hides apps meanwhile. New `inBackground` helper in `Ui.kt`. |
| 2026-11-25 | **P-02, D-02, D-03, B-07:** Bloatware and Background apps load their lists in the background (Bloatware opened in 1.1 s before); new `Apps.kt` for installed apps, cached names and background icons, used by every screen; no raw `Thread {}` left (all use `inBackground`); typed text in Websites → Block this site and Blocked apps → Add an app survives page redraws. |
| 2026-11-25 | **B-09, D-05, B-06:** two-factor codes work only once; the daily update check only counts after GitHub answers (failures retry hourly); a downloaded update is checked (same app, newer version matching the tag, same signing key) before installing; screen time counts an app that was already open at midnight; one DNS-over-TLS test for Private DNS and Smart DNS; ADB commands use the build's app ID; Branding and Wi-Fi allowlist show when Android refuses a change. |
| 2026-11-25 | **A-02:** `Features.kt` (666 lines, 7 features) split into `WebFilter.kt`, `PrivateDns.kt`, `SmartDns.kt`, `ChromePolicy.kt`, `Kiosk.kt`, `Blocklist.kt`, `Approval.kt`; code unchanged. |
| 2026-11-25 | **D-06, A-03:** all preference keys are constants in `Prefs`, and the list of keys never exported (`Prefs.NOT_EXPORTED`) lives next to them; export also skips any encrypted value, so a future secret can't leak. New `DeviceGuardApp` creates notification channels once; screen time reads only new usage events each minute (full re-read every 10 min). |
| 2026-11-25 | **A-04:** 13 unit tests for pure logic (`app\src\test`, `gradlew testDebugUnitTest`); R8 shrinking and obfuscation for release builds (`proguard-rules.pro`), and `-PminifyDebug` to try R8 on the phone. Builds use Google's mirror of Maven Central, which is blocked on the development network. |
| 2026-11-25 | Phone-specific details removed from the project: `DEVICE_INFO.md` (model, serial, addresses, accounts, app list) deleted and git-ignored; README no longer names the phone model or its IP. |
| 2026-11-25 | **R-03: VPN filter removed** (it made many apps fail to open). Your site list is blocked in every app through NextDNS (Send my blocked sites to NextDNS) and in Chrome through the Chrome rules. On update, DeviceGuard clears itself as always-on VPN if an older version set it, and deletes the old VPN settings. About 250 lines and the VPN consent flow are gone. |
| 2026-11-25 | `ISSUES.md` removed from git and git-ignored; it stays on the development PC as the local issue tracker. |
| 2026-11-25 | **Public repo updates:** the updater no longer uses a GitHub token (deleted on update) and downloads the release APK directly; the latest version is read from github.com's `releases/latest` redirect instead of the API, whose 60-an-hour limit this network had already used up. The setup QR code's APK link defaults to the newest release. |
| 2026-11-25 | **v2.1 (versionCode 3):** first public release build for other phones. Debug builds never install releases (no auto-install, Install explains why), so the development phone stays on the debug build. |
| 2026-11-26 | **NextDNS removed; Smart DNS on Wi-Fi only.** NextDNS card, API client and its saved key/ID are gone (a phone still on a NextDNS host moves to the family filter used last, or AdGuard Family). Private DNS switches to Automatic only on a Wi-Fi network that blocks the filter; on mobile data the filter is always enforced; turning Wi-Fi off or disconnecting enforces the filter at once. |
| 2026-11-26 | **Search keyword blocker:** searches containing a blocked keyword are stopped in every browser (accessibility service, switched on and kept on by DeviceGuard; DeviceGuard can't be force-stopped while keywords exist) plus Chrome policy rules; removing a keyword needs the filter guard. Reviewed by 5 independent reviewers with adversarial checks (27 confirmed findings fixed) and tested on the phone: test search blocked in Chrome, service re-enabled within 3 s after being turned off, everything switched off again when the last keyword was removed. The Chrome profile is now re-applied from settings at every baseline check. |
| 2026-11-26 | Keyword blocker: the keyword list is hidden behind the admin PIN (Show keywords); the notification no longer names the keyword. |
| 2026-11-26 | **Keyword blocker in apps + browser profiles:** searches in YouTube, Play Store, Instagram, Facebook, Telegram, X and other apps' search boxes are blocked; the search box is cleared instead of closing the app (no reopen loop); suggestion rows and placeholders ignored; live-result apps checked after a 1.5 s pause. The policy profile goes to every browser that accepts Chromium policies. Reviewed (18 agents, 4 confirmed findings fixed) and tested on the phone in the Play Store. |
| 2026-11-26 | Keyword blocker: no more Back-then-Home closing loop. Being typed → erased; results page → Back, then the browser tab is navigated to google.com; never Home. Editable boxes preferred over read-only toolbar text (Chrome). Decision log lines (tag `SearchBlock`, no keywords) for troubleshooting. Tested in Chrome, Google app, 1DM, Play Store. |
| 2026-11-26 | **Blocked sites in every browser:** only Chrome accepts the policy profile, so 1DM and other browsers could open blocked sites. The accessibility blocker now reads each browser's address bar and sends a blocked site's tab to a neutral page. Reviewed (20 agents, 13 confirmed findings fixed: navigate before Back, neutral page never blocked, real address bars only, in-app browsers only with a web page, DuckDuckGo omnibar, Release all turns the service off itself). Tested on the phone: example.org blocked in 1DM and Chrome, example.net allowed. |
| 2026-11-26 | **Keyword blocker: submit-only, word-only, Play Store excluded.** Nothing is done while the keyboard is open; a submitted search is re-run without the blocked word (browsers: same site's search URL; apps: word removed from the box and searched again). A small typo no longer clears the whole box: only the blocked word is removed, punctuation tidied. The Play Store is no longer touched by the keyword or site blocker. |
| 2026-11-26 | **Accessibility service removed:** the payment app wouldn't open while DeviceGuard's search blocker (an accessibility service) was on. The service, its auto re-enable and the in-app / other-browser search and site blocking are gone; updating switches it off. Keywords and blocked sites stay, enforced through the Chrome policy profile (searches made of or starting with a keyword); force-stop protection kept. |
| 2026-11-26 | **v2.2 release (build 4):** published as GitHub release `build-4` for other devices: accessibility service removed (payment apps open again), keyword blocker through Chrome policy only, Play Store left alone. |
| 2026-12-13 | **v3.0 (build 5): PC-locked policies.** **Social media block:** every app on a built-in list of ~40 social apps is uninstalled on install or paused if already there; WhatsApp and Snapchat allowed; allow/block one app or turn the block off only over ADB. **Snapchat limit** locked to 10 min/day (fails closed without usage access), changed only over ADB. **Websites** keeps only Private DNS: seeded from the host already stored on the phone, changed only over ADB (`DNS_SET` / `DNS_OFF`), Wi-Fi fallback switch over ADB. New `AdbReceiver` (DUMP-protected) with `STATUS`; **Remove Device Owner** moved to the PC (`RELEASE`). **Removed:** kiosk, Blocked apps, blocked-site list and presets, search keyword blocker, Chrome rules, Allow only Chrome, filter guard, Background apps (force stop / no background running) and `tools\background.ps1`, websites in schedules. On update, `Legacy.cleanup` clears their leftovers once. |
| 2026-12-15 | **v3.1 (build 6): PC-locked daily limits.** The Snapchat limit is removed (Snapchat has no limit unless you add one; its old setting is cleared on update). **Daily limits for any app** are set in the app under Screen time and are locked: the app can only add a limit or make one shorter; removing, raising or extra time for a limited app is PC-only (`LIMIT_REMOVE`, `LIMIT_SET`, `LIMIT_EXTRA`). Without usage access limited apps stay paused (fail closed). Limits are no longer in profile export/import. `STATUS` lists each limit (package, minutes, used today, paused, extra time). New PC app **DeviceGuard Desktop** (`MDM_Desktop`) runs every PC command from a window. |
| 2026-12-27 | **v3.2 (build 7).** **Screen time** counted too little when an app moved between its own screens: every screen is now counted. **DeviceGuard's service** is started again when Android stops it. **Site timer lock** (`SiteLock.kt`, PC-only): Digital Wellbeing's limits for sites in Chrome can't be opened and changed. **Websites:** the filter can be switched on the phone between AdGuard Family and Cloudflare Family. **Social apps:** the fixed Allowed section is gone, and the lists follow PC changes. **Extra time** from the PC is now added to today's limit; before, it ran out by the clock even if the app wasn't used. **Block app** (`AppBlock.kt`): any app, also by Play Store link; only the PC unblocks it. **Tor block**, on by default. |
| 2026-12-28 | **v3.3 (build 8): PC link** (`PcLink.kt`). DeviceGuard Desktop 1.2+ can send the PC commands over Wi-Fi (TLS, port 47600) with USB and wireless debugging off. Pairing needs ADB once (`LINK_PAIR`, sent by the desktop app); `LINK_OFF` removes every paired PC. The phone keeps only a hash of each PC's secret, runs only the PC commands, and answers only the local network. |

© Sakthivel J
