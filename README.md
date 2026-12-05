# Ink: More Voices (Android)

Free, open-source neural voices for Android, installed as a system text-to-speech engine that any app
can read aloud with.

Ink: More Voices for Android is a fork of
[Piper App for Android](https://github.com/piper-tts-apps/piper-app-android) by Ihor Shevchuk. It is the
Android twin of [Ink: More Voices for iPhone, iPad and Mac](https://github.com/Steve2Go/ink-piper).

## Why it exists

Its one purpose is to make these voices easier to find and install for people who aren't technical.
The original app is excellent, and everything that speaks here is its work. But a new user opening it
meets some two hundred voices named after research datasets, voices that can't be used in every
setting, and packs whose contents are anonymous ids. This fork changes only that:

- a shorter, curated voice list (the same `voices.json` the Apple app uses, built by its
  `Scripts/curate_voices.py`)
- plain names in place of dataset names, and named voices inside packs
- every voice of a pack offered to the system as a voice of its own
- packs with mixed accents listed under each language they contain
- links other apps can use to send people straight to a language or a voice

It is renamed and uses its own application id (`org.inkreader.voices`) so it can be installed beside
the original. If you are comfortable choosing voices yourself, use the original app: it offers more of
them.

## Use it from your own app

The voices it installs are ordinary system text-to-speech voices, and the app can be opened at a
language or a voice with a simple link, returning to your app when the voice is ready. Any app is
welcome to use both. The links and the voice catalogue are the same on both platforms and are
described in the Apple repository's
[INTEGRATION.md](https://github.com/Steve2Go/ink-piper/blob/main/INTEGRATION.md). What differs on
Android:

**Speaking with an installed voice.** The app is a text-to-speech engine. Bind to it by package name
and use its voices like any other engine's:

```kotlin
val tts = TextToSpeech(context, { status -> /* ready */ }, "org.inkreader.voices")
val voices = tts.voices              // android.speech.tts.Voice
tts.voice = voices.first { it.name == "en_GB-cori-medium" }
```

- `Voice.getName()` is the catalogue key for a one-voice model: `en_GB-cori-medium`.
- Each voice inside a pack is a system voice of its own, named `<key>#<speaker key>`:
  `en_GB-vctk-medium#p264`, `en_GB-semaine-medium#prudence`. The pack's bare key is not listed, but
  speaks with the pack's first voice if you ask for it.
- `Voice.getLocale()` is the language the voice is registered under: the catalogue's `system_language`
  or the speaker's `speaker_languages` entry when it has one, otherwise the model's own language.
- Android voices have no display name. Take readable names from the catalogue (`display_name`,
  `speaker_names`, `pack_name`), as INTEGRATION.md describes.
- A catalogue voice is installed when `tts.voices` contains its name (for a pack, a name starting
  with `<key>#`). No shared storage is involved.

**Finding out whether the app is installed.** Declare the package (and, to bind to the engine on
Android 11 and later, the text-to-speech service action) in your manifest:

```xml
<queries>
    <package android:name="org.inkreader.voices" />
    <intent>
        <action android:name="android.intent.action.TTS_SERVICE" />
    </intent>
</queries>
```

```kotlin
val installed = packageManager.getLaunchIntentForPackage("org.inkreader.voices") != null
```

**Opening the app.** Open the same links with an `ACTION_VIEW` intent:

```kotlin
startActivity(Intent(Intent.ACTION_VIEW,
    Uri.parse("inkvoices://open?voice=en_GB-cori-medium&L=en-GB&callback=myapp%3A%2F%2Fvoice-installed")))
```

**Returning to your app.** The callback link is opened with an `ACTION_VIEW` intent, with `voice`
(the catalogue key) and `id` (the system voice name, ready for the lookup above) added to its query.
Give the activity that should receive it an intent filter for your scheme. A callback must be another
app's link: `http`, `https`, `file`, `content`, `intent`, `tel`, `sms`, `mailto`, `market` and
`inkvoices` links are ignored. If the download fails or is cancelled, the callback is not opened.

The app is not on Google Play yet. Until it is, build it from this repository to try the links.

InkReader, the reading app this fork was made for, uses exactly these links and the system
text-to-speech API, nothing else. When InkReader (`org.inkreader.app`) is installed, the voice screens
show a button that switches back to it.

## Building

Requirements:

- Android 8.0 (API 26) or later to run the app
- JDK 17
- Android SDK 36, NDK 29.0.14206865 and CMake
- the engine library, [ink-piper-kotlin](https://github.com/Steve2Go/ink-piper-kotlin) (our fork of
  piper-kotlin, on the same build tools), checked out beside this repository in a folder named
  `piper-kotlin`

The build uses Gradle 9.6 with the Android Gradle plugin 9.4 (Kotlin support is built into the plugin).

The app builds against piper-kotlin through a Gradle composite build, so the two repositories must sit
side by side:

```bash
git clone https://github.com/Steve2Go/ink-piper-android.git
git clone --recurse-submodules https://github.com/Steve2Go/ink-piper-kotlin.git piper-kotlin
```

```
piper-kotlin        - :piper-engine, :piper-utils, :piper-player
ink-piper-android   - this repository (:app, :tts-service, :voice-download)
```

Fetch the native dependencies once, from the library, then compile the eSpeak NG data into the app's
assets (not kept in git, about 31 MB):

```bash
cd piper-kotlin && ./scripts/fetch-native-deps.sh && cd ../ink-piper-android
./scripts/stage-espeak-data.sh
```

Build and test:

```bash
./gradlew :app:assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew test                    # JVM unit tests of all three modules
./gradlew :app:installDebug       # onto a connected device or emulator
```

piper-kotlin pins the NDK version in its `gradle.properties`. To build with a different one you have
installed, add `-Ppiper.ndkVersion=<version>` to the commands above.

To use the voices system-wide, choose **Ink: More Voices** as the preferred engine in the system's
text-to-speech settings (the app's Help screen has a shortcut).

## The voice list

The list the app shows is `voices.json` in the
[Apple repository](https://github.com/Steve2Go/ink-piper), read from GitHub and kept for five minutes.
It is generated there by `Scripts/curate_voices.py`: the upstream catalogue, with voices left out
whose terms don't clearly allow general use, and the readable names, packs and recommendations added.
Each voice keeps its own licence, shown in the app and in the file's `license` field. A few voices are
included under non-commercial terms; they are named in that script.

Model files are downloaded from Ihor Shevchuk's
[catalogue](https://huggingface.co/IhorShevchuk/piper1-voices-fp16-quantized), unless a voice names
another address.

### Voice credits

- **Australian English Voice Pack** (`en_AU-librivox-medium`): trained and published by
  [Data Craftsman Australia](https://huggingface.co/DataCraftsmanAustralia/piper-en_AU-librivox-medium)
  under CC BY 4.0, from public-domain LibriVox recordings by the readers `son_of_the_exiles`, `jenno`,
  `lucy_burgoyne_1950_2014`, `magdalena`, `algy_pug`, `timothy_ferguson`, `howard_skyman`,
  `ophelia_darcy`, `kirsty_leishman` and `jane_bennett`. It was built on the Jenny TTS dataset: the
  base voice is **Jenny (Dioco)**. The copy of its config in the Apple repository's `voices/` adds the
  dataset name, language and quality this app needs; nothing else is changed.
- **Jenny Dioco**: Jenny (Dioco), <https://github.com/dioco-group/jenny-tts-dataset>.

Every other voice's source and licence is in its catalogue entry and shown in the app.

## Project structure

- `:app` – the screens: languages and search, voice detail, Settings, Help, the reader, and the
  `inkvoices://` links
- `:tts-service` – the Android `TextToSpeechService` that provides the system voices
- `:voice-download` – the voice list, downloads (resumable, verified) and samples
- `piper-kotlin` (sibling repository) – `:piper-engine` (JNI over libpiper), `:piper-utils`,
  `:piper-player`

## Licence

GPL-3.0, as the original app and the engine it uses (Piper, eSpeak NG). See [LICENSE](LICENSE).

Modified from the original project from December 2026.

## Credits

- [Piper App for Android](https://github.com/piper-tts-apps/piper-app-android) and
  [piper-kotlin](https://github.com/piper-tts-apps/piper-kotlin) by Ihor Shevchuk: the app this is a
  fork of, and its engine library.
- [Piper](https://github.com/OHF-Voice/piper1-gpl) by the OHF-Voice community, and
  [eSpeak NG](https://github.com/espeak-ng/espeak-ng).
- The people who recorded, trained and published each voice; see the voice credits above and each
  voice's licence in the app.
