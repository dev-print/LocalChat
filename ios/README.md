# LocalChat for iOS (Unsigned IPA via GitHub Actions)

This folder contains a lightweight SwiftUI iOS client for **LocalChat** that:
- Automatically discovers your Android LocalChat host on the same Wi-Fi via **Bonjour (`_localchat._tcp`)**.
- Lets you manually enter or switch host IP/URL (`192.168.x.x:8080`) and remembers the last host.
- Opens the full real-time **LocalChat** web app (SSE, groups, replies, reactions, typing indicator, file/image previews, drag/upload, share code modes).
- Includes proper iOS Local Network, Bonjour, Camera, Photo Library, and Microphone permissions plus the custom LocalChat app icon.

## How to Build the Unsigned `LocalChat.ipa`

1. Push this repository to **GitHub**.
2. Open your repo on GitHub → **Actions** tab.
3. Select **Build Unsigned iOS IPA** (runs automatically on pushes to `ios/`, or click **Run workflow** manually).
4. Once finished (~1–2 minutes), download **`LocalChat-unsigned-ipa`** from **Artifacts** and unzip it to get **`LocalChat.ipa`**.

## How to Install on Your iPhone

Install `LocalChat.ipa` using any sideloading tool:
- **AltStore** / **SideStore**
- **Sideloadly**
- **TrollStore** (if supported on your iOS version)

> Keep **LocalChat** running on your Android phone (its foreground service stays active in the background) while using the iPhone app on the same Wi-Fi.
