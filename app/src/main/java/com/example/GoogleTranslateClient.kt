package com.example

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

object GoogleTranslateClient {
    private const val USER_AGENT = "Mozilla/5.0"
    private val concurrencySemaphore = Semaphore(6)

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Translates uncached blocks into [targetLang] ("bn" or "en") concurrently with Semaphore(6).
     * Returns the number of blocks that actually required a network request.
     */
    suspend fun translateBlocks(
        blocks: List<DetectedTextBlock>,
        targetLang: String
    ): Int = withContext(Dispatchers.IO) {
        if (blocks.isEmpty()) return@withContext 0
        if (targetLang == LANG_ORIGINAL) return@withContext 0

        val toTranslate = mutableListOf<DetectedTextBlock>()
        for (block in blocks) {
            if (block.translations.containsKey(targetLang)) continue
            if (shouldSkipNetwork(block.originalText, targetLang)) {
                block.translations[targetLang] = block.originalText
            } else {
                toTranslate.add(block)
            }
        }

        if (toTranslate.isEmpty()) return@withContext 0

        coroutineScope {
            toTranslate.map { block ->
                async {
                    concurrencySemaphore.withPermit {
                        val translated = requestTranslation(block.originalText, targetLang)
                        block.translations[targetLang] = translated
                    }
                }
            }.awaitAll()
        }
        toTranslate.size
    }

    /**
     * Translates a single text string into [targetLang] ("bn" or "en") with caching on [block].
     */
    suspend fun translateSingleBlock(
        block: DetectedTextBlock,
        targetLang: String
    ): String = withContext(Dispatchers.IO) {
        if (targetLang == LANG_ORIGINAL) return@withContext block.originalText
        block.translations[targetLang]?.takeIf { it.isNotBlank() }?.let { return@withContext it }
        if (shouldSkipNetwork(block.originalText, targetLang)) {
            block.translations[targetLang] = block.originalText
            return@withContext block.originalText
        }
        val translated = concurrencySemaphore.withPermit {
            requestTranslation(block.originalText, targetLang)
        }
        block.translations[targetLang] = translated
        translated
    }

    /**
     * Translates arbitrary combined multi-line text directly when switching languages in the popup.
     */
    suspend fun translateRawText(
        text: String,
        targetLang: String
    ): String = withContext(Dispatchers.IO) {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || targetLang == LANG_ORIGINAL) return@withContext cleaned
        if (shouldSkipNetwork(cleaned, targetLang)) return@withContext cleaned
        concurrencySemaphore.withPermit {
            requestTranslation(cleaned, targetLang)
        }
    }

    fun needsNetworkForAny(blocks: List<DetectedTextBlock>, targetLang: String): Boolean {
        if (targetLang == LANG_ORIGINAL) return false
        return blocks.any { block ->
            !block.translations.containsKey(targetLang) &&
                !shouldSkipNetwork(block.originalText, targetLang)
        }
    }

    private fun shouldSkipNetwork(text: String, targetLang: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return true
        if (ScreenTextExtractor.isPhoneOrNumericId(trimmed)) return true
        return when (targetLang) {
            LANG_BANGLA -> isPureBangla(trimmed)
            LANG_ENGLISH -> isPureAsciiEnglishOrDigits(trimmed)
            else -> false
        }
    }

    private fun isPureBangla(text: String): Boolean {
        var banglaCount = 0
        var otherLetterCount = 0
        for (ch in text) {
            when {
                ch.code in 0x0980..0x09FF -> banglaCount++
                ch.isLetter() -> otherLetterCount++
            }
        }
        return banglaCount > 0 && otherLetterCount == 0
    }

    private fun isPureAsciiEnglishOrDigits(text: String): Boolean {
        var hasAsciiAlnum = false
        for (ch in text) {
            if (ch.code > 127 && ch.isLetter()) {
                return false
            }
            if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9') {
                hasAsciiAlnum = true
            }
        }
        return hasAsciiAlnum
    }

    private fun requestTranslation(text: String, targetLang: String): String {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return ""
        return try {
            val encoded = URLEncoder.encode(cleaned, StandardCharsets.UTF_8.name())
            val url =
                "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$targetLang&dt=t&q=$encoded"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return cleaned
                val body = response.body?.string() ?: return cleaned
                parseGtxResponse(body).ifBlank { cleaned }
            }
        } catch (_: Exception) {
            cleaned
        }
    }

    private fun parseGtxResponse(json: String): String {
        val root = JSONArray(json)
        val sentences = root.optJSONArray(0) ?: return ""
        val sb = StringBuilder()
        for (i in 0 until sentences.length()) {
            val pair = sentences.optJSONArray(i) ?: continue
            val segment = pair.optString(0, "")
            sb.append(segment)
        }
        return sb.toString().trim()
    }
}
