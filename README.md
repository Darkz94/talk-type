# TalkType

A personal, free voice-to-text overlay for Android. Tap a chat box, a mic bubble appears. Tap it, talk, tap again, and your message is typed in: cleaned up, in the tone you picked, with emojis and translation if you want them.

## Download

Every push to `main` builds a new APK automatically. Get it from **Releases → latest → TalkType.apk** and install it (allow "install unknown apps" for your browser/files app). New builds install over the old one and keep your settings.

## Setup on the phone

1. Open TalkType and tap **Allow** for the microphone.
2. Tap **Turn on** for the overlay service and switch TalkType on in Accessibility.
   - If it's greyed out ("Restricted setting"): App info → ⋮ → **Allow restricted settings**, then try again.
3. Optional but recommended: get a free Gemini API key at <https://aistudio.google.com/apikey> and paste it in. Tap **Test with a sample sentence** to check it works.

## How it works

| Part | How | Cost |
|---|---|---|
| Bubble only when typing | Accessibility service watches for a focused text box + open keyboard | Free |
| Speech to text | Android's built-in speech recogniser (offline option) | Free |
| Tone, emojis, translation | Gemini API free tier | Free (daily limits) |
| Fallback when offline / limit hit | Built-in clean-up + keyword emojis + ML Kit offline translation | Free |
| Typing into the chat | `ACTION_SET_TEXT`, falls back to clipboard paste | Free |

Tones: **Clean**, **Formal**, **Casual**, **Chill**, **Hostile**.
Translate: Portuguese (PT), Afrikaans, Spanish, French, German, Italian.

## Ideas for later

- On-device Whisper (whisper.cpp) for better accuracy, fully offline
- Preview/edit before inserting
- Per-app default tone (e.g. Formal in Outlook, Chill in WhatsApp)
- Undo last insert
