# OWO TIK

**A video / audio / picture downloader for Android that tells you what a download will cost *before* it uses your data.** *Grab it, keep it.*

Built for people on phone hotspots and data bundles, where every MB counts.

<p align="center">
  <img src="docs/screens/light.png" width="36%"> &nbsp; <img src="docs/screens/dark.png" width="36%">
</p>

Part of the **OWO** family, alongside [OWO Planner](https://github.com/StarScientist7/owo-planner), [OWO Volt](https://github.com/StarScientist7/owo-volt), [OWO Buzz](https://github.com/StarScientist7/owo-buzz), [OWO Sentinel](https://github.com/StarScientist7/owo-sentinel), [OWO DROP](https://github.com/StarScientist7/owo-drop), and the desktop [OWO Match Centre](https://github.com/StarScientist7/DLS-match-centre).

## Why

Most downloaders start pulling the file as soon as you tap. On a 1 GB bundle, that's a gamble. OWO TIK asks the site first and shows you:

```
Pharrell Williams - Happy (Official Video)
Length 4:00  ·  1080p
≈ 54.9 MB   data it will use
```

Too much? Tap **Lower** for 720p / 480p / 360p and see the new size. On mobile data, **Queue it for free Wi-Fi** saves the link and downloads it by itself the next time you're on unmetered Wi-Fi.

## Features

- **Share → OWO TIK** from TikTok, YouTube or any app; clipboard links fill in automatically
- **Video** up to 1080p MP4 (H.264 + AAC, plays everywhere) · **Audio** MP3 with cover art and tags · **Picture** at original quality
- **Song search:** type a name instead of pasting a link
- **Listen or watch first:** tap ▶ on a search result to preview it before you download, and switch between video, audio and picture right there. On mobile data, TIK asks first
- **Just a part of it:** pick a start and an end, and keep only that piece
- **The show goes on:** the preview keeps playing when you leave TIK or the screen goes off, and goes quiet for calls
- **OWO dances to the song** in the preview: somersaults for a lively one, a slow sway for a sad one
- **WhatsApp Status saver:** see a status full screen, save it, or repost it
- **Made for your Status:** share any save, or turn it into a clip of up to 40 seconds: a song becomes a spinning record, a video keeps its own picture, and OWO dances along
- **OWO stickers** for WhatsApp, for everyday chats
- **Easy to pass on:** a QR code to scan, a link, or the app itself sent phone to phone with no data
- **Cards worth showing off:** your year in TIK, and how much mobile data the Wi-Fi queue saved you
- **Data preview** before every download, with step-down quality
- **"You already downloaded this"** warning, even when the link looks different (`youtu.be`, `?si=` tracking, Shorts…)
- **Unmetered-Wi-Fi queue**: uses Android's JobScheduler; half-finished downloads resume instead of starting over
- **Short Wi-Fi drops** don't ruin a download: it carries on from where it stopped
- Live progress with speed and ETA, runs in the background, with **Open** when done
- Saves to `Movies/`, `Music/`, `Pictures/` → `OWO TIK`, so your gallery and music player see the files
- **A media lab look:** video is a **film strip** that rolls while it downloads, audio is a **vinyl record** that spins with its cover art while the tonearm glides inward, and a picture is a **Polaroid** that develops from grey to colour
- **Your shelf:** all your downloads, newest first or A to Z, as reels, records and Polaroids with real thumbnails (songs show their cover art); tap one to open it
- **Meet OWO:** a little character who lives in the header. He hums, naps at night, DJs, takes photos and looks at your favourite downloads on a hologram. He comments on what you do ("enjoy your song 🎧"), celebrates every 5th download, and shares a fun fact if you're idle. Tap him to say hi, or pick him up and drop him
- **A short tour** on first launch, and occasional "did you know?" tips
- **Sounds** for paste, saved and failed (quiet when your phone is on silent; switch them off in About)
- Files you deleted in the gallery disappear from the shelf too
- Follows the phone's light / dark mode
- **Updates itself:** when a new version is out, it offers it in the app (no GitHub hunting). On free Wi-Fi it downloads the update in the background, so installing is one tap
- **yt-dlp stays fresh by itself**, so downloads keep working when a site changes
- Works with [any site yt-dlp supports](https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md)

## Install

1. Download the latest APK from **[Releases](../../releases)**: pick `arm64-v8a` (most phones) or `armeabi-v7a` (older 32-bit phones).
2. Open it and allow "install unknown apps" when Android asks.
3. First launch takes a few seconds while the engine unpacks.
4. If a download fails, connect to Wi-Fi, open TIK again so it can refresh itself, then retry.

> On TECNO / Infinix / itel (HiOS/XOS) and some other phones, set **App info → Battery → No restrictions** so the background queue isn't killed.

Requires Android 10+.

## Build

```bash
git clone https://github.com/StarScientist7/owo-tik && cd owo-tik
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
JAVA_HOME=/path/to/jdk-17 ./gradlew assembleDebug
# APKs: app/build/outputs/apk/debug/
```

The UI is plain Android views and Kotlin, with no XML layouts and no Compose. The download engine is [youtubedl-android](https://github.com/JunkFood02/youtubedl-android) (bundled Python + yt-dlp + ffmpeg).

## Use it responsibly

OWO TIK is for content you have the right to download: your own uploads, Creative Commons, public domain, or where the platform and creator allow it. Respect copyright and each site's terms of service.

## Privacy

Your downloads, history and settings stay on your phone. No account, no ads, no location tracking.

To power the **♥ love tracker** in About (how many phones and computers use OWO TIK right now, and ever), the app sends a few **anonymous** numbers to the OWO stats server (Google Firebase):

- a random ID made on first launch (not linked to your name, number, Google account or phone serial)
- once a day: the app version, your country (from the mobile network or SIM, not GPS), phone model, Android version, how many times you opened the app, and how many files you saved that day
- while the app is on screen: a tiny "I'm here" ping every 3 seconds, so the live count stays accurate (about 2 MB per hour of screen time; nothing when the app is closed)
- when you use **Add a site**: just the website's name (for example `example.com`), once per phone, so STAR can see which sites people want most. Never the link or the video

When you share a file, a card or the link, TIK fills in a short text with the download page's address and your invite code. You can edit or delete it before you send. TIK never sends anything by itself, and never looks at your contacts.

Only the developer can read the daily numbers; other phones only see the two totals in the love tracker.

## Support OWO ♥

OWO apps are free, with no ads, made by one person. If one of them made your day easier, a small tip helps keep them coming.

A worldwide tip jar is on its way ☕ Until then, the kindest tip is free: share OWO with a friend.

## Credits & licence

- [yt-dlp](https://github.com/yt-dlp/yt-dlp) (Unlicense)
- [youtubedl-android](https://github.com/JunkFood02/youtubedl-android) (GPL-3.0)
- FFmpeg, Python
- Fonts: [Space Grotesk](https://github.com/floriankarsten/space-grotesk) and [Caveat](https://github.com/googlefonts/caveat) (SIL Open Font Licence 1.1, see `app/src/main/assets/fonts/OFL.txt`)

OWO TIK is free software under the **GNU GPL v3.0**. See [LICENSE](LICENSE).
