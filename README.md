# TV Remote for LG webOS

An Android remote for LG smart TVs (webOS) that works over Wi-Fi. No IR, no PC needed.

- **Remote:** D-pad and OK, Back, Home, TV settings, volume and channel (hold to repeat), mute, play/pause/rewind/forward, numbers, color keys.
- **Touchpad:** moves the TV's Magic Remote pointer. Slide one finger to move, tap to click, slide two fingers (or the strip on the right) to scroll, tap with two fingers for Back. Five speeds.
- **Voice typing:** tap the mic, speak, and the words go into the TV's search or text box.
- **Keyboard:** type on the TV with your phone's keyboard. When the TV opens a text box, a "The TV wants text" bar appears with **Type** and **Speak**.
- **Apps and inputs:** every app installed on the TV, plus HDMI inputs and Live TV.
- **Power:** off over Wi-Fi, and on with Wake-on-LAN.
- **Phone volume buttons** change the TV's volume while the app is open (can be switched off).

## Install

1. On your Android phone, open **[Releases → latest](../../releases/latest)** and download **TV-Remote.apk**.
2. Open the file. If Android asks, allow your browser to **install unknown apps**.
3. Open **TV Remote**. It searches your Wi-Fi for the TV. Pick it, then press **Accept** on the TV with the TV's own remote. You only do this once.

The phone and the TV must be on the same Wi-Fi.

## TV settings that help

- **Turn on via Wi-Fi** (older TVs: **Mobile TV On**): Settings → General → Devices → TV Management. Needed for the power button to turn the TV **on**.
- **LG Connect Apps** must be on (Settings → General → Devices / Network). It's on by default on most TVs.
- If the TV isn't found, type its IP address. It's under Settings → General → Network → Wi-Fi → Advanced settings.

## How it works

The screen is a web page (`app/src/main/assets/index.html`) inside a small Android app (`MainActivity.java`). The app talks to the TV with LG's second-screen protocol on port 3001 (secure) or 3000. Button presses, pointer moves and scrolling go through the TV's pointer input socket, and text goes through the TV's on-screen keyboard service. Android provides the parts a web page can't do by itself: the connection to the TV's self-signed certificate, speech recognition, finding the TV (SSDP) and Wake-on-LAN.

## Building

Every push to `main` builds the APK on GitHub Actions and publishes it as the **latest** release. To build locally you need Android Studio or the Android SDK with JDK 17 and Gradle 8.9: `gradle assembleRelease`.

Not affiliated with LG Electronics.
