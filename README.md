# TalkType

TalkType is a personal Android dictation overlay. Open a text field, tap the microphone bubble, speak, and tap again to prepare your message.

## Setup

1. Allow microphone access and enable TalkType in Android Accessibility. Some phones require **App info → Allow restricted settings** first.
2. Open **Try TalkType here** to practise. Optional: add your own Gemini and/or Groq API keys under the AI and Speech sections.
3. Review **Privacy** before enabling screen context. It can send visible text from the current screen to an online provider.

## Features

- Phone speech, Groq Whisper and Gemini audio, with fallbacks; available engines depend on keys, connectivity and provider limits.
- Clean, Formal, Casual, Chill and Hostile tones; per-app tones; emoji preferences; translation; and a personal vocabulary.
- Customisable floating bubble, Bluetooth microphone support, message history and short-lived undo.
- Private mode turns off TalkType cloud processing, screen context and new history. It requests offline phone speech, but the phone's recognition service controls whether it actually works offline. Offline translation models may need an internet download.
- Screen context defaults to off for new installations. Existing choices are preserved. History can be disabled, individual entries deleted or the full history cleared. Exact Android package names can be excluded in Privacy.
- API keys are encrypted using Android Keystore; device backups are disabled for the app. If the encryption key is lost, keys must be entered again.
- If the original text field is no longer focused, the message is copied instead of being inserted into a different field. Check the destination before pasting.

## Updates and development

Pushes to `main` publish an APK to the GitHub latest release. Pull requests run a separate build check without publishing. The existing release signing key is public and is only appropriate for personal sideload use. A private signing and migration plan is needed before wider distribution; changing keys can prevent upgrades over existing installs.

The app requests offline speech where configured; actual offline support depends on the device and downloaded language packs. Offline translation starts from English, and translation failures leave the original text in place with a warning.
