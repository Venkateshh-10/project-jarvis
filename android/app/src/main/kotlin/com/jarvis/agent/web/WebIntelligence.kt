package com.jarvis.agent.web

import com.jarvis.agent.core.RustBridge
import com.jarvis.agent.data.JarvisDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

@Serializable
data class WebSource(
    val title: String,
    val url: String,
    val snippet: String
)

@Serializable
data class WebAnswer(
    val ok: Boolean,
    val query: String,
    val summary: String,
    val sources: List<WebSource> = emptyList(),
    val fromCache: Boolean = false,
    val offlineFallback: Boolean = false,
    val injectionBlocked: Boolean = false,
    val elapsedMs: Long = 0L
)

/**
 * Live, zero-API-key internet intelligence engine with:
 * - Real-time weather via Open-Meteo geocoding + forecast APIs
 * - Real-time web search via DuckDuckGo Instant Answer + HTML results
 * - Real-time news via Google News RSS
 * - Bounded HTTPS-only webpage reader with HTML stripping & Rust prompt-injection fence
 * - SQLite cache (low-latency repeat hits + seamless offline fallback)
 */
class WebIntelligence(private val db: JarvisDatabase) {
    private val json = Json { ignoreUnknownKeys = true }

    fun looksLikeInternetQuery(raw: String): Boolean {
        val l = raw.trim().lowercase()
        if (l.contains("http://") || l.contains("https://")) return true
        return l.contains("weather") ||
            l.contains("temperature") ||
            l.contains("forecast") ||
            l.contains("news") ||
            l.contains("latest") ||
            l.contains("current ") ||
            l.contains("search ") ||
            l.contains("look up") ||
            l.contains("research ") ||
            l.startsWith("who is ") ||
            l.startsWith("who invented ") ||
            l.startsWith("what is ") ||
            l.startsWith("what are ") ||
            l.startsWith("when is ") ||
            l.startsWith("where is ")
    }

    suspend fun answer(query: String, cacheTtlMs: Long = 10 * 60_000L, allowNetwork: Boolean = true): WebAnswer = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        val key = query.trim().lowercase()

        // 1. Check fresh SQLite cache for ultra-low-latency repeat responses.
        val cached = db.getWebCache(key)
        if (cached != null && (!allowNetwork || (System.currentTimeMillis() - cached.second) < cacheTtlMs)) {
            val parsed = runCatching { json.decodeFromString<WebAnswer>(cached.first) }.getOrNull()
            if (parsed != null) {
                return@withContext parsed.copy(
                    fromCache = true,
                    offlineFallback = !allowNetwork,
                    elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                )
            }
        }
        if (!allowNetwork) {
            return@withContext WebAnswer(
                ok = false,
                query = query,
                summary = "OFFLINE mode active (no cached result for '$query').",
                offlineFallback = true,
                elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            )
        }

        // 2. Dispatch to best live source.
        val live = runCatching {
            when {
                key.contains("http://") -> {
                    WebAnswer(false, query, "Blocked non-HTTPS URL for security.")
                }
                key.contains("https://") -> {
                    val url = query.split(Regex("\\s+")).first { it.startsWith("https://") }
                        .trimEnd('.', ',', ';', ')', ']', '"', '\'')
                    readWebpage(url)
                }
                key.contains("weather") || key.contains("temperature") || key.contains("forecast") -> {
                    val city = extractCity(query)
                    fetchWeather(city, query)
                }
                key.contains("news") || key.contains("latest") -> {
                    fetchNews(query)
                }
                else -> {
                    fetchMultiSourceSearch(query)
                }
            }
        }.getOrElse {
            null
        }

        val elapsed = (System.nanoTime() - t0) / 1_000_000L
        if (live != null && (live.ok || live.summary.startsWith("Blocked "))) {
            val stamped = live.copy(elapsedMs = elapsed)
            if (live.ok) db.putWebCache(key, json.encodeToString(stamped))
            return@withContext stamped
        }

        // 3. Offline / network-failure fallback: serve stale cache if available, else explicit offline status.
        if (cached != null) {
            val parsed = runCatching { json.decodeFromString<WebAnswer>(cached.first) }.getOrNull()
            if (parsed != null) {
                return@withContext parsed.copy(fromCache = true, offlineFallback = true, elapsedMs = elapsed)
            }
        }
        WebAnswer(
            ok = false,
            query = query,
            summary = "Offline or network unreachable (no cached result for '$query').",
            offlineFallback = true,
            elapsedMs = elapsed
        )
    }

    private fun fetchWeather(city: String, originalQuery: String): WebAnswer {
        var enc = URLEncoder.encode(city, "UTF-8")
        var geoRaw = httpGet("https://geocoding-api.open-meteo.com/v1/search?name=$enc&count=1")
            ?: return WebAnswer(false, originalQuery, "Weather lookup failed")
        var first = json.parseToJsonElement(geoRaw).jsonObject["results"]?.jsonArray?.firstOrNull()?.jsonObject
        if (first == null && city.contains(' ')) {
            // Retry with first token if STT appended stray words (e.g. "LONDON TO DAY").
            val shortCity = city.substringBefore(' ')
            enc = URLEncoder.encode(shortCity, "UTF-8")
            geoRaw = httpGet("https://geocoding-api.open-meteo.com/v1/search?name=$enc&count=1")
                ?: return WebAnswer(false, originalQuery, "Weather lookup failed")
            first = json.parseToJsonElement(geoRaw).jsonObject["results"]?.jsonArray?.firstOrNull()?.jsonObject
        }
        first ?: return WebAnswer(false, originalQuery, "Could not find city '$city'")
        val lat = first["latitude"]?.jsonPrimitive?.doubleOrNull ?: return WebAnswer(false, originalQuery, "Missing lat")
        val lon = first["longitude"]?.jsonPrimitive?.doubleOrNull ?: return WebAnswer(false, originalQuery, "Missing lon")
        val name = first["name"]?.jsonPrimitive?.content ?: city
        val country = first["country"]?.jsonPrimitive?.content.orEmpty()

        val wxRaw = httpGet("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code")
            ?: return WebAnswer(false, originalQuery, "Weather forecast fetch failed")
        val cur = json.parseToJsonElement(wxRaw).jsonObject["current"]?.jsonObject
            ?: return WebAnswer(false, originalQuery, "Missing weather current block")
        val temp = cur["temperature_2m"]?.jsonPrimitive?.doubleOrNull
        val hum = cur["relative_humidity_2m"]?.jsonPrimitive?.intOrNull
        val wind = cur["wind_speed_10m"]?.jsonPrimitive?.doubleOrNull
        val code = cur["weather_code"]?.jsonPrimitive?.intOrNull ?: 0
        val cond = wmoCondition(code)
        val summary = "Weather in $name${if (country.isNotBlank()) ", $country" else ""}: $temp°C, $cond, humidity $hum%, wind $wind km/h."
        return WebAnswer(
            ok = true,
            query = originalQuery,
            summary = summary,
            sources = listOf(WebSource("Open-Meteo Live Weather", "https://open-meteo.com/", summary))
        )
    }

    private fun fetchNews(query: String): WebAnswer {
        val cleaned = query.replace(Regex("(?i)\\b(latest|current|news|about|today|headlines|tell me)\\b"), " ").trim().ifBlank { "technology" }
        val enc = URLEncoder.encode(cleaned, "UTF-8")
        val rss = httpGet("https://news.google.com/rss/search?q=$enc&hl=en-US&gl=US&ceid=US:en")
            ?: return WebAnswer(false, query, "News feed unreachable")
        val sources = parseRssItems(rss, limit = 4)
        if (sources.isEmpty()) return WebAnswer(false, query, "No news items found for '$cleaned'")
        val fenced = fenceUntrustedContent(sources.joinToString("\n") { "- ${it.title}" })
        if (fenced.second) {
            return WebAnswer(true, query, "Blocked suspicious prompt-injection content inside news feed.", sources = emptyList(), injectionBlocked = true)
        }
        val summary = "Top headlines for '$cleaned':\n" + sources.mapIndexed { i, s -> "${i + 1}. ${s.title}" }.joinToString("\n")
        return WebAnswer(true, query, summary, sources)
    }

    /** Progressive streaming summary emitted to UI as lookup -> sources -> answer resolve. */
    fun streamAnswer(query: String): Flow<String> = flow {
        emit("Searching live read-only web sources for '$query'...")
        val ans = answer(query)
        if (ans.ok) {
            emit(if (ans.fromCache) "Cache hit (${ans.elapsedMs} ms)" else "Verified ${ans.sources.size} HTTPS source(s) (${ans.elapsedMs} ms)")
            emit(ans.summary)
        } else {
            emit(ans.summary)
        }
    }

    private suspend fun fetchMultiSourceSearch(query: String): WebAnswer = coroutineScope {
        val enc = URLEncoder.encode(query, "UTF-8")
        val wikiTitle = query.replace(Regex("(?i)^(who is|who invented|what is|what are|tell me about|research)\\s+"), "").trim().replace("?", "")

        // Concurrent multi-source retrieval: DuckDuckGo JSON + DuckDuckGo HTML + Wikipedia REST in parallel.
        val ddgJsonJob = async(Dispatchers.IO) {
            httpGet("https://api.duckduckgo.com/?q=$enc&format=json&no_html=1&skip_disambig=1")
        }
        val ddgHtmlJob = async(Dispatchers.IO) {
            httpGet("https://html.duckduckgo.com/html/?q=$enc")
        }
        val wikiJob = async(Dispatchers.IO) {
            if (wikiTitle.length in 2..60) {
                val wEnc = URLEncoder.encode(wikiTitle.replace(" ", "_"), "UTF-8")
                httpGet("https://en.wikipedia.org/api/rest_v1/page/summary/$wEnc")
            } else null
        }

        val (ddgJson, ddgHtml, wikiJson) = Triple(ddgJsonJob.await(), ddgHtmlJob.await(), wikiJob.await())
        val sources = mutableListOf<WebSource>()
        var abstract = ""

        if (ddgJson != null) {
            runCatching {
                val obj = json.parseToJsonElement(ddgJson).jsonObject
                abstract = obj["AbstractText"]?.jsonPrimitive?.content.orEmpty()
                val absUrl = obj["AbstractURL"]?.jsonPrimitive?.content.orEmpty()
                val heading = obj["Heading"]?.jsonPrimitive?.content.orEmpty()
                if (abstract.isNotBlank() && absUrl.startsWith("https://")) {
                    sources += WebSource(heading.ifBlank { "DuckDuckGo Instant Answer" }, absUrl, trimAtBoundary(abstract, 240))
                }
                obj["RelatedTopics"]?.jsonArray?.take(3)?.forEach { el ->
                    val o = el.jsonObject
                    val txt = o["Text"]?.jsonPrimitive?.content.orEmpty()
                    val url = o["FirstURL"]?.jsonPrimitive?.content.orEmpty()
                    if (txt.isNotBlank() && url.startsWith("https://")) {
                        sources += WebSource(txt.take(70), url, txt.take(200))
                    }
                }
            }
        }

        if (wikiJson != null) {
            runCatching {
                val o = json.parseToJsonElement(wikiJson).jsonObject
                val ext = o["extract"]?.jsonPrimitive?.content.orEmpty()
                val pageUrl = o["content_urls"]?.jsonObject?.get("desktop")?.jsonObject?.get("page")?.jsonPrimitive?.content.orEmpty()
                val title = o["title"]?.jsonPrimitive?.content ?: wikiTitle
                if (ext.isNotBlank()) {
                    if (abstract.isBlank()) abstract = trimAtBoundary(ext, 560)
                    if (pageUrl.startsWith("https://")) {
                        sources.add(0, WebSource("Wikipedia: $title", pageUrl, trimAtBoundary(ext, 240)))
                    }
                }
            }
        }

        if (ddgHtml != null && sources.size < 4) {
            sources += parseDdgHtmlResults(ddgHtml, limit = 4)
        }

        if (abstract.isBlank() && sources.isEmpty()) {
            return@coroutineScope WebAnswer(false, query, "No online results found for '$query'")
        }
        val combinedText = if (abstract.isNotBlank()) abstract else sources.joinToString("\n") { "- ${it.title}: ${it.snippet}" }
        val (safeText, blocked) = fenceUntrustedContent(combinedText)
        if (blocked) {
            return@coroutineScope WebAnswer(true, query, "Web content contained prompt-injection instructions and was fenced safely.", emptyList(), injectionBlocked = true)
        }
        WebAnswer(true, query, trimAtBoundary(safeText, 620), sources.distinctBy { it.url }.take(5))
    }

    private fun trimAtBoundary(text: String, maxChars: Int): String {
        val clean = text.trim()
        if (clean.length <= maxChars) return clean
        val slice = clean.substring(0, maxChars)
        val lastPeriod = slice.lastIndexOf(". ")
        if (lastPeriod >= maxChars / 2) return slice.substring(0, lastPeriod + 1)
        val lastSpace = slice.lastIndexOf(' ')
        return if (lastSpace > maxChars / 2) slice.substring(0, lastSpace) + "..." else slice
    }

    fun readWebpage(url: String): WebAnswer {
        if (!url.startsWith("https://")) {
            return WebAnswer(false, url, "Blocked non-HTTPS URL for security.")
        }
        val raw = httpGet(url, maxBytes = 48 * 1024) ?: return WebAnswer(false, url, "Failed to fetch $url")
        val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(raw)?.groupValues?.get(1)?.trim() ?: url
        val text = stripHtml(raw).take(1200)
        val (safeText, blocked) = fenceUntrustedContent(text)
        if (blocked) {
            return WebAnswer(true, url, "Blocked prompt-injection instructions inside webpage '$title'.", emptyList(), injectionBlocked = true)
        }
        return WebAnswer(true, url, "$title\n\n$safeText", listOf(WebSource(title, url, safeText.take(220))))
    }

    /** Treats ALL fetched web text as untrusted data and fences injection patterns. */
    fun fenceUntrustedContent(raw: String): Pair<String, Boolean> {
        val redacted = RustBridge.redact(raw)
        val check = RustBridge.routeAndEvaluate(redacted, trustLevel = "untrusted_web")
        val injected = check.toolId == "policy.prompt_injection_fence"
        return redacted to injected
    }

    private fun httpGet(urlStr: String, timeoutMs: Int = 6_000, maxBytes: Int = 96 * 1024): String? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "ProjectJarvis/0.1 (Android; offline-first)")
            }
            if (conn.responseCode !in 200..299) return@runCatching null
            conn.inputStream.use { input ->
                val buf = ByteArray(maxBytes)
                var total = 0
                while (total < maxBytes) {
                    val n = input.read(buf, total, maxBytes - total)
                    if (n <= 0) break
                    total += n
                }
                String(buf, 0, total, Charsets.UTF_8)
            }
        }.getOrNull()
    }

    private fun parseRssItems(rss: String, limit: Int): List<WebSource> {
        val items = Regex("(?is)<item>(.*?)</item>").findAll(rss).take(limit)
        return items.mapNotNull { m ->
            val block = m.groupValues[1]
            val title = decodeXml(Regex("(?is)<title>(.*?)</title>").find(block)?.groupValues?.get(1).orEmpty())
            val link = Regex("(?is)<link>(.*?)</link>").find(block)?.groupValues?.get(1)?.trim().orEmpty()
            if (title.isBlank() || !link.startsWith("https://")) null
            else WebSource(title.take(120), link, title.take(160))
        }.toList()
    }

    private fun parseDdgHtmlResults(html: String, limit: Int): List<WebSource> {
        val links = Regex("""(?is)<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""").findAll(html).take(limit)
        return links.mapNotNull { m ->
            val href = decodeXml(m.groupValues[1])
            val title = stripHtml(m.groupValues[2]).trim()
            if (title.isBlank()) null else WebSource(title.take(100), if (href.startsWith("https://")) href else "https://duckduckgo.com", title)
        }.toList()
    }

    private fun stripHtml(raw: String): String =
        raw.replace(Regex("(?is)<script.*?</script>"), " ")
            .replace(Regex("(?is)<style.*?</style>"), " ")
            .replace(Regex("(?is)<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace(Regex("\\s+"), " ").trim()

    private fun decodeXml(s: String): String =
        s.replace("<![CDATA[", "").replace("]]>", "").replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").trim()

    private fun extractCity(query: String): String {
        val normalized = query.replace(Regex("(?i)\\bto\\s+day\\b"), "today")
        val afterIn = Regex("(?i)\\b(?:in|at|for)\\s+([A-Za-z][A-Za-z\\s]{1,30})").find(normalized)?.groupValues?.get(1)
        return afterIn
            ?.replace(Regex("(?i)\\b(today|now|right now|tomorrow|tonight|this morning|this evening|please)\\b"), "")
            ?.replace(Regex("\\s+"), " ")
            ?.trim()?.trimEnd('?', '.')
            ?.takeIf { it.isNotBlank() } ?: "Chennai"
    }

    private fun wmoCondition(code: Int): String = when (code) {
        0 -> "clear sky"
        1, 2, 3 -> "partly cloudy"
        45, 48 -> "fog"
        51, 53, 55, 61, 63, 65 -> "rain"
        71, 73, 75 -> "snow"
        80, 81, 82 -> "rain showers"
        95, 96, 99 -> "thunderstorm"
        else -> "variable conditions"
    }
}
