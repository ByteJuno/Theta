package io.github.bytejuno.thetacore.plugin

import io.github.bytejuno.thetacore.sdk.THETA_API_LEVEL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

internal sealed interface SkillSourceSpec {
    data class GitHubRepo(
        val owner: String,
        val repo: String,
        val ref: String? = null,
        val path: String = "",
    ) : SkillSourceSpec

    data class RawUrl(
        val url: String,
        val suggestedSlug: String,
        val host: String,
    ) : SkillSourceSpec

    data class ZipUrl(
        val url: String,
        val suggestedSlug: String,
        val host: String,
    ) : SkillSourceSpec

    data class InlineMarkdown(
        val markdown: String,
    ) : SkillSourceSpec
}

internal data class ImportedSkillPreview(
    val pluginId: String,
    val packageName: String,
    val versionCode: Long,
    val sourceLabel: String,
    val skills: List<DataSkill>,
    val zipBytes: ByteArray,
    val reviewMarkdown: String? = null,
    val reviewDocuments: Map<String, String> = emptyMap(),
)

internal class SkillImportException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

private const val MAX_REMOTE_MD_BYTES = 512 * 1024
private const val MAX_REMOTE_ZIP_BYTES = 16 * 1024 * 1024
private const val MAX_SKILLS_PER_IMPORT = 12
private const val MAX_EXTRA_DOCS_PER_SKILL = 8
private const val MAX_ZIP_SCAN_ENTRIES = 256
private const val MAX_REDIRECTS = 5

internal class SkillSourceImporter(
    private val httpClient: OkHttpClient = defaultSkillHttpClient(),
    private val githubApiBase: String = "https://api.github.com",
    private val githubRawBase: String = "https://raw.githubusercontent.com",
    private val allowInsecureLoopbackForTest: Boolean = false,
) {
    fun parseSource(rawInput: String): SkillSourceSpec {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) throw SkillImportException("Enter a GitHub repository, URL, or SKILL.md text.")

        if ('\n' in trimmed || trimmed.startsWith("---") || trimmed.startsWith("# ")) {
            return SkillSourceSpec.InlineMarkdown(trimmed)
        }

        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            val uri = validateRemoteUrl(trimmed)
            val host = uri.host.lowercase(Locale.ROOT)
            val pathSegments = uri.path.orEmpty().trim('/').split('/').filter { it.isNotEmpty() }
            if (host == "github.com" && pathSegments.size >= 2) {
                val owner = pathSegments[0]
                val repo = pathSegments[1].removeSuffix(".git")
                validateGitHubSegment(owner); validateGitHubSegment(repo)
                return when {
                    pathSegments.size == 2 -> SkillSourceSpec.GitHubRepo(owner, repo)
                    pathSegments[2] == "tree" && pathSegments.size >= 4 -> {
                        val ref = pathSegments[3]
                        val subPath = pathSegments.drop(4).joinToString("/")
                        SkillSourceSpec.GitHubRepo(owner, repo, ref = ref, path = subPath)
                    }
                    pathSegments[2] == "blob" && pathSegments.size >= 5 -> {
                        val ref = pathSegments[3]
                        val filePath = pathSegments.drop(4).joinToString("/")
                        val rawUrl = "${githubRawBase.trimEnd('/')}/$owner/$repo/$ref/$filePath"
                        val slug = slugFromFilePath(filePath, repo)
                        if (filePath.lowercase(Locale.ROOT).endsWith(".zip")) {
                            SkillSourceSpec.ZipUrl(rawUrl, slug, URI(rawUrl).host.lowercase(Locale.ROOT))
                        } else {
                            SkillSourceSpec.RawUrl(rawUrl, slug, URI(rawUrl).host.lowercase(Locale.ROOT))
                        }
                    }
                    else -> SkillSourceSpec.GitHubRepo(owner, repo)
                }
            }
            val cleanPath = uri.path.orEmpty().lowercase(Locale.ROOT)
            val slug = slugFromFilePath(uri.path.orEmpty(), host.substringBefore('.'))
            return if (cleanPath.endsWith(".zip")) {
                SkillSourceSpec.ZipUrl(trimmed, slug, host)
            } else {
                SkillSourceSpec.RawUrl(trimmed, slug, host)
            }
        }

        // GitHub shorthand: owner/repo or owner/repo/path/to/skill
        val parts = trimmed.trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.size >= 2 && isValidGitHubSegment(parts[0]) && isValidGitHubSegment(parts[1].removeSuffix(".git"))) {
            val owner = parts[0]
            val repo = parts[1].removeSuffix(".git")
            val subPath = parts.drop(2).joinToString("/")
            return SkillSourceSpec.GitHubRepo(owner, repo, ref = null, path = subPath)
        }

        throw SkillImportException("Unsupported source format. Use owner/repo, a GitHub/HTTPS link, or paste SKILL.md text.")
    }

    suspend fun fetchPreview(
        rawInput: String,
        existingVersionForId: (String) -> Long? = { null },
    ): ImportedSkillPreview = withContext(Dispatchers.IO) {
        when (val spec = parseSource(rawInput)) {
            is SkillSourceSpec.InlineMarkdown -> previewFromMarkdown(
                markdown = spec.markdown,
                prefix = "skill.pasted",
                fallbackSlug = "custom_skill",
                sourceLabel = "Markdown",
                existingVersionForId = existingVersionForId,
            )
            is SkillSourceSpec.RawUrl -> {
                val bytes = downloadBounded(spec.url, MAX_REMOTE_MD_BYTES)
                val text = dataUtf8(bytes)
                previewFromMarkdown(
                    markdown = text,
                    prefix = "skill.url",
                    fallbackSlug = spec.suggestedSlug,
                    sourceLabel = spec.host,
                    existingVersionForId = existingVersionForId,
                )
            }
            is SkillSourceSpec.ZipUrl -> {
                val bytes = downloadBounded(spec.url, MAX_REMOTE_ZIP_BYTES)
                previewFromZip(bytes, spec.suggestedSlug, spec.host, existingVersionForId)
            }
            is SkillSourceSpec.GitHubRepo -> fetchGitHubRepoPreview(spec, existingVersionForId)
        }
    }

    suspend fun installPreview(
        preview: ImportedSkillPreview,
        cacheDir: File,
        installDirect: suspend (File) -> ManagedDataRecord,
    ): ManagedDataRecord {
        cacheDir.mkdirs()
        val temp = File(cacheDir, "theta-skill-import-${UUID.randomUUID()}.zip")
        return try {
            withContext(Dispatchers.IO) { temp.writeBytes(preview.zipBytes) }
            installDirect(temp)
        } finally {
            runCatching { temp.delete() }
        }
    }

    internal fun inspectGitHub(query: GitHubSkillQuery): JsonObject = inspectSkillTree(query, ::fetchSkillTreeJson)

    private fun fetchSkillTreeJson(relative: String): JsonObject {
        val bytes = downloadBounded("${githubApiBase.trimEnd('/')}/$relative", 4 * 1024 * 1024,
            accept = "application/vnd.github+json", redirects = false)
        return Json.parseToJsonElement(dataUtf8(bytes)).jsonObject
    }

    // Chat selections stay within the user-selected directory and immutable commit.
    suspend fun fetchSelectedSkill(choice: GitHubSkillChoice): ImportedSkillPreview = withContext(Dispatchers.IO) {
        val remote = "${githubRawBase.trimEnd('/')}/${choice.relativeUrl}"
        val documents = selectedSkillDocuments(choice, ::fetchSkillTreeJson)
        val text = dataUtf8(downloadBounded(remote, 96 * 1024, redirects = false))
        val extras = documents.associateWith { path ->
            dataUtf8(downloadBounded(remote.substringBeforeLast('/') + "/$path", 96 * 1024, redirects = false))
        }
        val folder = choice.label.substringAfterLast('/')
        val identity = java.security.MessageDigest.getInstance("SHA-256")
            .digest(choice.label.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        val pluginId = SkillDataZipBuilder.normalizePluginId("skill.github", "selected_$identity")
        val markdown = SkillDataZipBuilder.ensureFrontmatterFromMarkdown(text, folder)
        packageBundles(pluginId, folder, 1L, choice.label + " @ " + choice.commit,
            listOf(SkillBundleEntry(folder, markdown, extras)), includeReview = true)
    }

    private fun previewFromMarkdown(
        markdown: String,
        prefix: String,
        fallbackSlug: String,
        sourceLabel: String,
        existingVersionForId: (String) -> Long?,
    ): ImportedSkillPreview {
        val trimmed = markdown.trim()
        if (trimmed.isEmpty()) throw SkillImportException("Skill document is empty.")
        val probeId = SkillDataZipBuilder.normalizePluginId(prefix, fallbackSlug)
        val folder = SkillDataZipBuilder.normalizeSkillFolder(fallbackSlug)
        val probeParsed = runCatching {
            parseDataSkill(probeId, "skills/$folder/SKILL.md", trimmed.toByteArray(Charsets.UTF_8))
        }.getOrNull()
        val derivedName = probeParsed?.name?.takeIf { it.isNotBlank() } ?: fallbackSlug
        val derivedDesc = probeParsed?.description?.takeIf { it.isNotBlank() } ?: derivedName
        val slugSource = if (prefix == "skill.pasted") derivedName else fallbackSlug
        val pluginId = SkillDataZipBuilder.normalizePluginId(prefix, slugSource)
        val finalFolder = SkillDataZipBuilder.normalizeSkillFolder(slugSource)
        val normalizedMd = SkillDataZipBuilder.ensureFrontmatter(trimmed, derivedName, derivedDesc)
        val versionCode = (existingVersionForId(pluginId) ?: 0L) + 1L
        val zipBytes = SkillDataZipBuilder.buildSingleSkillZip(
            pluginId = pluginId,
            packageName = derivedName,
            folder = finalFolder,
            skillMarkdown = normalizedMd,
            versionCode = versionCode,
        )
        val parsed = parseDataSkill(pluginId, "skills/$finalFolder/SKILL.md", normalizedMd.toByteArray(Charsets.UTF_8))
        return ImportedSkillPreview(
            pluginId = pluginId,
            packageName = parsed.name,
            versionCode = versionCode,
            sourceLabel = sourceLabel,
            skills = listOf(parsed),
            zipBytes = zipBytes,
        )
    }

    private fun previewFromZip(
        bytes: ByteArray,
        fallbackSlug: String,
        sourceLabel: String,
        existingVersionForId: (String) -> Long?,
    ): ImportedSkillPreview {
        // 1. If already a valid Theta Data ZIP, inspect its skills directly.
        val nativeSkills = mutableListOf<DataSkill>()
        val nativeValidated = runCatching {
            val collected = mutableListOf<Pair<String, ByteArray>>()
            val validated = validatePluginDataZip(bytes, THETA_API_LEVEL, PluginDataLimits()) { path, content ->
                if (path.matches(Regex("skills/[^/]+/SKILL\\.md"))) collected += path to content
            }
            for ((path, content) in collected) {
                nativeSkills += parseDataSkill(validated.manifest.id, path, content)
            }
            validated
        }.getOrNull()
        if (nativeValidated != null && nativeSkills.isNotEmpty()) {
            return ImportedSkillPreview(
                pluginId = nativeValidated.manifest.id,
                packageName = nativeValidated.manifest.name,
                versionCode = nativeValidated.manifest.versionCode,
                sourceLabel = sourceLabel,
                skills = nativeSkills,
                zipBytes = bytes,
            )
        }

        // 2. Otherwise unwrap plain skill ZIPs (e.g. GitHub archive or standalone SKILL.md ZIP).
        val textEntries = linkedMapOf<String, String>()
        var totalExpanded = 0L
        var entryCount = 0
        ZipInputStream(ByteArrayInputStream(bytes), Charsets.UTF_8).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_SCAN_ENTRIES) throw SkillImportException("Archive contains too many entries.")
                if (entry.isDirectory) continue
                val cleanPath = entry.name.replace('\\', '/').trimStart('/')
                if (cleanPath.isEmpty() || ".." in cleanPath.split('/')) continue
                val lower = cleanPath.lowercase(Locale.ROOT)
                if (!lower.endsWith(".md") && !lower.endsWith(".txt")) continue
                val out = ByteArrayOutputStream()
                val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                var size = 0
                while (true) {
                    val read = zip.read(buf)
                    if (read < 0) break
                    size += read
                    totalExpanded += read
                    if (size > MAX_REMOTE_MD_BYTES || totalExpanded > MAX_REMOTE_ZIP_BYTES) {
                        throw SkillImportException("Skill archive exceeds size limit.")
                    }
                    out.write(buf, 0, read)
                }
                textEntries[cleanPath] = dataUtf8(out.toByteArray())
            }
        }
        val skillMainPaths = textEntries.keys.filter { path ->
            val fileName = path.substringAfterLast('/')
            fileName.equals("SKILL.md", ignoreCase = true)
        }.take(MAX_SKILLS_PER_IMPORT)
        if (skillMainPaths.isEmpty()) {
            throw SkillImportException("No SKILL.md found in the archive.")
        }
        val pluginId = SkillDataZipBuilder.normalizePluginId("skill.zip", fallbackSlug)
        val versionCode = (existingVersionForId(pluginId) ?: 0L) + 1L
        val bundles = skillMainPaths.map { mainPath ->
            val dir = mainPath.substringBeforeLast('/', "")
            val folderName = dir.substringAfterLast('/').ifBlank { fallbackSlug }
            val prefix = if (dir.isEmpty()) "" else "$dir/"
            val extras = textEntries.entries
                .filter { (p, _) ->
                    if (p == mainPath || !p.startsWith(prefix)) return@filter false
                    val rel = p.removePrefix(prefix)
                    rel.count { it == '/' } <= 1 &&
                        runCatching { skillLocation("$pluginId/${SkillDataZipBuilder.normalizeSkillFolder(folderName)}", rel) }.isSuccess
                }
                .take(MAX_EXTRA_DOCS_PER_SKILL)
                .associate { (p, text) -> p.removePrefix(prefix) to text }
            val md = SkillDataZipBuilder.ensureFrontmatterFromMarkdown(textEntries.getValue(mainPath), folderName)
            SkillBundleEntry(folderName, md, extras)
        }
        return packageBundles(pluginId, fallbackSlug, versionCode, sourceLabel, bundles)
    }

    private fun fetchGitHubRepoPreview(
        spec: SkillSourceSpec.GitHubRepo,
        existingVersionForId: (String) -> Long?,
    ): ImportedSkillPreview {
        val basePath = spec.path.trim('/')
        val slugSeed = listOf(spec.owner, spec.repo, basePath.substringAfterLast('/').takeIf { it.isNotEmpty() })
            .filterNotNull().joinToString("_")
        val pluginId = SkillDataZipBuilder.normalizePluginId("skill.github", slugSeed)
        val versionCode = (existingVersionForId(pluginId) ?: 0L) + 1L
        val sourceLabel = if (basePath.isEmpty()) "github.com/${spec.owner}/${spec.repo}"
        else "github.com/${spec.owner}/${spec.repo}/$basePath"

        val bundles = try {
            discoverGitHubSkillsViaApi(spec, basePath)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (apiError: Exception) {
            // Fallback for API rate limit or direct root SKILL.md repositories.
            discoverGitHubSkillViaRawFallback(spec, basePath)
                ?: throw SkillImportException(apiError.message ?: "Unable to fetch skills from GitHub.", apiError)
        }
        if (bundles.isEmpty()) {
            throw SkillImportException("No SKILL.md found in $sourceLabel.")
        }
        val packageName = if (bundles.size == 1) {
            val probe = runCatching {
                parseDataSkill(pluginId, "skills/${SkillDataZipBuilder.normalizeSkillFolder(bundles.single().folder)}/SKILL.md",
                    bundles.single().skillMarkdown.toByteArray(Charsets.UTF_8))
            }.getOrNull()
            probe?.name ?: spec.repo
        } else {
            "${spec.owner}/${spec.repo}"
        }
        return packageBundles(pluginId, packageName, versionCode, sourceLabel, bundles)
    }

    private fun discoverGitHubSkillsViaApi(spec: SkillSourceSpec.GitHubRepo, path: String): List<SkillBundleEntry> {
        val element = fetchGitHubContentsJson(spec.owner, spec.repo, path, spec.ref)
        if (element is JsonObject) {
            val name = element["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val downloadUrl = element["download_url"]?.jsonPrimitive?.contentOrNull
                ?: throw SkillImportException("GitHub file has no download URL.")
            val text = dataUtf8(downloadBounded(downloadUrl, MAX_REMOTE_MD_BYTES))
            val folder = slugFromFilePath(path.ifEmpty { name }, spec.repo)
            return listOf(SkillBundleEntry(folder, SkillDataZipBuilder.ensureFrontmatterFromMarkdown(text, folder)))
        }
        val entries = (element as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        // 1. Direct SKILL.md in target directory
        entries.firstOrNull {
            it["type"]?.jsonPrimitive?.contentOrNull == "file" &&
                it["name"]?.jsonPrimitive?.contentOrNull.equals("SKILL.md", ignoreCase = true)
        }?.let { mainFile ->
            val folder = path.substringAfterLast('/').ifBlank { spec.repo }
            return listOf(downloadGitHubSkillDir(mainFile, entries, folder))
        }

        // 2. Check a dedicated skills/ directory first if present
        val skillsDir = entries.firstOrNull {
            it["type"]?.jsonPrimitive?.contentOrNull == "dir" &&
                it["name"]?.jsonPrimitive?.contentOrNull.equals("skills", ignoreCase = true)
        }
        val searchDirs = if (skillsDir != null) {
            val skillsPath = skillsDir["path"]?.jsonPrimitive?.contentOrNull ?: "skills"
            val sub = (fetchGitHubContentsJson(spec.owner, spec.repo, skillsPath, spec.ref) as? JsonArray)
                ?.mapNotNull { it as? JsonObject }.orEmpty()
            // skills/ itself might directly hold SKILL.md
            sub.firstOrNull {
                it["type"]?.jsonPrimitive?.contentOrNull == "file" &&
                    it["name"]?.jsonPrimitive?.contentOrNull.equals("SKILL.md", ignoreCase = true)
            }?.let { direct ->
                return listOf(downloadGitHubSkillDir(direct, sub, spec.repo))
            }
            sub.filter { it["type"]?.jsonPrimitive?.contentOrNull == "dir" }
        } else {
            entries.filter { it["type"]?.jsonPrimitive?.contentOrNull == "dir" }
        }

        val found = mutableListOf<SkillBundleEntry>()
        for (dir in searchDirs.take(MAX_SKILLS_PER_IMPORT)) {
            val dirPath = dir["path"]?.jsonPrimitive?.contentOrNull ?: continue
            val dirName = dir["name"]?.jsonPrimitive?.contentOrNull ?: spec.repo
            val children = runCatching {
                (fetchGitHubContentsJson(spec.owner, spec.repo, dirPath, spec.ref) as? JsonArray)
                    ?.mapNotNull { it as? JsonObject }.orEmpty()
            }.getOrDefault(emptyList())
            val skillFile = children.firstOrNull {
                it["type"]?.jsonPrimitive?.contentOrNull == "file" &&
                    it["name"]?.jsonPrimitive?.contentOrNull.equals("SKILL.md", ignoreCase = true)
            } ?: continue
            found += downloadGitHubSkillDir(skillFile, children, dirName)
            if (found.size >= MAX_SKILLS_PER_IMPORT) break
        }
        return found
    }

    private fun downloadGitHubSkillDir(
        mainFile: JsonObject,
        siblings: List<JsonObject>,
        folderName: String,
    ): SkillBundleEntry {
        val downloadUrl = mainFile["download_url"]?.jsonPrimitive?.contentOrNull
            ?: throw SkillImportException("SKILL.md has no download URL.")
        val mdText = dataUtf8(downloadBounded(downloadUrl, MAX_REMOTE_MD_BYTES))
        val extras = linkedMapOf<String, String>()
        siblings.filter { item ->
            item["type"]?.jsonPrimitive?.contentOrNull == "file" &&
                !item["name"]?.jsonPrimitive?.contentOrNull.equals("SKILL.md", ignoreCase = true) &&
                item["name"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(Locale.ROOT).let {
                    it.endsWith(".md") || it.endsWith(".txt")
                }
        }.take(MAX_EXTRA_DOCS_PER_SKILL).forEach { doc ->
            val docName = doc["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            if (runCatching { skillLocation("skill.probe/${SkillDataZipBuilder.normalizeSkillFolder(folderName)}", docName) }.isFailure) {
                return@forEach
            }
            val docUrl = doc["download_url"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            runCatching { dataUtf8(downloadBounded(docUrl, MAX_REMOTE_MD_BYTES)) }.getOrNull()?.let { text ->
                extras[docName] = text
            }
        }
        return SkillBundleEntry(
            folder = folderName,
            skillMarkdown = SkillDataZipBuilder.ensureFrontmatterFromMarkdown(mdText, folderName),
            extraDocs = extras,
        )
    }

    private fun discoverGitHubSkillViaRawFallback(spec: SkillSourceSpec.GitHubRepo, path: String): List<SkillBundleEntry>? {
        val refs = if (spec.ref != null) listOf(spec.ref) else listOf("main", "master")
        val suffix = if (path.isEmpty()) "SKILL.md" else "$path/SKILL.md"
        for (ref in refs) {
            val url = "${githubRawBase.trimEnd('/')}/${spec.owner}/${spec.repo}/$ref/$suffix"
            val bytes = runCatching { downloadBounded(url, MAX_REMOTE_MD_BYTES) }.getOrNull() ?: continue
            val text = runCatching { dataUtf8(bytes) }.getOrNull() ?: continue
            val folder = path.substringAfterLast('/').ifBlank { spec.repo }
            return listOf(SkillBundleEntry(folder, SkillDataZipBuilder.ensureFrontmatterFromMarkdown(text, folder)))
        }
        return null
    }

    private fun fetchGitHubContentsJson(owner: String, repo: String, path: String, ref: String?): JsonElement {
        val encodedPath = path.trim('/').takeIf { it.isNotEmpty() }?.let { "/$it" }.orEmpty()
        val query = ref?.takeIf { it.isNotBlank() }?.let { "?ref=$it" }.orEmpty()
        val url = "${githubApiBase.trimEnd('/')}/repos/$owner/$repo/contents$encodedPath$query"
        val bytes = downloadBounded(url, MAX_REMOTE_MD_BYTES, accept = "application/vnd.github+json")
        return Json.parseToJsonElement(dataUtf8(bytes))
    }

    private fun packageBundles(
        pluginId: String,
        packageName: String,
        versionCode: Long,
        sourceLabel: String,
        bundles: List<SkillBundleEntry>,
        includeReview: Boolean = false,
    ): ImportedSkillPreview {
        val zipBytes = SkillDataZipBuilder.buildPackageZip(
            pluginId = pluginId,
            packageName = packageName,
            version = "1.0.$versionCode",
            versionCode = versionCode,
            skills = bundles,
        )
        var reviewed: String? = null
        val reviewDocuments = linkedMapOf<String, String>()
        val parsed = mutableListOf<DataSkill>()
        validatePluginDataZip(zipBytes, THETA_API_LEVEL, PluginDataLimits()) { path, content ->
            if (path.matches(Regex("skills/[^/]+/SKILL\\.md"))) {
                parsed += parseDataSkill(pluginId, path, content)
                if (includeReview) {
                    check(reviewed == null)
                    reviewed = dataUtf8(content)
                }
            } else if (includeReview && path.startsWith("skills/")) {
                reviewDocuments[path.removePrefix("skills/").substringAfter('/')] = dataUtf8(content)
            }
        }
        return ImportedSkillPreview(
            pluginId = pluginId,
            packageName = packageName,
            versionCode = versionCode,
            sourceLabel = sourceLabel,
            skills = parsed.sortedBy { it.id },
            zipBytes = zipBytes,
            reviewMarkdown = if (includeReview) checkNotNull(reviewed) else null,
            reviewDocuments = reviewDocuments,
        )
    }

    private fun downloadBounded(url: String, maxBytes: Int, accept: String? = null, redirects: Boolean = true): ByteArray {
        var currentUrl = url
        repeat(MAX_REDIRECTS + 1) {
            validateRemoteUrl(currentUrl)
            val request = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", "Theta-Skill-Importer/1.0")
                .apply { accept?.let { header("Accept", it) } }
                .get()
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (response.code in setOf(301, 302, 303, 307, 308)) {
                    if (!redirects) throw SkillImportException("Unexpected redirect for a pinned skill.")
                    val location = response.header("Location")
                        ?: throw SkillImportException("Redirect missing location header.")
                    currentUrl = URI(currentUrl).resolve(location).toString()
                    return@repeat
                }
                if (!response.isSuccessful) {
                    throw SkillImportException("Remote source returned HTTP ${response.code}.")
                }
                val body = response.body
                val declared = body.contentLength()
                if (declared > maxBytes) throw SkillImportException("Remote skill exceeds size limit.")
                val out = ByteArrayOutputStream()
                val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                body.byteStream().use { stream ->
                    var total = 0
                    while (true) {
                        val read = stream.read(buf)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) throw SkillImportException("Remote skill exceeds size limit.")
                        out.write(buf, 0, read)
                    }
                }
                return out.toByteArray()
            }
        }
        throw SkillImportException("Too many redirects while fetching remote skill.")
    }

    private fun validateRemoteUrl(raw: String): URI {
        val uri = try { URI(raw) } catch (error: Exception) {
            throw SkillImportException("Invalid URL.", error)
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
            ?: throw SkillImportException("URL must include a host.")
        if (uri.rawUserInfo != null || uri.rawFragment != null) {
            throw SkillImportException("URL cannot contain credentials or fragments.")
        }
        val isLoopbackHost = host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "[::1]"
        if (scheme == "http" && allowInsecureLoopbackForTest && isLoopbackHost) {
            return uri
        }
        if (scheme != "https") {
            throw SkillImportException("Only HTTPS URLs are allowed.")
        }
        if (!allowInsecureLoopbackForTest) {
            if (isLoopbackHost || host.endsWith(".local") || host.endsWith(".internal")) {
                throw SkillImportException("Private or local network hosts are not allowed.")
            }
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull()
            if (addr != null && (addr.isAnyLocalAddress || addr.isLoopbackAddress ||
                    addr.isLinkLocalAddress || addr.isSiteLocalAddress || addr.isMulticastAddress)
            ) {
                throw SkillImportException("Private network addresses are not allowed.")
            }
        }
        return uri
    }

    private fun isValidGitHubSegment(segment: String): Boolean =
        Regex("^[A-Za-z0-9._-]{1,100}$").matches(segment) && segment !in setOf(".", "..")

    private fun validateGitHubSegment(segment: String) {
        if (!isValidGitHubSegment(segment)) throw SkillImportException("Invalid GitHub repository path.")
    }

    private fun slugFromFilePath(path: String, fallback: String): String {
        val parts = path.trim('/').split('/').filter { it.isNotEmpty() }
        val candidate = when {
            parts.isEmpty() -> fallback
            parts.last().equals("SKILL.md", ignoreCase = true) && parts.size >= 2 -> parts[parts.lastIndex - 1]
            else -> parts.last().substringBeforeLast('.')
        }
        return candidate.ifBlank { fallback }
    }

    companion object {
        fun defaultSkillHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }
}
