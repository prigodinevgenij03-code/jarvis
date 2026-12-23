<div align="center">

<img src="docs/images/icon.png" alt="Jarvis" width="96" />

# Jarvis

**A voice assistant for Android that uses your phone for you.**

Say *"Привет, Джарвис, напиши, что я уже в пути"* and Jarvis opens the app, finds the chat, drafts the message and lets you review and tap Send on your phone. It works with local Qwen and connected AI APIs.

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#requirements)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)


[Download](#install) · [Features](#features) · [How it works](#how-it-works) · [Contributing](CONTRIBUTING.md)

<br />

<img src="docs/images/home.png" alt="Home screen" width="200" />&nbsp;
<img src="docs/images/models.png" alt="Models" width="200" />&nbsp;
<img src="docs/images/settings.png" alt="Settings" width="200" />&nbsp;
<img src="docs/images/downloads.png" alt="Setup" width="200" />

</div>

---

## Table of contents

- [Why Jarvis?](#why-jarvis)
- [Features](#features)
- [Install](#install)
- [First-time setup](#first-time-setup)
- [AI providers](#ai-providers)
- [How it works](#how-it-works)
- [Voice speed](#voice-speed)
- [Building from source](#building-from-source)
- [Project structure](#project-structure)
- [Privacy and safety](#privacy-and-safety)
- [Limitations](#limitations)
- [Roadmap](#roadmap)
- [Contributing](#contributing)
- [Acknowledgements](#acknowledgements)
- [License](#license)

## Why Jarvis?

Phone assistants can answer questions, but most of them can't use your apps for you. Jarvis can. It reads the screen through Android's accessibility service, decides what to tap and type with the AI model you choose, and keeps going until the job is done.

- **Hands-free.** Wake word detection, speech recognition and the voice all run on the phone.
- **Your choice of model.** Use Claude, OpenAI, Gemini, Groq or OpenRouter, or keep everything at home with LM Studio or Ollama.
- **Works with any app.** Jarvis uses apps the way you do, so it doesn't need special integrations.
- **Open source** under the GNU GPL v3.

## Features

### Voice and conversation
- **"Привет, Джарвис" wake phrase.** The Russian T-One CTC model from [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) recognizes both the wake phrase and commands on the phone. The microphone audio is not sent to Google.
- **Talk naturally in Russian.** Say "стоп" or "остановись" to interrupt. After it answers, carry on without the wake phrase ("...и скажи, что я задержусь"); it remembers the last few exchanges. Russian task controls include "отмени", "перенеси в фон" and "что ты сейчас делаешь".
- **One-breath commands.** "Привет, Джарвис, включи фонарик" works without waiting for a prompt. If you pause after the wake phrase, it asks "Слушаю вас".
- **Offline Russian speech recognition** with the streaming T-One CTC model. Quiet voices are boosted automatically; the Russian wake phrase and commands stay on-device and do not require Google's recognizer.
- **Russian voice output.** The default is Android's system TTS with an explicit ru-RU locale. You can also configure a compatible cloud voice. The bundled Kokoro model is English-only and is not selected for Russian replies.
- **A voice that keeps up with the conversation.** Kokoro starts speaking after the first clause of a reply and makes each next sentence while the current one plays, so there is no silence between them. It measures how fast your phone makes speech and adjusts to it. See [Voice speed](#voice-speed).
- Jarvis uses the phone's echo cancellation and tells its own voice apart from yours, so it doesn't interrupt itself.

### Phone control
- Taps, long-presses, types, scrolls, swipes, presses Back/Home and opens apps.
- Can take screenshots for vision models when the screen text isn't enough.
- Asks you a spoken question when it needs to, for example *"Which Sarah, Sarah Jones or Sarah Lee?"*
- Wakes the screen and asks you to unlock when the phone is locked.

### Show me how

With phone control enabled, say or type “Jarvis, show me how to change text size”, “show me how to use dark mode”, or “show me how to change notifications for Clock”. Jarvis opens Android Settings and outlines the control for you to use. For text size, it follows you from Display to the font slider. You can scroll to find a setting or leave Settings to end the guide. The guides run offline.

### Share to Jarvis

Select a passage in another Android app, tap **Share → Jarvis**, and review or edit the text. Choose **Read aloud**, **Summarize**, or **Draft a reply**. You can edit and copy the result back to the original app. A shared URL is treated as text.

Sharing works with the assistant switched off and without microphone or phone-control permissions. It uses your configured voice and AI mode. In **Offline** mode, reading uses the downloaded Kokoro voice and summaries and drafts use the installed on-device model. Shared passages and results stay out of task history.

**Turn a message into a plan.** Share “Dinner Friday at 7 at Priya’s, bring the charger” and tap **Create event**. Review the title, place and packing list, confirm which Friday, and choose a local time. **Open event in calendar** opens a draft to save. **Draft packing reminder** opens a separate calendar entry 30 minutes earlier. Choose the alert and save each entry in your calendar. Planning works offline without a model. Automatic extraction recognizes common English dates and times. You can fill in every field yourself.

### Personal routines

In **Home → Routines**, run **Study time** to set media volume to 20% and ask your clock app to start a 25-minute timer. Tap the routine name to edit it. **Add your notes app** lets you choose which installed app should open next.

Choose **Create your own** to name a routine and arrange up to five actions. Tap a step to change, move, or remove it, then choose **Preview and save**. Say “Hey Jarvis, study time”, type the name on Home, or tap **Run**. You can also say “run routine” followed by its name.

Routine steps run locally on an unlocked phone. If a step fails, Jarvis tells you which step stopped. Say or type “continue routine” to skip it and run the remaining steps, or “cancel” to stop. A new command or locking the phone clears a paused routine.

### Many models, with backups
- Add as many models as you like and star one as the primary.
- **Backup models.** If the primary fails mid-task (offline, out of credit, server down), the next one takes over and is told what's already been done.
- Each model has a **Test connection** button.

### Built for everyday use
- **Floating bubble.** Outside the app, a small orb waits at the edge of the screen: tap it to talk, drag it anywhere, hold it to open Jarvis. It can be switched off in Settings.
- **Dynamic Island.** A black pill just below the camera shows what Jarvis is doing. Its sound bars move with your voice while it listens, and its border lights up and moves with Jarvis's voice while it talks. Tap it to open a card with the task, live progress and buttons to stop or open the app.
- Runs as a foreground service, and can start at boot.
- A setup walkthrough covers permissions, phone control, battery settings and downloads.
- **"About you" notes** help with names, e.g. *"My wife is saved as 'Amaka' in WhatsApp."*
- **Tips for apps** tell the model how an app is laid out, e.g. *"WhatsApp: the search icon is at the top right."* A few common apps have tips built in.
- **Crash reports.** If the app crashes, the next launch offers a report you can share.

<div align="center">
<img src="docs/images/island-listening.png" alt="Island while listening" width="260" />&nbsp;&nbsp;
<img src="docs/images/island-speaking.png" alt="Island while speaking" width="260" />
<br /><br />
<img src="docs/images/island-expanded.png" alt="Island expanded" width="420" />
</div>

## Install

### Requirements
- Android 8.0 (API 26) or newer.
- An Android phone using `arm64-v8a` (64-bit ARM). This personal build ships only that ABI to reduce build time and APK size; 32-bit ARM and x86_64 devices are not supported by this build.
- About 300 MB of free space: the app plus 175 MB of voice models, downloaded in the app.
- An API key for a cloud model, **or** a computer running LM Studio or Ollama.

### Download
1. Get the latest ARM64 APK from [**Releases**](https://github.com/prigodinevgenij03-code/jarvis/releases).
   - Choose `*-arm64-v8a-preloaded.apk` for the self-contained build with Qwen already inside (about 1.15 GB).
   - Choose `*-arm64-v8a.apk` for the smaller build, which downloads the model from Hugging Face when needed.
2. Open it on your phone. If asked, allow your browser or file manager to **install unknown apps**.
3. Open Jarvis and follow the setup walkthrough. The preloaded build copies Qwen into private app storage on first launch, so keep about 1.2 GB free.

> Jarvis is not on the Play Store. Google restricts apps that use the accessibility service the way Jarvis does, so it's distributed for sideloading.

## First-time setup

The walkthrough guides you through each step and ticks it off when it's done. You can run it again from Settings.

| Step | What it's for |
|---|---|
| **Microphone and notifications** | Hearing "Привет, Джарвис" and showing the status notification. |
| **Phone control** (accessibility service) | Reading the screen and tapping and typing for you. On Android 13+ you may see *"Restricted setting"*. Fix it in *Settings → Apps → Jarvis → ⋮ → Allow restricted settings*, then try again. |
| **Background running** | Stops Android from closing Jarvis. On Samsung, Xiaomi, Huawei and similar phones, also set Jarvis to *Unrestricted* in its battery settings. |
| **Downloads** (about 123 MB, use Wi-Fi) | Russian T-One model for both the wake phrase and commands. The English keyword model and Kokoro are optional extras and are not needed for Russian. |
| **A model** | Choose a provider, paste a key, and tap *Test connection*. |

<div align="center">
<img src="docs/images/onboarding.png" alt="Welcome" width="200" />&nbsp;
<img src="docs/images/model-edit.png" alt="Adding a model" width="200" />
</div>

## AI providers

| Provider | Default model | Notes |
|---|---|---|
| **Claude** (Anthropic) | `claude-opus-5-5` | Uses the official Anthropic Java SDK. The *Effort* setting trades speed for care; *Low* is noticeably faster for simple tasks. |
| **OpenAI** | `gpt-5` | Any model on your account that supports tool calling. |
| **LM Studio** | `local-model` | Use an HTTPS reverse proxy with a certificate trusted by the phone, then enter its `/v1` URL. Pick a model that supports tool calling, such as Qwen 3 or Llama 3.1+. |
| **Ollama** | `qwen2.5:14b` | Expose the local Ollama listener through a trusted HTTPS reverse proxy and enter its `/v1` URL. |
| **OpenRouter, Gemini, Groq, Custom** | editable | Any OpenAI-compatible `/chat/completions` endpoint with tool calling. |

Small local models struggle with long, multi-step phone tasks. If results are unreliable, try a bigger model, or turn on screenshots with a vision model.

## Instant commands, memory and AI modes

Simple Russian commands run without the AI model, so they are fast and work offline: "открой YouTube", "назад", "прокрути вниз", "прибавь громкость", "включи фонарик", "поставь таймер на 5 минут", "сколько сейчас времени", "найди пиццерию". Anything else goes to the AI as before.

- **AI mode** (Settings > Assistant): *Auto* chooses between local Qwen and configured cloud models; *Online* prefers the cloud; *Offline* never leaves the phone. Say "автоматический режим", "онлайн-режим" or "автономный режим" to switch.
- **Memory**: "when I say yt, open YouTube", "remember that I prefer short answers", "forget my wifi name", "what do you remember". Manage everything in Settings > Assistant > Memories. It stays on the phone.
- **On-phone model**: Offline mode uses the built-in Qwen runtime. Download the Qwen model and the Russian T-One speech model before going fully offline. Russian speech recognition and the wake phrase run on-device; Android must also have a Russian ru-RU system voice installed for spoken replies. For an optional HTTPS Termux profile in Auto or Online mode, see [docs/INSTALL.md](docs/INSTALL.md).
- Design notes and honest limits: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/LIMITATIONS.md](docs/LIMITATIONS.md).

## How it works

```mermaid
flowchart LR
    A["Microphone"] --> B["Russian wake phrase<br/>(on device)"]
    B --> C["Russian speech to text<br/>(on device)"]
    C --> D{"Agent loop"}
    D -- "read screen" --> E["Accessibility<br/>service"]
    E -- "numbered list of<br/>on-screen elements" --> D
    D -- "screen + task" --> F["AI model<br/>(Claude, OpenAI, local…)"]
    F -- "next action:<br/>tap 12, type, scroll…" --> D
    D -- "perform action" --> E
    D -- "finished" --> G["Russian Android TTS<br/>(or configured cloud voice)"]
```

1. **Listen.** One microphone stream feeds the Russian ASR model. It recognizes "Привет, Джарвис" locally and reuses the buffered audio for the command, so the first words after the wake phrase are not cut off.
2. **Look.** The accessibility service turns the current screen into a compact numbered list, like `[12] Button "Send"`.
3. **Think.** The model gets the task, the screen and a set of tools: `tap`, `type_text`, `scroll`, `swipe`, `open_app`, `press_key`, `look_at_screen`, `ask_user`, `finish` and more. It picks one action.
4. **Act.** Jarvis performs the action, reads the screen again and repeats until the model calls `finish`.
5. **Reply.** The result is spoken aloud and shown on the task island.

## Voice speed

Kokoro is a large model, and on many phones it makes speech only about as fast as it plays. Jarvis is built around that, so a reply sounds continuous instead of stopping and starting.

| | Before | Now |
|---|---|---|
| Wait before the second sentence of a streamed answer | 2.7 s | 0.2 s |
| First sound, for a reply that opens with a long sentence | 9.2 s | 2.0 s |
| Total silence inside that reply | 5.4 s | 2.1 s |

Measured with the real Kokoro model (int8, 4 threads) on a desktop CPU where it makes speech about as fast as it plays, which is roughly a phone that only just keeps up. Times on a phone will differ.

How it gets there:

- **The next sentence is made while this one plays.** Speech is made on one thread and played on another. For a streamed answer, Jarvis hands Kokoro the sentence that comes next, so it is ready when the current one ends.
- **Speech starts after the first clause.** A reply is cut into pieces. The first is at most 40 characters, cut at a comma where there is one, so the first sound doesn't wait for a whole sentence.
- **Pieces fit the phone.** Kokoro times itself as it speaks. A piece is only as long as can be made before the speech already waiting runs out. On a fast phone pieces grow to 150 characters. On a phone that makes speech slower than it plays they stay at 60 or fewer, so the pauses that can't be avoided are short and mostly fall at commas and full stops.
- **Lighter on modest phones.** The model runs on the phone's fast cores only (2 to 4 threads). On phones with 4 GB of memory or less it makes shorter pieces, which need less memory.

After a voice preview, Settings tells you if Kokoro takes longer to make speech than to play it on your phone. If it does, a cloud voice or the phone's own voice won't pause.

## Building from source

You need **JDK 17+** and the **Android SDK** (API 35). Android Studio provides both.

```bash
git clone https://github.com/judejulius/jarvis.git
cd jarvis
./gradlew assembleDebug        # standard APK; downloads sherpa-onnx on first build
./gradlew assemblePreloaded   # self-contained arm64 APK with Qwen 2.5 1.5B Q4_K_M inside
adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk

# Self-contained APK output:
# app/build/outputs/apk/preloaded/app-arm64-v8a-preloaded.apk
```

Run the tests:

```bash
./gradlew testDebugUnitTest    # UI flows, crash safety, layout checks; screenshots go to app/build/screenshots
./gradlew lintDebug
```

You can also run the voice pipeline against the real speech engine and models on your computer. See [CONTRIBUTING.md](CONTRIBUTING.md#real-engine-tests).

## Project structure

```
app/src/main/java/com/jarvis/assistant/
├── agent/
│   ├── PhoneAgent.kt              # the agent loop, system prompt and tools
│   ├── Llm.kt                     # ChatSession interface and connection test
│   ├── AnthropicSession.kt        # Claude via the official SDK
│   └── OpenAiCompatibleSession.kt # OpenAI, LM Studio, Ollama, OpenRouter, Gemini, Groq
├── accessibility/
│   ├── JarvisAccessibilityService.kt  # taps, typing, gestures, screenshots
│   └── ScreenReader.kt                # screen → numbered element list
├── voice/
│   ├── VoiceInput.kt         # microphone, wake word and offline speech recognition
│   ├── MicGain.kt            # lifts a normal or quiet voice to the level the models expect
│   ├── Kokoro.kt             # on-device neural voice
│   ├── SpeechChunks.kt       # cuts text into short pieces so speech starts sooner
│   ├── SpeechPacer.kt        # sizes each piece to how fast this phone makes speech
│   ├── Cpu.kt                # how many threads the voice model uses (the phone's fast cores)
│   ├── CloudVoice.kt         # Gemini, OpenAI, ElevenLabs, Fish Audio and OpenAI-compatible voices
│   ├── AudioOut.kt           # shared speaker output, interruption and loudness for the island
│   ├── Voice.kt, SystemVoice.kt
│   ├── CommandListener.kt    # Google speech recognizer fallback
│   └── ModelDownloader.kt    # downloads and safely unpacks the models
├── service/
│   ├── JarvisService.kt      # foreground service: wake → listen → act → reply
│   └── BootReceiver.kt
├── ui/                       # Home, Models, Settings, onboarding, task island
├── Settings.kt               # preferences, providers and model profiles
└── CrashReporter.kt
```

## Privacy and safety

- **Voice privacy.** Wake-word detection runs on your phone. In Auto and Online modes, the system speech recognizer may send audio to the recognizer provider.
- **What gets sent:** while a task is running in Auto or Online mode, accessible text from the active app is sent to the model provider you selected. Screen images are sent only when screenshots are enabled; screenshots are off by default. A cloud voice provider receives the sentences it speaks. Choose Offline mode to keep assistant processing on-device.
- **Task history** stores action descriptions locally when **Remember what tasks I have done** is enabled. Related task titles can be shared with a cloud model only if cloud memory sharing is enabled. Replay steps stay on the device.
- **Upgrading an existing profile.** Re-enter its API key once so Jarvis can associate the credential with the selected provider and server. Saved HTTP model or voice URLs must be changed to HTTPS.
- **API keys** are encrypted at rest with AES-GCM using a non-exportable Android Keystore key. They are sent only to the provider configured for that key. Personal notes and task memory remain in app-private storage; they are not currently encrypted with a separate app-level database key.
- **Confirming actions.** Contact calls require a spoken confirmation naming the contact and number unless you explicitly turn that setting off. Sensitive buttons and every switch or checkbox require you to review the screen and physically tap the control yourself. A general spoken “yes” does not authorize later actions.
- **Automation limits.** Coordinate taps, long presses and raw swipes are disabled. Text on screen is treated as untrusted content, not instructions, but models can still make mistakes. Stay attentive while Jarvis operates, and stop a task at any time from the task island or notification.

Found a security problem? Please see [SECURITY.md](SECURITY.md).

## Limitations

- **Android only.** iOS doesn't allow one app to control others.
- **The phone must be unlocked** for Jarvis to act. Android doesn't allow accessibility actions behind the lock screen.
- **Wake word accuracy** was measured with synthetic speech (18/18 detected, 0/60 false alarms on sound-alike phrases). Real rooms are noisier. The mic button and the notification's *Talk* button always work.
- **Android 14+** may block a microphone service from starting at boot. If so, open the app once.
- **Interrupting** works best on phones with good echo cancellation (most recent phones). With the speaker very loud, "stop" may occasionally need repeating; tapping the island always works.
- **Battery:** listening for the wake word uses a little power continuously.

## Roadmap

Ideas we'd love help with:

- [ ] More languages for the wake word, speech recognition and voice
- [x] Custom wake phrases. The default is «Привет, Джарвис». In **Settings → Listening → Wake phrase**, you can add a supported English phrase as an optional extra or clear it to restore the Russian default.
- [ ] 32-bit ARM and x86_64 variants (the personal build currently targets arm64-v8a only)
- [x] Task history with replay of each step. Open **Home → Task history**, choose a task, and use **Previous** and **Next** to review what happened. The latest 100 saved tasks stay on your phone. You can delete individual entries, clear the history, or turn off recording in Settings.
- [x] Per-app tips that help the model. Common apps such as WhatsApp, YouTube and Gmail have built-in tips. Add your own in **Settings → About you → Tips for apps**, one per line, e.g. `WhatsApp: the search icon is at the top right`.
- [x] Translations of the app interface. The app includes English, Hindi and Russian resources; Russian is the default language for the assistant and voice interaction. See [CONTRIBUTING.md](CONTRIBUTING.md#translating-the-app) to add another language.

## Contributing

Contributions are welcome: bug reports, testing on more phones, new providers, translations and code. See **[CONTRIBUTING.md](CONTRIBUTING.md)** for how to build, test and send a pull request. Everyone taking part is expected to follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## Acknowledgements

Jarvis is built on these open-source projects and models. Each keeps its own licence.

| Project | Used for | Licence |
|---|---|---|
| [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) | On-device wake word, speech recognition and text-to-speech engine | Apache-2.0 |
| [Kokoro-82M](https://huggingface.co/hexgrad/Kokoro-82M) | Optional English-only on-device voice | Apache-2.0 |
| [Zipformer keyword spotter](https://k2-fsa.github.io/sherpa/onnx/kws/index.html) (gigaspeech 3.3M) | Optional English custom wake phrase detection | See model page |
| [T-One CTC streaming Russian model](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models) | Russian wake phrase and command recognition | See model page |
| [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java) | Claude API | MIT |
| [OkHttp](https://github.com/square/okhttp) | OpenAI-compatible APIs | Apache-2.0 |
| [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/) | Unpacking model downloads | Apache-2.0 |
| [Material Components](https://github.com/material-components/material-components-android) | UI | Apache-2.0 |

The voice and speech models aren't included in this repository. The app downloads them from the sherpa-onnx releases on first use.

*Jarvis is an independent project. It is not affiliated with or endorsed by Marvel, Disney, Anthropic, OpenAI or Google.*

## License

Copyright (C) 2026 Mohammad Joud Julius.

Jarvis is free software under the [GNU General Public License v3.0](LICENSE) (GPL-3.0-only). You can use it, study it, change it and share it. If you share a changed version, or an app that includes Jarvis's code, you must release its source code under the same licence. It comes with no warranty.

To use Jarvis in a closed-source product, or anywhere you can't follow the GPL, a separate commercial licence is available from the copyright holder; open an issue to ask.

Versions up to and including commit `746f3a4` (8 December 2026) were released under the MIT License and stay available under it. See [NOTICE](NOTICE).

<div align="center">
<br />
If Jarvis is useful to you, please consider giving it a star.
</div>
