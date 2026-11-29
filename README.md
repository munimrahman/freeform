# Freeform

Open any Android app in a floating, resizable window that stays on top of other apps.
Video "fullscreen" fills only the window, because the app sees the window as its whole screen.

Works without root, through [Shizuku](https://shizuku.rikka.app/). Built for Android 15.

## Install

1. Open the [latest release](../../releases/latest) on your phone and install the APK.
2. Start Shizuku (Wireless debugging or adb).
3. Open Freeform, give the Shizuku and overlay permissions.
4. Tap an app. It opens in a floating window.

## Window controls

- Drag the title bar to move the window.
- Drag the white square in the bottom-right corner to resize.
- ◀ is Back for the app inside the window, ✕ closes the window.
- The notification has "Close all".

## How it works

A Shizuku user service (shell privileges) creates a trusted virtual display that renders into a
TextureView inside an overlay window, starts the chosen app on that display with `am start --display`,
and injects touches into it. The approach follows scrcpy's `--new-display`.

## Build

Every push to `main` builds the APK with GitHub Actions and publishes it under Releases.
The signing key in `app/freeform.keystore` is a throwaway key so updates install over each other.
