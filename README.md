# FILEDROP

Send Files. No Hassle. Encrypted, offline, phone-to-phone file sharing for Android 8.0+.

## 1. Architecture

```
 WebView UI (assets/: HTML + CSS + JS, fully offline)
        |  narrow JavaScript bridge
 MainActivity  ---  Engine  ---  TransferService (foreground service, wake + Wi-Fi locks)
                      |
              core/  (pure Java, no Android imports, testable on any JDK)
              Sender · Receiver · SecureChannel · Discovery
                      |
                 TCP 48556 (data)   UDP 48555 (discovery)
```

How one transfer works:

1. Receiver taps **Start receiving**: a TCP server starts and a QR code is shown (IPs, port, key fingerprint, one-session token).
2. Sender finds the receiver by QR, UDP discovery, or typed IP.
3. ECDH P-256 handshake with a commitment step. Both phones derive the same 6-digit code. With QR, the receiver's key is also pinned to the fingerprint in the code.
4. Sender offers file names and sizes. **Nothing is written until the receiver taps Accept.**
5. Files stream in 256 KB AES-256-GCM frames. Each file is verified with SHA-256 and only then moved into `Internal storage/FILEDROP/`.
6. If the link drops, the partial file is kept. Sending the same file again continues from that byte.

## 2. Networking technologies and limitations

| Method | Used for | Limitation |
|---|---|---|
| TCP over Wi-Fi | File data | Both phones must be on the same network |
| Hotspot | Offline sharing without a router | Android does not let normal apps switch on the regular hotspot, so the app opens system settings |
| UDP broadcast | Automatic device discovery | Some routers and hotspots block broadcast. QR or manual IP still work |
| QR code | Pairing | Needs a camera on the sending phone |

Other limits:

- Public, office or college Wi-Fi often has *client isolation*, which blocks phone-to-phone traffic. Use a hotspot.
- Wi-Fi Direct and Bluetooth are not used (very inconsistent across OEMs / very slow).
- Pause is controlled by the sender.
- Aggressive battery savers (MIUI, ColorOS, FuntouchOS) can kill long background transfers. Set FILEDROP to "No restrictions".
- Without a QR code, protection against an active man-in-the-middle depends on the user comparing the 6-digit code before accepting.
- The file manager uses *All files access*. Fine for sideloading; Google Play reviews this permission strictly.

## 3. Dependencies

| Dependency | Version | Why |
|---|---|---|
| JDK | 17 | Build |
| Android SDK platform / build-tools | 34 / 34.0.0 | Build |
| Gradle (wrapper included) | 8.9 | Build |
| Android Gradle Plugin | 8.7.3 | Build |
| `androidx.core:core` | 1.13.1 | FileProvider, notifications |
| `com.journeyapps:zxing-android-embedded` | 4.3.0 | QR scan and generation |

Encryption uses Android's built-in crypto. No analytics or backend. One Adsterra Smartlink is shown as a labelled Sponsored card (Home and the transfer-complete screen) and opens in the browser only when tapped. Change the URL in `Ads.java`.

## 4. Project structure

```
FILEDROP/
├── .github/workflows/build.yml      cloud APK build
├── build.gradle, settings.gradle, gradle.properties
├── gradlew, gradlew.bat, gradle/    Gradle wrapper
└── app/
    ├── build.gradle
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml
        │   ├── assets/              index.html, app.css, app.js
        │   ├── res/                 icon, theme, FileProvider paths
        │   └── java/com/filedrop/app/
        │       ├── MainActivity.java     WebView host + bridge + QR
        │       ├── Engine.java           app state, send/receive orchestration
        │       ├── TransferService.java  background handling
        │       ├── FileOps.java          browse, rename, delete, open, thumbnails
        │       ├── History.java          persistent history
        │       ├── Ads.java              Adsterra Smartlink
        │       ├── Permissions.java
        │       └── core/
        │           ├── Crypto.java
        │           ├── SecureChannel.java
        │           ├── Sender.java
        │           ├── Receiver.java
        │           ├── Transfer.java
        │           ├── Discovery.java
        │           ├── SafeName.java
        │           └── Source.java
        └── test/java/.../EngineCheck.java   end-to-end engine checks
```

## 5. Build the APK (Windows PowerShell)

### Option A: GitHub builds it (recommended, nothing heavy to install)

Create an empty repository named `FILEDROP` on github.com, then:

```powershell
winget install --id Git.Git -e
# close and reopen PowerShell once after installing Git

cd $HOME\Downloads
Expand-Archive .\FILEDROP.zip -DestinationPath .
cd .\FILEDROP

git init -b main
git add .
git commit -m "FILEDROP 1.0.0"
git remote add origin https://github.com/YOUR_USERNAME/FILEDROP.git
git push -u origin main
```

Open the repo's **Actions** tab, wait for *Build FILEDROP APK* to turn green, open the run and download **FILEDROP-apk** under Artifacts. Unzip it: `app-debug.apk` is your app.

(If Git asks who you are: `git config --global user.name "Name"` and `git config --global user.email "you@example.com"`.)

### Option B: Build on your PC (no Android Studio, about 1.5 GB of downloads)

One-time setup:

```powershell
winget install --id EclipseAdoptium.Temurin.17.JDK -e
# close and reopen PowerShell, check with: java -version

$sdk = "$HOME\android-sdk"
New-Item -ItemType Directory -Force "$sdk\cmdline-tools" | Out-Null
Invoke-WebRequest "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip" -OutFile "$env:TEMP\clt.zip"
Expand-Archive "$env:TEMP\clt.zip" -DestinationPath "$sdk\cmdline-tools" -Force
Rename-Item "$sdk\cmdline-tools\cmdline-tools" "latest"

$sm = "$sdk\cmdline-tools\latest\bin\sdkmanager.bat"
& $sm --licenses                 # type y for each licence
& $sm "platform-tools" "platforms;android-34" "build-tools;34.0.0"

[Environment]::SetEnvironmentVariable("ANDROID_HOME", $sdk, "User")
$env:ANDROID_HOME = $sdk
```

Build:

```powershell
cd $HOME\Downloads\FILEDROP
.\gradlew.bat assembleDebug
explorer .\app\build\outputs\apk\debug
```

### Development loop

With USB debugging enabled on the phone:

```powershell
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
.\gradlew.bat assembleDebug
& $adb install -r .\app\build\outputs\apk\debug\app-debug.apk
& $adb logcat | Select-String "filedrop"
```

Run the transfer-engine checks on the PC (no phone needed):

```powershell
New-Item -ItemType Directory -Force build\check | Out-Null
$src = (Get-ChildItem app\src\main\java\com\filedrop\app\core\*.java).FullName
javac -encoding UTF-8 -d build\check $src app\src\test\java\com\filedrop\app\core\EngineCheck.java
java -cp build\check com.filedrop.app.core.EngineCheck
```

## 6. Install on a phone

Send `app-debug.apk` to the phone, tap it and allow *Install unknown apps*. On first launch allow **File access**.

Debug APKs built on different machines (or different GitHub runs) are signed with different keys. If Android says the update conflicts, uninstall the old FILEDROP first. Received files stay in the FILEDROP folder.

## 7. Test with two real phones

Install on both (A = sender, B = receiver), same Wi-Fi.

| # | Test | Steps | Expected |
|---|---|---|---|
| 1 | QR transfer | B: Receive > Start receiving. A: Send > pick files > Scan QR. B: compare code, Accept | Tick animation on both; files in B's FILEDROP folder |
| 2 | Discovery | A: Send > Find nearby devices > Search > tap B | B appears by name |
| 3 | Manual IP | A: Device connection > type the IP:port shown on B | Approval prompt on B |
| 4 | Reject | B taps Decline | A shows "Transfer declined", nothing saved |
| 5 | Pause | Send a 500 MB+ video, tap Pause, wait 30 s, Resume | Continues and completes |
| 6 | Cancel, sender | Cancel on A mid-transfer | Both show cancelled |
| 7 | Cancel, receiver | Cancel on B mid-transfer | Both show cancelled |
| 8 | Recovery | At ~50% turn A's Wi-Fi off; after it fails turn it on, tap Retry | Resumes from the partial file |
| 9 | Offline | Mobile data off. B: hotspot on. A: join B's hotspot. Repeat test 1 | Works with no internet |
| 10 | Background | Press Home on B during a transfer | Notification shows progress; transfer finishes |
| 11 | File manager | Files > search, sort, rename, delete, open a PDF | Each action works |
| 12 | APK | Send an APK, open it on B | Android installer opens |

## 8. What was verified before delivery

- `EngineCheck` (real TCP/UDP sockets): multi-file integrity, empty and Hindi-named files, QR pinning, rejection, path traversal, name collisions, pause/resume, cancel from each side, recovery after a dropped connection, tampered data, discovery.
- UI: all screens and main actions clicked through in Chrome against a mock bridge.
- Android classes: type-checked against stubs of the Android APIs they use.
- **Not yet done:** a build against the real Android SDK, and a run on physical phones. The first GitHub Actions run and the table above cover those.
