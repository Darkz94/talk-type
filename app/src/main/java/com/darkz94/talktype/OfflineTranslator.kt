package com.darkz94.talktype

import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.tasks.await

/** Free on-device translation with Google ML Kit. */
object OfflineTranslator {

    private fun client(targetCode: String) = Translation.getClient(
        TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(targetCode)
            .build()
    )

    suspend fun download(targetCode: String) {
        val translator = client(targetCode)
        try {
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
        } finally {
            translator.close()
        }
    }

    suspend fun translate(text: String, targetCode: String): String {
        val translator = client(targetCode)
        try {
            translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
            return translator.translate(text).await()
        } finally {
            translator.close()
        }
    }
}
