# moonlight-htpc

A fork of [Moonlight for Android](https://github.com/moonlight-stream/moonlight-android) for streaming an emulator's
screens to a phone from the [HTPC suite](https://github.com/jsphgei-dot/htpc-suite), with its
[Sunshine fork](https://github.com/jsphgei-dot/sunshine-htpc). The changes are on the `htpc` branch, merged with each
Moonlight release. For anything else, use upstream Moonlight.

## Changes from Moonlight

* **Its own app:** Moonlight HTPC (`com.limelight.htpc`) installs beside the official Moonlight, as upstream asks of
  forks, so it pairs with each PC on its own.
* **Portrait streams:** a stream starts in portrait when the PC says its screen is portrait (`ScreenOrientation` in the
  server info, from sunshine-htpc's `screen_orientation`). The resolution is turned to match. Any other stream is
  in landscape, as in Moonlight, however the phone is held.
* **QR code pairing:** scanning the QR code HTPC Suite shows opens a `moonlight-htpc://pair` link, which adds the PC by
  the first address that answers and pairs with the PIN in the code, which the PC enters in Sunshine by itself. Pairing
  stops if the PC's certificate isn't the one the code names.
* **One tap over the PC's own WiFi network:** when the PC runs its own network for the phone, selecting it pairs if
  needed, joins that network, waits for Sunshine and opens the app list. One window names the current step, and the app
  keeps trying on that network until the PC answers or you cancel. It never moves to the home network by itself. Hold
  the PC to choose "Connect directly" or "Connect over LAN".
* **One screen starts by itself:** when a PC offers only one app, selecting the PC starts it without asking. Going back
  from the stream shows the list, and hidden apps don't count.
* **Taps land where touched:** "Use touchscreen as a trackpad" is off by default, since the DS and 3DS bottom screen is
  played by touch.
* **A finger works like the stylus:** the game's touchscreen is pressed as soon as the finger lands and until it lifts.
  Moonlight waits 100 ms, turns a still hold into a right click, and can let go of a drag that follows a quick tap.
  "Long press to right click" brings that back, for using a desktop by touch.
* **The phone as a motion controller:** with no gamepad connected to the phone, "Send the phone's motion" (on by
  default) reports a PlayStation controller with only motion sensors, so the PC gets the phone's tilt. The HTPC suite
  passes it to Azahar and Cemu for 3DS and Wii U games.
* **The phone's microphone and cameras:** "Send the phone's microphone" and "Send the phone's cameras" (the app asks
  for both once, when it first opens, and each is off unless you allow it) let games on the PC hear and see through the
  phone, with sunshine-htpc on the PC. The microphone is on for the whole stream, and a camera only while a game uses it.
* **Sound on the phone, by choice:** "Play sound on this phone" (off by default) plays the game's sound on the phone,
  so it can be recorded there. While it's off, the phone drops the sound and asks the PC to keep playing it, so the TV
  never goes quiet. While it's on, "Play audio on PC" decides whether the PC plays it too.
* **Update check:** on start it looks for a newer release here and offers its APK. Android installs it only over an app
  signed with the same key.

## Releases

The `htpc release` workflow runs daily. When Moonlight has a new release, it merges it into `htpc` and publishes
`<version>-htpc1`; a merge that conflicts opens an issue instead. Run it by hand with `release=true` to publish the
`htpc` branch as the next build of the same version. `htpc test build` makes a signed app to try on a phone first and
publishes nothing. Releases are signed with the moonlight-htpc key, whose certificate
SHA256 is `E9:63:FD:70:5A:81:C8:25:4A:C7:05:DA:AE:E2:4F:ED:E3:E3:58:E3:8C:CE:B2:2D:09:3C:C0:47:60:9F:F2:70`.

<sub>this code was made using ai assistance</sub>

---

# Moonlight Android

[![AppVeyor Build Status](https://ci.appveyor.com/api/projects/status/232a8tadrrn8jv0k/branch/master?svg=true)](https://ci.appveyor.com/project/cgutman/moonlight-android/branch/master)
[![Translation Status](https://hosted.weblate.org/widgets/moonlight/-/moonlight-android/svg-badge.svg)](https://hosted.weblate.org/projects/moonlight/moonlight-android/)

[Moonlight for Android](https://moonlight-stream.org) is an open source client for NVIDIA GameStream and [Sunshine](https://github.com/LizardByte/Sunshine).

Moonlight for Android will allow you to stream your full collection of games from your Windows PC to your Android device,
whether in your own home or over the internet.

Moonlight also has a [PC client](https://github.com/moonlight-stream/moonlight-qt) and [iOS/tvOS client](https://github.com/moonlight-stream/moonlight-ios).

You can follow development on our [Discord server](https://moonlight-stream.org/discord) and help translate Moonlight into your language on [Weblate](https://hosted.weblate.org/projects/moonlight/moonlight-android/).

## Downloads
* [Google Play Store](https://play.google.com/store/apps/details?id=com.limelight)
* [Amazon App Store](https://www.amazon.com/gp/product/B00JK4MFN2)
* [F-Droid](https://f-droid.org/packages/com.limelight)
* [APK](https://github.com/moonlight-stream/moonlight-android/releases)

## Building
* Install Android Studio and the Android NDK
* Run ‘git submodule update --init --recursive’ from within moonlight-android/
* In moonlight-android/, create a file called ‘local.properties’. Add an ‘ndk.dir=’ property to the local.properties file and set it equal to your NDK directory.
* Build the APK using Android Studio or gradle

## Authors

* [Cameron Gutman](https://github.com/cgutman)  
* [Diego Waxemberg](https://github.com/dwaxemberg)  
* [Aaron Neyer](https://github.com/Aaronneyer)  
* [Andrew Hennessy](https://github.com/yetanothername)

Moonlight is the work of students at [Case Western](http://case.edu) and was
started as a project at [MHacks](http://mhacks.org).
