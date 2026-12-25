package com.example

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

object GoogleTranslator {
    private const val USER_AGENT = "Mozilla/5.0"
    private const val DELIMITER = "\n[[[BQA]]]\n"
    private const val MAX_BATCH_CHARS = 900
    private const val MAX_BATCH_ITEMS = 12

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    suspend fun translateBlocks(blocks: List<TranslationBlock>): List<TranslationBlock> =
        withContext(Dispatchers.IO) {
            if (blocks.isEmpty()) return@withContext emptyList()

            val batches = mutableListOf<List<TranslationBlock>>()
            var currentBatch = mutableListOf<TranslationBlock>()
            var currentChars = 0

            for (block in blocks) {
                val len = block.originalText.length + DELIMITER.length
                if (currentBatch.isNotEmpty() &&
                    (currentChars + len > MAX_BATCH_CHARS || currentBatch.size >= MAX_BATCH_ITEMS)
                ) {
                    batches.add(currentBatch)
                    currentBatch = mutableListOf()
                    currentChars = 0
                }
                currentBatch.add(block)
                currentChars += len
            }
            if (currentBatch.isNotEmpty()) {
                batches.add(currentBatch)
            }

            coroutineScope {
                batches.map { batch ->
                    async { translateBatch(batch) }
                }.awaitAll().flatten()
            }
        }

    private suspend fun translateBatch(batch: List<TranslationBlock>): List<TranslationBlock> {
        if (batch.size == 1) {
            val item = batch[0]
            val translated = translateSingle(item.originalText)
            return listOf(item.copy(translatedText = translated))
        }

        val joined = batch.joinToString(DELIMITER) { it.originalText }
        val batchTranslated = translateSingle(joined)
        if (batchTranslated.isNotBlank()) {
            val splitRegex = Regex("\\s*\\[\\[\\[\\s*BQA\\s*]]]\\s*")
            val parts = batchTranslated.split(splitRegex)
            if (parts.size == batch.size) {
                return batch.mapIndexed { index, block ->
                    val candidate = parts[index].trim()
                    block.copy(translatedText = candidate.ifBlank { block.originalText })
                }
            }
        }

        // Safe fallback: parallel individual translations if delimiter split mismatched
        return coroutineScope {
            batch.map { item ->
                async {
                    val result = translateSingle(item.originalText)
                    item.copy(translatedText = result.ifBlank { item.originalText })
                }
            }.awaitAll()
        }
    }

    fun translateSingle(text: String): String {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return ""
        return try {
            val encoded = URLEncoder.encode(cleaned, StandardCharsets.UTF_8.name())
            val url =
                "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=bn&dt=t&q=$encoded"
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
