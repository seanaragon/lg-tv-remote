# TV Remote for LG webOS

An Android remote for LG smart TVs (webOS) that works over Wi-Fi. No IR, no PC needed.

- **Remote:** D-pad and OK, Back, Home, TV settings, volume and channel (hold to repeat), mute, play/pause/rewind/forward, numbers, color keys.
- **Touchpad:** moves the TV's Magic Remote pointer. Slide one finger to move, tap to click, slide two fingers (or the strip on the right) to scroll, tap with two fingers for Back. Five speeds.
- **Voice typing:** tap the mic, speak, and the words go into the TV's search or text box.
- **Keyboard:** type on the TV with your phone's keyboard. When the TV opens a text box, a "The TV wants text" bar appears with **Type** and **Speak**.
- **Apps and inputs:** every app installed on the TV, plus HDMI inputs and Live TV.
- **Power:** off over Wi-Fi, and on with Wake-on-LAN.
- **Phone volume buttons** change the TV's volume while the app is open (can be switched off).

## Install on Android

1. On your Android phone, tap **[Download TV-Remote.apk](https://github.com/seanaragon/lg-tv-remote/releases/latest/download/TV-Remote.apk)**. If Chrome warns about the file, tap **Download anyway**.
2. Open **TV-Remote.apk** from the notification or your Downloads.
3. If Android asks, tap **Settings**, turn on **Allow from this source**, and go back.
4. Tap **Install**, then **Open**.
5. The app searches your Wi-Fi for the TV. Pick it, then press **Accept** on the TV with the TV's own remote. You only do this once.

The Android app talks to the TV by itself. No PC needed.

## Install on iPhone

iPhones can't connect to an LG TV directly (Apple blocks the TV's self-signed certificate), so the iPhone goes through a small bridge on your PC.

**On the PC (once):**
1. Install [Node.js](https://nodejs.org) if you don't have it.
2. Download this project (**Code → Download ZIP**) and unzip it.
3. Double-click **`pc-bridge/start-bridge.cmd`** (or **`start-bridge-hidden.vbs`** to run it with no window; put a shortcut to it in your Startup folder to start it with Windows; **`stop-bridge.cmd`** stops it). A window shows an address like `http://192.168.1.20:8790`. Keep it open while you use the remote. If Windows asks about the firewall, allow **Private networks**.

**On the iPhone:**
1. Open that address in **Safari**.
2. Tap the **Share** button, then **Add to Home Screen**, then **Add**.
3. Open **TV Remote** from your Home Screen, pick your TV, and press **Accept** on the TV.

The remote only works once it's installed. Opening it in the browser shows these steps instead. For voice typing on iPhone, tap **Speak** and use the mic on the iPhone keyboard.

## TV settings that help

- **Turn on via Wi-Fi** (older TVs: **Mobile TV On**): Settings → General → Devices → TV Management. Needed for the power button to turn the TV **on**.
- **LG Connect Apps** must be on (Settings → General → Devices / Network). It's on by default on most TVs.
- If the TV isn't found, type its IP address. It's under Settings → General → Network → Wi-Fi → Advanced settings.

## How it works

The screen is a web page (`app/src/main/assets/index.html`) inside a small Android app (`MainActivity.java`). The app talks to the TV with LG's second-screen protocol on port 3001 (secure) or 3000. Button presses, pointer moves and scrolling go through the TV's pointer input socket, and text goes through the TV's on-screen keyboard service. Android provides the parts a web page can't do by itself: the connection to the TV's self-signed certificate, speech recognition, finding the TV (SSDP) and Wake-on-LAN.

## Building

Every push to `main` builds the APK on GitHub Actions and publishes it as the **latest** release. To build locally you need Android Studio or the Android SDK with JDK 17 and Gradle 8.9: `gradle assembleRelease`.

Not affiliated with LG Electronics.
