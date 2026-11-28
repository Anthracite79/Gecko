<p align="center"><img src="brand/icon.png" width="128" alt="Gecko icon"></p>

<h1 align="center">Gecko</h1>
<p align="center"><b>A free, self-healing wall-tablet kiosk for Home Assistant.</b></p>
<p align="center">Free · Open source (MIT) · Android</p>

Gecko is a tiny Android app that turns a cheap tablet into a permanent Home Assistant wall panel. It sticks to the wall and keeps going: full-screen dashboard, screensaver, wake word, and a local API so Home Assistant can control the screen. No Google Play services; the only library is ONNX Runtime, for the on-device wake word.

## Who it's for

- **Home Assistant users** who want a wall panel in the kitchen, hallway or bedroom.
- **People replacing Fully Kiosk Browser** who want something open and free that still runs their existing `window.fully` JavaScript.
- **Anyone recycling an old tablet** into something useful.

## Why it's free

Kiosk browsers charge a licence per device, and a house with three panels pays three times to show a web page. Gecko is free because it's simply a careful wrapper around Android's own WebView: no server, no account, no tracking. Your dashboard and your home stay on your own network.

## What it does

- **Full-screen dashboard.** It opens the Start URL (default `http://homeassistant.local:8123/lovelace/0?kiosk`)
  full screen, with the status and navigation bars hidden, and keeps the screen on.
- **Home launcher.** It can be set as the tablet's Home app, starts on boot, and runs a small background
  service ("Gecko is running") that restarts it if Android kills it.
- **Fully-compatible JavaScript.** `window.fully` works like it does in Fully Kiosk, so existing browser_mod
  and Home Assistant JavaScript keeps working. Supported calls: `setScreenBrightness`, `getScreenBrightness`,
  `turnScreenOn`, `turnScreenOff`, `getScreenOn`, `startScreensaver`, `stopScreensaver`, `setStringSetting`,
  `getStringSetting`, `setBooleanSetting`, `getBooleanSetting`, `getBatteryLevel`, `isPlugged`,
  `getDeviceName`, `getDeviceId`, `getIp4Address`, `loadStartUrl`, `loadUrl`, `reload`, `showToast`,
  `bind(event, js)` (events: `screenOn`, `screenOff`, `onScreensaverStart`, `onScreensaverStop`,
  `pluggedAC`, `pluggedUSB`, `unplugged`, `onBatteryLevelChanged`, `networkReconnect`), plus the info getters
  browser_mod reads (`getAndroidVersion`, `getWebviewVersion`, `getCurrentLocale`, `getAudioVolume`, `setAudioVolume` …).
  These setting keys take effect straight away: `timeToScreensaver`, `screensaverBrightness`,
  `screensaverWallpaperURL`, `startURL`.
- **Screensaver.** After `timeToScreensaver` seconds with no touch (default 60; 0 turns it off), the app shows
  the screensaver page (default `http://homeassistant.local:8123/local/screensaver.html`) on top of the dashboard,
  at `screensaverBrightness` (default 30 of 255). Any touch closes it. The touch that closes it never
  "clicks" the dashboard, and the dashboard stays loaded underneath without reloading.
- **Screen off.** The app turns the brightness to 0 and shows a black cover. A touch wakes the screen again.
- **Self-healing.**
  - If a page crashes, the app rebuilds it and reloads.
  - If the network or Home Assistant is down, the app shows a dark "Reconnecting…" screen and retries every
    10 seconds, or straight away when Wi-Fi comes back.
  - If a page is still loading after 60 seconds, the app reloads it.
  - Browser alerts and pop-ups are suppressed. Only your Home Assistant host can use the camera and microphone.
- **Control API** on port 2323 (see below), so Home Assistant can control the tablet even when the page is stuck.
- **Hidden settings.** Tap the **top-left corner 7 times within 3 seconds** to open them.

## Installing on a tablet (step by step)

1. Put `Gecko.apk` somewhere the tablet can download it. For example, copy it to
   `/config/www/Gecko.apk` on Home Assistant. It is then available at
   `http://homeassistant.local:8123/local/Gecko.apk`.
2. On the tablet, open **Chrome** and go to that address. When Chrome warns about the file, tap **Download**.
3. Tap the download. If Android says *"For your security, your phone is not allowed to install unknown apps
   from this source"*, tap **Settings**, turn on **Allow from this source**, then go back.
4. Tap **Install**, then **Open**.
5. The app asks two things. Allow both:
   - **Notifications**: allow.
   - **Let app always run in background**: allow. This stops the tablet's power saver from closing it.
6. Tap the top-left corner 7 times quickly to open the settings. Check that the Start URL is right for this
   tablet. Set it to the dashboard for that tablet. Then tap each row that says **Off**:
   - **Modify system settings**: turn on **Allow modifying system settings**, then go back. This lets
     Home Assistant change the real backlight.
   - **Ignore battery optimisation**: allow.
   - **Display over other apps**: turn it on, then go back. This lets the app reopen itself after a crash.
   - **Camera & microphone**: allow. You only need this if a dashboard uses them.
   - **Default launcher**: choose **Home**. The Home button now always returns to the dashboard.
7. On Lenovo/MediaTek tablets, also turn off **DuraSpeed** if the tablet has it: open Settings and search
   for "DuraSpeed". Either switch it off or make sure **Home** is allowed.
8. Make a note of the **API token** shown in the settings. Tap **Save & reload**.
9. Uninstall Fully Kiosk Browser: open **Settings → Apps → Fully Kiosk Browser → Uninstall**. If it was set as a
   device admin, turn that off first under *Settings → Security → Device admin apps*.

**Maintenance:** open the settings and tap **Exit app**. The app stops and the tablet's normal launcher
opens. Pressing Home brings the kiosk back.

**Updating:** install a newer `Gecko.apk` over the top the same way. The settings and token are kept,
and the app restarts itself.

## HTTP control API (port 2323)

Every request needs the token, either as `?token=…` or in an `X-Token: …` header. All requests are `GET`
and all responses are JSON.

| Endpoint | What it does |
|---|---|
| `/status` | battery, plugged, brightness, screenOn, screensaver, currentUrl, startUrl, appVersion, ip, … |
| `/screen/on` | Wakes the screen (also closes the screensaver) |
| `/screen/off` | Brightness 0 and a black cover; touching wakes it |
| `/brightness?value=0-255` | Sets the normal screen brightness |
| `/screensaver/start` · `/screensaver/stop` | Starts or stops the screensaver |
| `/reload` | Reloads the current page |
| `/load?url=http://…` | Opens another page (http/https only) |
| `/settings/set?key=…&value=…` | Changes a setting. Allowed keys: `startURL`, `screensaverWallpaperURL`, `timeToScreensaver`, `screensaverBrightness`, `screenBrightness` |
| `/toast?text=…` | Shows a short message on screen |

Example: `curl "http://TABLET_IP:2323/status?token=YOUR_TOKEN"`

## Home Assistant examples

Put the tokens in `secrets.yaml`:

```yaml
wall_tablet_token: "PASTE_TOKEN_FROM_SETTINGS"
```

Then add this to `configuration.yaml`. Replace `TABLET_IP` with the tablet's IP from the settings screen.
Give the tablet a fixed address (a DHCP reservation) in the router.

```yaml
rest_command:
  wall_tablet_screen_on:
    url: "http://TABLET_IP:2323/screen/on"
    headers:
      X-Token: !secret wall_tablet_token
  wall_tablet_screen_off:
    url: "http://TABLET_IP:2323/screen/off"
    headers:
      X-Token: !secret wall_tablet_token
  wall_tablet_brightness:
    # call with: data: { brightness: 120 }
    url: "http://TABLET_IP:2323/brightness?value={{ brightness | int }}"
    headers:
      X-Token: !secret wall_tablet_token
  wall_tablet_reload:
    url: "http://TABLET_IP:2323/reload"
    headers:
      X-Token: !secret wall_tablet_token

sensor:
  - platform: rest
    name: Wall tablet
    resource: "http://TABLET_IP:2323/status"
    headers:
      X-Token: !secret wall_tablet_token
    value_template: "{{ value_json.battery }}"
    unit_of_measurement: "%"
    json_attributes: [plugged, brightness, screenOn, screensaver, currentUrl, appVersion]
    scan_interval: 120
```

Example action in an automation:

```yaml
- action: rest_command.wall_tablet_brightness
  data:
    brightness: 40
```

## Building

The project needs JDK 21 and the Android SDK. It uses AGP 8.7.3, Kotlin 1.9.24 and Gradle 8.9 (through the
wrapper), with compileSdk and targetSdk 36 and minSdk 26.

```sh
./gradlew assembleRelease   # → app/build/outputs/apk/release/app-release.apk
```

Signing uses `gecko.jks` and `keystore.properties` in this folder. Keep both files: every future update
must be signed with the same key, or Android refuses to install it over the old version.

## Licence

MIT. Use it, change it, sell it, ship it. See [LICENSE](LICENSE).
