# Limitations

## Android and background operation

- Android does not guarantee that an app or child process will run forever. Jarvis uses foreground services for listening and large model downloads, but battery optimisation, memory pressure and vendor process managers can still stop work.
- The model supervisor can detect a stopped or unresponsive local server and restart it while Jarvis is active. It cannot prevent Android from killing the whole app.
- A screen-control task requires the phone to be unlocked. Sensitive actions such as sending, calling, paying or deleting require user confirmation or a physical tap, according to the action.
- The floating assistant and screen-reading features require the relevant Android permissions. Accessibility access is powerful; enable it only when you intend Jarvis to operate the phone.

## Local Qwen model

- The embedded runtime uses **Qwen2.5-1.5B-Instruct Q4_K_M**. The pinned GGUF is 1,117,320,736 bytes. Its expected SHA-256 is fixed in `RuntimeConfig`; downloads are accepted only after the file size, GGUF header and checksum are verified.
- The regular `debug` and `release` variants do not contain the model. The `preloaded` variant adds the model as an uncompressed APK asset and is intended for a self-contained ARM64 installation. The build-time APK check requires the model, licence and native runtime, verifies the model checksum, and rejects an APK larger than 2 GiB.
- Pull-request builds use the Android debug key for easy testing. Tagged releases sign both the regular and preloaded APKs with the same configured release keystore, so either variant can update an installation signed with that key.
- On first launch of the preloaded variant, Jarvis copies the embedded model into its private app storage and verifies it again. Allow a little more than 1.1 GB of free internal storage for this copy. No model-server download is needed on the phone for that variant.
- The regular variant downloads from the pinned Hugging Face revision over HTTPS. It supports byte-range resume, retries interrupted transfers, checks available storage and refuses untrusted redirect hosts, nonstandard HTTPS ports and HTTP downgrade redirects. If the provider is unreachable from the current network or VPN, the partial file is retained and the user can retry.
- The model is deliberately small. It is useful for offline chat and simple requests, but is less capable than larger cloud models and can make mistakes on long, multi-step phone-control tasks. Review actions until you trust the behaviour.
- Loading the model requires more than the GGUF file's disk size in RAM because the runtime, context and KV cache also use memory. Actual use depends on the phone, context length and runtime settings; Android may stop the process under memory pressure.
- The Android native runtime is built for ARM64 by the CI workflow. Build configuration and unit tests do not replace installation and runtime testing on the target phone. Startup speed, sustained token speed, battery use and long-running stability still need physical-device verification.

## Speech and language

- Russian wake-phrase and command recognition use the local T-One CTC model. The recognition audio for this path stays on the phone.
- Russian spoken replies use Android system TTS with the `ru-RU` locale by default. A Russian system voice must be installed. Optional cloud voices depend on the provider and selected voice.
- The bundled Kokoro voice is English-only and is not used for Russian replies. Optional English wake phrases use the English keyword model; the default wake phrase is «Привет, Джарвис».
- Real-world wake-word accuracy, false activations, screen-off reliability and battery consumption must be measured on each target phone and in the user's environment.

## Privacy and security

- API credentials are encrypted at rest with an AES-GCM key held by Android Keystore. Local runtime requests use a randomly generated API key and a private filesystem socket; the runtime is not intentionally exposed on a public TCP interface.
- Screenshots and sharing saved memory with cloud models are opt-in. When a cloud model is selected, the screen content required for the task is sent to that provider. Offline mode keeps model inference on the phone, but Android system services such as TTS remain subject to Android's own implementation.
- Crash reports are stored locally after redaction. Sharing a report requires an explicit user action; review it before sending.

## Feature boundaries

- Jarvis cannot reliably operate every third-party app. Layout changes, ads, consent dialogs, sign-in prompts and app-specific restrictions can interrupt screen tasks.
- The assistant may draft text but does not silently bypass confirmation gates for sensitive actions.
- Whole conversations are not retained as a searchable chat archive. Saved notes, taught preferences and task history are separate local features with their own settings.
- A successful unit-test run or APK build does not prove wake-word reliability, model performance, UI correctness, or safe operation on a physical phone.
