package brief.models

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * Backend identifiers. These strings are passed to the Python bridge, which
 * matches on them (see python_engine/models.py), so keep both sides in sync.
 */
object Backends {
    const val MLX = "Mac Native (MLX)"
    const val WHISPER_UNIVERSAL = "Universal (Whisper)"
    const val GGUF = "Universal (GGUF)"
    const val OLLAMA = "Ollama (Local API)"

    /** Legacy identifier saved in older preference files. */
    const val GGUF_LEGACY = "Windows/Linux (GGUF)"
}

object Models {

    /** MLX only exists on Apple Silicon (M-series) Macs. */
    val IS_MAC = System.getProperty("os.name").lowercase().contains("mac")
    private val arch = System.getProperty("os.arch").lowercase()
    val IS_APPLE_SILICON = IS_MAC && (arch.contains("aarch64") || arch.contains("arm64"))
    val MLX_SUPPORTED = IS_APPLE_SILICON

    /**
     * Curated fallback lists. The UI normally discovers models live from the
     * HuggingFace Hub, so these are only used when the Hub is unreachable.
     * They may go stale - that is acceptable, they exist so the app never
     * shows an empty dropdown.
     */
    val FALLBACK_WHISPER_MLX = listOf(
        "mlx-community/whisper-large-v3-turbo",
        "mlx-community/whisper-large-v3-mlx"
    )
    val FALLBACK_WHISPER_UNIVERSAL = listOf(
        "Systran/faster-whisper-large-v3",
        "Systran/faster-whisper-large-v3-turbo",
        "Systran/faster-whisper-small"
    )
    val FALLBACK_LLM_MLX = listOf(
        "mlx-community/gemma-4-12b-it-4bit",
        "mlx-community/gemma-4-31b-it-4bit"
    )
    val FALLBACK_LLM_GGUF = listOf(
        "bartowski/gemma-4-9b-it-GGUF",
        "bartowski/gemma-2-9b-it-GGUF"
    )

    private val CACHE_FILE = File(System.getProperty("user.home"), ".brief/model_cache.json")
    private const val CACHE_TTL_MS = 24 * 60 * 60 * 1000L // 24 hours
    private val memoryCache = ConcurrentHashMap<String, List<String>>()

    /**
     * Queries the HuggingFace Hub REST API for the most downloaded models
     * matching the given filters/search, so newly released models show up in
     * the UI without an app update. Results are cached on disk for a day so
     * the dropdowns stay snappy and work offline. Falls back to the curated
     * lists (from disk cache or hardcoded) when the network is unavailable.
     */
    fun fetchHfModels(
        cacheKey: String,
        filters: List<String> = emptyList(),
        search: String? = null,
        limit: Int = 10,
        fallback: List<String>
    ): List<String> {
        memoryCache[cacheKey]?.let { return it }

        val cached = readCacheEntry(cacheKey)
        val isFresh = cached != null && System.currentTimeMillis() - cached.second < CACHE_TTL_MS
        if (cached != null && isFresh) {
            return cached.first.ifEmpty { fallback }
        }

        val fetched = try {
            queryHfHub(filters, search, limit)
        } catch (e: Exception) {
            emptyList()
        }

        if (fetched.isNotEmpty()) {
            memoryCache[cacheKey] = fetched
            writeCacheEntry(cacheKey, fetched)
            return fetched
        }

        // Network failed: prefer the last known good list (even if stale) over
        // the hardcoded fallback. Do NOT rewrite the cache, so a later fetch
        // with connectivity can still pick up newly released models.
        memoryCache[cacheKey] = cached?.first ?: fallback
        return cached?.first?.ifEmpty { fallback } ?: fallback
    }

    private fun queryHfHub(filters: List<String>, search: String?, limit: Int): List<String> {
        val params = mutableListOf("sort=downloads", "direction=-1", "limit=$limit")
        filters.forEach { params.add("filter=" + java.net.URLEncoder.encode(it, "UTF-8")) }
        search?.let { params.add("search=" + java.net.URLEncoder.encode(it, "UTF-8")) }
        val url = URI("https://huggingface.co/api/models?" + params.joinToString("&")).toURL()

        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 5000
        connection.readTimeout = 10000
        connection.setRequestProperty("User-Agent", "Brief")

        if (connection.responseCode != 200) return emptyList()

        val body = connection.inputStream.bufferedReader().use { it.readText() }
        val array = JsonParser.parseString(body).asJsonArray
        return array.mapNotNull { element ->
            val obj = element.asJsonObject
            if (obj.has("id")) obj.get("id").asString else null
        }.filter { it.isNotBlank() }.distinct()
    }

    private fun readCache(): MutableMap<String, Pair<List<String>, Long>> {
        val cache = mutableMapOf<String, Pair<List<String>, Long>>()
        if (!CACHE_FILE.exists()) return cache
        return try {
            val root = JsonParser.parseString(CACHE_FILE.readText()).asJsonObject
            for ((key, value) in root.entrySet()) {
                val obj = value.asJsonObject
                val models = obj.getAsJsonArray("models").map { it.asString }
                cache[key] = Pair(models, obj.get("timestamp").asLong)
            }
            cache
        } catch (e: Exception) {
            mutableMapOf()
        }
    }

    private fun readCacheEntry(key: String): Pair<List<String>, Long>? = readCache()[key]

    private fun writeCacheEntry(key: String, models: List<String>) {
        try {
            val cache = readCache()
            cache[key] = Pair(models, System.currentTimeMillis())
            val root = com.google.gson.JsonObject()
            for ((k, entry) in cache) {
                val obj = com.google.gson.JsonObject()
                val arr = JsonArray()
                entry.first.forEach { arr.add(it) }
                obj.add("models", arr)
                obj.addProperty("timestamp", entry.second)
                root.add(k, obj)
            }
            CACHE_FILE.parentFile.mkdirs()
            CACHE_FILE.writeText(root.toString())
        } catch (e: Exception) {
            // Cache is best-effort; ignore failures
        }
    }

    /** Whisper models for a given transcription backend. Blocking I/O - call off the UI thread. */
    fun getWhisperModels(backend: String): List<String> =
        if (backend == Backends.MLX) {
            fetchHfModels("whisper_mlx", filters = listOf("mlx", "whisper"), fallback = FALLBACK_WHISPER_MLX)
        } else {
            fetchHfModels(
                "whisper_universal",
                search = "faster-whisper",
                fallback = FALLBACK_WHISPER_UNIVERSAL
            ).filter { it.contains("faster-whisper", ignoreCase = true) }
                .ifEmpty { FALLBACK_WHISPER_UNIVERSAL }
        }

    /** LLM models for a given summary backend. Blocking I/O - call off the UI thread. */
    fun getLlmModels(backend: String): List<String> =
        when (backend) {
            Backends.MLX -> fetchHfModels("llm_mlx", filters = listOf("mlx"), search = "gemma", fallback = FALLBACK_LLM_MLX)
            Backends.GGUF, Backends.GGUF_LEGACY -> fetchHfModels("llm_gguf", filters = listOf("gguf"), search = "gemma", fallback = FALLBACK_LLM_GGUF)
            else -> emptyList() // Ollama models come from the local API instead
        }

    fun fetchOllamaModels(): List<String> {
        try {
            val url = java.net.URI("http://localhost:11434/api/tags").toURL()
            val connection = url.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = 1000

            if (connection.responseCode == 200) {
                val response = connection.inputStream.bufferedReader().readText()
                val jsonObject = JsonParser.parseString(response).asJsonObject
                val modelsArray = jsonObject.getAsJsonArray("models")
                val models = mutableListOf<String>()
                for (i in 0 until modelsArray.size()) {
                    models.add(modelsArray[i].asJsonObject.get("name").asString)
                }
                if (models.isNotEmpty()) return models
            }
        } catch (e: Exception) {
            // Fallback
        }
        return listOf("Please open Ollama and restart Brief")
    }

    fun getSubjects(exportDir: String): List<String> {
        val path = File(exportDir.replace("~", System.getProperty("user.home")))
        if (!path.exists()) return listOf("(Root)")

        val folders = mutableListOf("(Root)")
        path.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.forEach {
            folders.add(it.name)
        }
        return folders
    }

    fun getDownloadedModels(): Pair<List<String>, String> {
        val cacheDir = File(System.getProperty("user.home"), ".cache/huggingface/hub")
        if (!cacheDir.exists()) return Pair(emptyList(), "No models downloaded yet.")

        val models = mutableListOf<String>()
        val textOut = mutableListOf<String>()

        cacheDir.listFiles()?.filter { it.isDirectory && it.name.startsWith("models--") }?.forEach { p ->
            val repoId = p.name.replace("models--", "").replace("--", "/")
            val sizeMb = p.walkTopDown().filter { it.isFile }.map { it.length() }.sum() / (1024.0 * 1024.0)
            models.add(repoId)
            textOut.add(String.format("%s (%.1f MB)", repoId, sizeMb))
        }

        return if (models.isNotEmpty()) Pair(models, textOut.joinToString("\n"))
        else Pair(emptyList(), "No models downloaded yet.")
    }

    fun deleteModel(repoId: String?): Boolean {
        if (repoId == null) return false
        val cacheDir = File(System.getProperty("user.home"), ".cache/huggingface/hub")
        val path = File(cacheDir, "models--" + repoId.replace("/", "--"))
        if (path.exists()) {
            return path.deleteRecursively()
        }
        return false
    }
}
