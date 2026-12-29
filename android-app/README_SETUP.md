# Auto Ride Accepter — Android Studio Setup (Motorola Edge 50 Fusion · Android 16)

## 1. Build the APK in Android Studio
1. Open **Android Studio (Meerkat 2024.3.1 or newer)**.
2. Click **Open** and select the `android-app` folder.
3. Verify Gradle JDK: **Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK → select JDK 21** (e.g. *jbr-21* / Embedded JDK 21).
4. Let Gradle sync finish (uses AGP `8.13.0`, Gradle `8.13`, Kotlin `2.1.0`, JVM `21`, `compileSdk = 36`, `targetSdk = 36`, `minSdk = 26`).
   - If Android Studio asks to install **Android SDK Platform 36**, click **Install**.
5. Click **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
6. Grab the file at `android-app/app/build/outputs/apk/debug/app-debug.apk` and send it to his phone (or plug in via USB and press **Run ▶**).

## 2. Install & Enable on Motorola Edge 50 Fusion (Android 16)
1. Install `app-debug.apk` (allow *Install unknown apps* if prompted).
2. Open **Auto Ride Accepter** once.
3. **Android 13–16 Restricted Settings unlock (one-time):**
   - Tap **Open App Info** inside the app.
   - Tap the **⋮** menu (top right) → **Allow restricted settings**.
4. Go back and tap **1. Enable Accessibility Service** → turn **Auto Ride Accepter** ON.
5. Tap **2. Set Battery to Unrestricted** → choose **Allow**.
   - Also in Motorola **Settings → Battery → Battery Usage → Auto Ride Accepter → Unrestricted**.
6. *(Optional)* Tap **3. Allow Display Over Other Apps** and **4. Allow Notifications** if he wants the draggable floating ON/OFF button over Rapido Captain.

## 3. Recommended First Ride Test (2 Minutes)
1. Turn on **Test mode only (parse & log matches, DO NOT tap Accept)**.
2. Tap **Save Filters** → **START AUTO-ACCEPT**.
3. Open **Rapido Captain** and wait for 1–2 real ride requests.
4. Return to **Auto Ride Accepter** → check **Recent Orders Log** (and **View Last Raw Card** if any field looks wrong).
5. Once every ride reads correctly, uncheck **Test mode only**, set **Accept delay ms = 0** (for instant accept), and tap **Save Filters**.

## Compatibility Notes
- Watches **only** `com.rapido.rider` (never reads OTPs, UPI apps, or chats).
- `targetSdk = 36` edge-to-edge compliant (`WindowCompat` + `WindowInsetsCompat`).
- Uses `foregroundServiceType="specialUse"` with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` (required on Android 14–16).
- Uses `TYPE_APPLICATION_OVERLAY` and `PendingIntent.FLAG_IMMUTABLE`.
