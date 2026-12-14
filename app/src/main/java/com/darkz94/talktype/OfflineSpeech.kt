package com.darkz94.talktype

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi

/**
 * The phone's own on-device speech recogniser (Android 12+), and its offline language pack
 * (check and download need Android 13+). Used in Private mode when on-phone Whisper isn't set up.
 */
object OfflineSpeech {

    fun available(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    fun canManagePack(): Boolean = Build.VERSION.SDK_INT >= 33

    /** Language to use offline: the one chosen when the pack was downloaded, else the speech language. */
    fun language(prefs: Prefs): String = prefs.offlineLanguage.ifBlank { prefs.speechLanguage }

    private fun intentFor(lang: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)

    /** Best offline language for [wanted] (e.g. en-ZA → en-GB/en-US if en-ZA isn't offered). */
    private fun bestMatch(wanted: String, offered: List<String>): String? {
        offered.firstOrNull { it.equals(wanted, true) }?.let { return it }
        val prefix = wanted.substringBefore('-').lowercase()
        val same = offered.filter { it.substringBefore('-').lowercase() == prefix }
        return same.firstOrNull { it.equals("$prefix-GB", true) }
            ?: same.firstOrNull { it.equals("$prefix-US", true) }
            ?: same.firstOrNull()
    }

    /** Checks whether the pack is installed and reports in plain words. Main thread only. */
    fun checkStatus(context: Context, prefs: Prefs, done: (String) -> Unit) {
        if (!available(context)) {
            done("Your phone has no built-in offline recogniser. Use on-phone Whisper below instead.")
            return
        }
        if (!canManagePack()) {
            done("Offline recogniser found. Android 12 can't check or download the pack from apps – use on-phone Whisper for reliable private mode.")
            return
        }
        check33(context, prefs, done)
    }

    @RequiresApi(33)
    private fun check33(context: Context, prefs: Prefs, done: (String) -> Unit) {
        val wanted = prefs.speechLanguage
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        r.checkRecognitionSupport(intentFor(wanted), context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(s: RecognitionSupport) {
                r.destroy()
                val installed = bestMatch(wanted, s.installedOnDeviceLanguages)
                val pending = bestMatch(wanted, s.pendingOnDeviceLanguages)
                val supported = bestMatch(wanted, s.supportedOnDeviceLanguages)
                done(
                    when {
                        installed != null -> {
                            prefs.offlineLanguage = installed
                            "Offline speech pack installed ✓ ($installed)"
                        }
                        pending != null -> "Downloading the offline pack ($pending)… check again in a minute."
                        supported != null -> "Offline pack available but not downloaded ($supported). Tap Download."
                        else -> "Your phone has no offline pack for $wanted. Use on-phone Whisper below instead."
                    }
                )
            }

            override fun onError(error: Int) {
                r.destroy()
                done("Couldn't check the offline pack (error $error).")
            }
        })
    }

    /** Asks the phone to download the pack for the best matching language. Main thread only. */
    fun download(context: Context, prefs: Prefs, done: (String) -> Unit) {
        if (!available(context) || !canManagePack()) {
            done("This phone can't download the pack from apps. Use on-phone Whisper below instead.")
            return
        }
        download33(context, prefs, done)
    }

    @RequiresApi(33)
    private fun download33(context: Context, prefs: Prefs, done: (String) -> Unit) {
        val wanted = prefs.speechLanguage
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        r.checkRecognitionSupport(intentFor(wanted), context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(s: RecognitionSupport) {
                val lang = bestMatch(wanted, s.installedOnDeviceLanguages + s.pendingOnDeviceLanguages + s.supportedOnDeviceLanguages)
                if (lang == null) {
                    r.destroy()
                    done("Your phone has no offline pack for $wanted. Use on-phone Whisper below instead.")
                    return
                }
                prefs.offlineLanguage = lang
                if (lang in s.installedOnDeviceLanguages) {
                    r.destroy()
                    done("Already installed ✓ ($lang)")
                    return
                }
                r.triggerModelDownload(intentFor(lang))
                // Give the request time to reach the phone's speech service before letting go.
                Handler(Looper.getMainLooper()).postDelayed({ r.destroy() }, 15_000)
                done("Download started for $lang. Your phone may ask to confirm or show a notification. Tap Check after a minute.")
            }

            override fun onError(error: Int) {
                r.destroy()
                done("Couldn't start the download (error $error).")
            }
        })
    }
}
