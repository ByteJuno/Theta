package io.github.bytejuno.theta.scanner;

import com.android.apksig.ApkVerifier;
import com.android.apksig.util.DataSources;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.SeekableInMemoryByteChannel;

/** A bounded, deterministic index-review policy. This is not a malware/sandbox guarantee. */
public final class PackageScanner {
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32)
                    .maxStringLength(1024 * 1024).maxNumberLength(32).build()).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    static final long MIB = 1024L * 1024;
    static final int MIN_API_LEVEL = 1;
    static final int MAX_API_LEVEL = 2;
    private record Archive(Map<String, byte[]> entries, boolean hasSigningBlockGap) {}
    static boolean dexPath(String name) { return name.matches("classes(?:[2-9]|[1-9][0-9]+)?\\.dex"); }
    public record Limits(int archiveBytes, int entries, int entryBytes, long expandedBytes, int ratio) {
        public Limits {
            if (archiveBytes < 1 || entries < 1 || entryBytes < 1 || expandedBytes < 1 || ratio < 1)
                throw new IllegalArgumentException("Limits must be positive");
        }
        public static Limits defaults() { return new Limits(64 * 1024 * 1024, 4096, 32 * 1024 * 1024, 128 * MIB, 200); }
    }
    public record Endpoint(String path, String url, String scheme, String host, boolean cleartextExemption) {}
    public record Report(int schema, boolean accepted, String sha256, String type, String pluginId,
                         List<String> signerSha256, List<String> permissions, List<Endpoint> endpoints,
                         Map<String, String> files, List<String> violations) {}
    private final Limits limits;
    public PackageScanner() { this(Limits.defaults()); }
    public PackageScanner(Limits limits) { this.limits = limits; }

    public Report scan(Path path) {
        String digest = null;
        var findings = new Findings();
        try {
            require(Files.isRegularFile(path), "PACKAGE_NOT_REGULAR_FILE");
            require(Files.size(path) <= limits.archiveBytes(), "ARCHIVE_SIZE_LIMIT");
            byte[] bytes;
            try (var input = Files.newInputStream(path)) {
                bytes = input.readNBytes(limits.archiveBytes() + 1);
            }
            require(bytes.length <= limits.archiveBytes(), "ARCHIVE_SIZE_LIMIT");
            digest = sha256(bytes);
            inspect(bytes, findings);
        } catch (Exception error) {
            // Diagnostics use stable categories, never local paths, provider secrets or parser internals.
            findings.violations.add(error instanceof Rejected ? error.getMessage() : "UNPARSEABLE_PACKAGE");
        }
        return new Report(1, findings.violations.isEmpty(), digest, findings.type, findings.id,
                List.copyOf(findings.signers), List.copyOf(findings.permissions),
                List.copyOf(findings.endpoints.values()), new TreeMap<>(findings.files), List.copyOf(findings.violations));
    }

    private void inspect(byte[] bytes, Findings f) throws Exception {
        Archive archive = archive(bytes);
        Map<String, byte[]> payload = archive.entries();
        boolean rootManifest = payload.containsKey("theta-plugin.json");
        boolean dex = payload.containsKey("assets/theta-plugin.json");
        boolean hook = payload.containsKey("assets/theta-hook.json");
        require(rootManifest ? !dex && !hook : dex || hook, "AMBIGUOUS_OR_MISSING_MANIFEST");
        boolean hybrid = dex && hook;
        JsonNode manifest;
        JsonNode hookManifest = null;
        if (rootManifest) {
            require(payload.get("theta-plugin.json").length <= 64 * 1024, "MANIFEST_SIZE_LIMIT");
            manifest = json(payload.get("theta-plugin.json"));
            String declaredType = string(manifest, "type");
            require(declaredType.equals("data") || declaredType.equals("script"), "MANIFEST_TYPE_MISMATCH");
            f.type = declaredType;
            validateManifest(manifest, f, false);
        } else if (hybrid) {
            require(payload.get("assets/theta-plugin.json").length <= 64 * 1024, "MANIFEST_SIZE_LIMIT");
            require(payload.get("assets/theta-hook.json").length <= 64 * 1024, "MANIFEST_SIZE_LIMIT");
            manifest = json(payload.get("assets/theta-plugin.json"));
            hookManifest = json(payload.get("assets/theta-hook.json"));
            f.type = "dex";
            validateManifest(manifest, f, false);
            var hookFinding = new Findings();
            hookFinding.type = "hook";
            validateManifest(hookManifest, hookFinding, true);
            require(hookFinding.id.equals(f.id)
                    && integer(manifest, "versionCode") == integer(hookManifest, "version"), "HOOK_MANIFEST_MISMATCH");
            // Same entry class (e.g. hook-fixture) stays "hook"; distinct ThetaPlugin + HookPlugin entries are hybrid "dex".
            if (string(manifest, "entry").equals(string(hookManifest, "entry"))) {
                f.type = "hook";
            }
        } else {
            String manifestPath = hook ? "assets/theta-hook.json" : "assets/theta-plugin.json";
            require(payload.get(manifestPath).length <= 64 * 1024, "MANIFEST_SIZE_LIMIT");
            manifest = json(payload.get(manifestPath));
            f.type = hook ? "hook" : "dex";
            validateManifest(manifest, f, hook);
        }
        boolean data = "data".equals(f.type);
        boolean script = "script".equals(f.type);
        boolean codeApk = !data && !script;
        if (data || script) {
            require(bytes.length <= 16 * MIB && payload.size() <= 512, data ? "DATA_ARCHIVE_LIMIT" : "SCRIPT_ARCHIVE_LIMIT");
            require(payload.values().stream().mapToLong(v -> v.length).sum() <= 32 * MIB, data ? "DATA_EXPANDED_LIMIT" : "SCRIPT_EXPANDED_LIMIT");
        } else {
            byte[] androidManifest = payload.get("AndroidManifest.xml");
            require(androidManifest != null, "ANDROID_MANIFEST_MISSING");
            CodeInspection.androidManifest(androidManifest, f);
            require(payload.keySet().stream().anyMatch(PackageScanner::dexPath), "DEX_MISSING");
            // Verify the same bounded immutable bytes used for the SHA and all other parsing.
            // Unsigned APKs are permitted (signerSha256 remains empty); tampered/corrupted signed APKs fail closed.
            boolean hasSignature = archive.hasSigningBlockGap() || hasJarSignatureEntries(payload);
            if (hasSignature) {
                try {
                    var result = new ApkVerifier.Builder(DataSources.asDataSource(ByteBuffer.wrap(bytes)))
                            .setMinCheckedPlatformVersion(33).build().verify();
                    require(result.isVerified() && !result.getSignerCertificates().isEmpty(), "APK_SIGNATURE_INVALID");
                    for (var certificate : result.getSignerCertificates()) f.signers.add(sha256(certificate.getEncoded()));
                } catch (Rejected rejected) {
                    throw rejected;
                } catch (Exception error) {
                    throw new Rejected("APK_SIGNATURE_INVALID");
                }
            }
        }
        for (var item : payload.entrySet()) {
            String name = item.getKey(); byte[] content = item.getValue();
            if (name.endsWith("/")) continue;
            f.files.put(name, sha256(content));
            if ((data || script) && (name.equals("icon.png") || name.equals("icon.webp"))) {
                validateIcon(name, content);
                continue;
            }
            if (data) validateDataPath(name, content);
            if (script) validateScriptPath(name, content);
            if (codeApk && name.endsWith(".dex")) {
                require(dexPath(name), "HIDDEN_DEX");
                CodeInspection.dex(name, content, f);
            } else if (name.endsWith(".json")) {
                JsonNode tree = json(content);
                inspectJson(name, tree, f);
                if (data) validateDataObject(name, tree);
            } else if (data || script || name.endsWith(".md") || name.endsWith(".txt")) {
                f.urls(name, utf8(content));
            }
        }
        if (codeApk) {
            require(f.classes.contains("L" + string(manifest, "entry").replace('.', '/') + ";"), "ENTRY_CLASS_MISSING");
            if (hookManifest != null) {
                require(f.classes.contains("L" + string(hookManifest, "entry").replace('.', '/') + ";"), "ENTRY_CLASS_MISSING");
            }
        }
    }

    private static boolean hasJarSignatureEntries(Map<String, byte[]> payload) {
        for (String name : payload.keySet()) {
            String upper = name.toUpperCase(Locale.ROOT);
            if (!upper.startsWith("META-INF/")) continue;
            String leaf = upper.substring("META-INF/".length());
            if (leaf.isEmpty() || leaf.indexOf('/') >= 0) continue;
            if (leaf.endsWith(".SF") || leaf.endsWith(".RSA") || leaf.endsWith(".DSA")
                    || leaf.endsWith(".EC") || leaf.startsWith("SIG-")) {
                return true;
            }
        }
        return false;
    }

    private Archive archive(byte[] bytes) throws Exception {
        require(bytes.length >= 22, "TRUNCATED_ZIP");
        // ZIP parser is Commons Compress. Restrict its input to one ordinary, non-ZIP64 archive.
        int end = bytes.length - 22;
        while (end >= Math.max(0, bytes.length - 65557) && !(u32(bytes, end) == 0x06054b50L
                && end + 22 + u16(bytes, end + 20) == bytes.length)) end--;
        require(end >= Math.max(0, bytes.length - 65557), "ZIP_END_RECORD_INVALID");
        long count = u16(bytes, end + 10), central = u32(bytes, end + 16);
        require(count > 0 && count <= limits.entries() && count != 65535, "ENTRY_COUNT_LIMIT");
        require(u16(bytes, end + 4) == 0 && u16(bytes, end + 6) == 0 && u16(bytes, end + 8) == count,
                "MULTIDISK_ZIP");
        require(central + u32(bytes, end + 12) == end, "CENTRAL_DIRECTORY_INVALID");
        Map<String, byte[]> payload = new TreeMap<>();
        Map<String, Boolean> kinds = new TreeMap<>();
        Map<String, String> spellings = new TreeMap<>();
        long expanded = 0, next = 0; int seen = 0;
        try (var zip = ZipFile.builder().setSeekableByteChannel(new SeekableInMemoryByteChannel(bytes)).get()) {
            var entries = zip.getEntriesInPhysicalOrder();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement(); seen++;
                require(seen <= count, "ENTRY_COUNT_MISMATCH");
                String name = entry.getName();
                checkPath(name, entry.isDirectory(), kinds, spellings);
                require(!payload.containsKey(name), "DUPLICATE_ZIP_ENTRY");
                require(!entry.isUnixSymlink() && (entry.getUnixMode() & 0170000) != 0010000,
                        "SPECIAL_ZIP_ENTRY");
                int kind = entry.getUnixMode() & 0170000;
                require(kind == 0 || kind == (entry.isDirectory() ? 0040000 : 0100000), "SPECIAL_ZIP_ENTRY");
                require(!entry.getGeneralPurposeBit().usesEncryption() && zip.canReadEntryData(entry)
                        && (entry.getMethod() == 0 || entry.getMethod() == 8), "UNSUPPORTED_ZIP_ENTRY");
                require(entry.getSize() >= 0 && entry.getSize() <= limits.entryBytes()
                        && entry.getCompressedSize() >= 0, "ENTRY_SIZE_LIMIT");
                require(entry.getSize() <= Math.max(1L, entry.getCompressedSize()) * limits.ratio(), "COMPRESSION_RATIO_LIMIT");
                require(entry.getLocalHeaderOffset() == next, "HIDDEN_OR_OVERLAPPING_ZIP_DATA");
                int local = Math.toIntExact(next);
                require(u32(bytes, local) == 0x04034b50L, "LOCAL_HEADER_INVALID");
                int nameSize = u16(bytes, local + 26), extraSize = u16(bytes, local + 28);
                require(local + 30L + nameSize + extraSize == entry.getDataOffset(), "LOCAL_HEADER_MISMATCH");
                String localName = utf8(java.util.Arrays.copyOfRange(bytes, local + 30, local + 30 + nameSize));
                require(localName.equals(name) && u16(bytes, local + 8) == entry.getMethod(), "LOCAL_HEADER_MISMATCH");
                require(u16(bytes, local + 6) == entry.getRawFlag(), "LOCAL_FLAGS_MISMATCH");
                next = entry.getDataOffset() + entry.getCompressedSize();
                require(next <= central, "ZIP_DATA_BOUNDS");
                if ((entry.getRawFlag() & 8) != 0) {
                    int descriptor = Math.toIntExact(next);
                    if (u32(bytes, descriptor) == 0x08074b50L) descriptor += 4;
                    require(u32(bytes, descriptor) == entry.getCrc()
                            && u32(bytes, descriptor + 4) == entry.getCompressedSize()
                            && u32(bytes, descriptor + 8) == entry.getSize(), "ZIP_DESCRIPTOR_MISMATCH");
                    next = descriptor + 12L;
                } else require(u32(bytes, local + 14) == entry.getCrc()
                        && u32(bytes, local + 18) == entry.getCompressedSize()
                        && u32(bytes, local + 22) == entry.getSize(), "LOCAL_SIZE_MISMATCH");
                byte[] content;
                try (var input = zip.getInputStream(entry)) { content = input.readNBytes(limits.entryBytes() + 1); }
                expanded += content.length;
                require(content.length == entry.getSize() && expanded <= limits.expandedBytes(), "EXPANDED_SIZE_LIMIT");
                CRC32 crc = new CRC32(); crc.update(content);
                require(crc.getValue() == entry.getCrc(), "ZIP_CRC_MISMATCH");
                require(!entry.isDirectory() || content.length == 0, "DIRECTORY_HAS_CONTENT");
                payload.put(name, content);
            }
        }
        require(seen == count, "ENTRY_COUNT_MISMATCH");
        if (payload.containsKey("theta-plugin.json")) require(next == central, "HIDDEN_DATA_IN_DATA_ZIP");
        // APKs may have the authenticated APK signing block between entries and the central directory.
        return new Archive(payload, next < central);
    }

    private static void checkPath(String name, boolean directory, Map<String, Boolean> kinds, Map<String, String> spellings) throws Rejected {
        String clean = directory ? name.substring(0, name.length() - 1) : name;
        require(!clean.isEmpty() && clean.length() <= 512 && Normalizer.isNormalized(clean, Normalizer.Form.NFC), "UNSAFE_ZIP_PATH");
        String[] parts = clean.split("/", -1);
        require(parts.length <= 16, "PATH_DEPTH_LIMIT");
        String path = "";
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            require(!part.isEmpty() && !part.equals(".") && !part.equals("..") && part.length() <= 128
                    && part.chars().noneMatch(c -> c < 32 || c == 127 || "\\:*?\"<>|".indexOf(c) >= 0)
                    && !part.endsWith(".") && !part.endsWith(" ")
                    && !part.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?"), "UNSAFE_ZIP_PATH");
            path += (i == 0 ? "" : "/") + part;
            String key = path.toLowerCase(Locale.ROOT);
            String prior = spellings.putIfAbsent(key, path);
            require(prior == null || prior.equals(path), "PATH_NORMALIZATION_COLLISION");
            boolean dir = i < parts.length - 1 || directory;
            Boolean previous = kinds.putIfAbsent(key, dir);
            require(previous == null || previous == dir, "PATH_KIND_COLLISION");
        }
    }

    private static void validateHookTarget(String target) throws Rejected {
        require(target.length() <= 200
                && !target.contains("..")
                && !target.endsWith(".")
                && !target.endsWith(":")
                && !target.contains("::")
                && target.matches("[A-Za-z][A-Za-z0-9_.:-]*"), "INVALID_HOOK_TARGET");
    }

    private static void validateManifest(JsonNode m, Findings f, boolean hook) throws Rejected {
        require(integer(m, "schema") == 1, "UNSUPPORTED_SCHEMA");
        f.id = string(m, "id");
        require(f.id.length() <= 200 && f.id.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"), "INVALID_PLUGIN_ID");
        if (hook) {
            fields(m, Set.of("schema", "id", "version", "target", "targets", "entry", "apiLevel"));
            require(integer(m, "version") >= 1, "INVALID_VERSION");
            // Current theta-hook schema 1 predates apiLevel and implies SDK API 1; API 1..2 supported.
            if (m.has("apiLevel")) {
                long api = integer(m, "apiLevel");
                require(api >= MIN_API_LEVEL && api <= MAX_API_LEVEL, "UNSUPPORTED_API");
            }
            String target = string(m, "target");
            validateHookTarget(target);
            if (m.has("targets")) {
                JsonNode targetsNode = m.get("targets");
                require(targetsNode.isArray() && targetsNode.size() >= 1 && targetsNode.size() <= 8, "INVALID_HOOK_TARGET");
                var seen = new TreeSet<String>();
                for (var item : targetsNode) {
                    require(item.isTextual() && !item.textValue().isBlank(), "INVALID_HOOK_TARGET");
                    String t = item.textValue();
                    validateHookTarget(t);
                    require(seen.add(t), "INVALID_HOOK_TARGET");
                }
                require(seen.contains(target), "INVALID_HOOK_TARGET");
            }
            require(string(m, "entry").matches("[A-Za-z_$][A-Za-z0-9_$.]+"), "INVALID_ENTRY");
            return;
        }
        Set<String> allowedFields = f.type.equals("script")
                ? Set.of("schema", "type", "id", "name", "version", "versionCode", "apiLevel",
                        "entry", "provides", "declares", "requires", "hooks", "tools", "scripts", "description",
                        "summary", "locales")
                : Set.of("schema", "type", "id", "name", "version", "versionCode", "apiLevel",
                        "entry", "provides", "declares", "requires", "hooks", "summary", "locales");
        fields(m, allowedFields);
        require(string(m, "type").equals(f.type), "MANIFEST_TYPE_MISMATCH");
        string(m, "name"); string(m, "version");
        require(integer(m, "versionCode") >= 1, "INVALID_VERSION");
        long api = integer(m, "apiLevel");
        require(api >= MIN_API_LEVEL && api <= MAX_API_LEVEL, "UNSUPPORTED_API");
        for (String key : List.of("provides", "declares")) if (m.has(key)) {
            require(m.get(key).isArray() && m.get(key).size() <= 64, "INVALID_CAPABILITIES");
            var values = new TreeSet<String>();
            for (var v : m.get(key)) require(v.isTextual() && !v.textValue().isBlank()
                    && v.textValue().length() <= 128 && values.add(v.textValue()), "INVALID_CAPABILITIES");
        }
        if (m.has("hooks")) {
            require(m.get("hooks").isArray() && (f.type.equals("script") || m.get("hooks").isEmpty()), "HOOKS_NOT_ALLOWED");
        }
        if (f.type.equals("script")) {
            if (m.has("tools")) require(m.get("tools").isArray(), "INVALID_FIELD_tools");
            if (m.has("scripts")) require(m.get("scripts").isArray(), "INVALID_FIELD_scripts");
            if (m.has("description")) string(m, "description");
        }
        if (m.has("summary")) {
            validateLocaleString(m.get("summary"), 2048, "INVALID_SUMMARY");
        }
        if (m.has("locales")) {
            validateLocales(m.get("locales"));
        }
        if (m.has("requires")) {
            JsonNode r = m.get("requires");
            fields(r, Set.of("root", "lsposed", "accessibility", "shizuku"));
            for (var v : r) require(v.isBoolean() && (!f.type.equals("data") || !v.booleanValue()), "INVALID_REQUIREMENTS");
        }
        if (f.type.equals("data")) require(!m.has("entry"), "DATA_CODE_ENTRY");
        else if (f.type.equals("script")) {
            if (m.has("entry")) {
                String entry = string(m, "entry");
                require(!entry.startsWith("/") && !entry.contains("..") && entry.indexOf('\\') < 0, "INVALID_ENTRY");
            }
        } else require(string(m, "entry").matches("[A-Za-z_$][A-Za-z0-9_$.]+"), "INVALID_ENTRY");
    }

    private static void validateLocaleString(JsonNode node, int maxLen, String code) throws Rejected {
        require(node != null && node.isTextual(), code);
        String value = node.textValue();
        require(!value.isBlank() && value.length() <= maxLen
                && value.chars().noneMatch(c -> c < 32), code);
    }

    private static void validateLocales(JsonNode locales) throws Rejected {
        require(locales != null && locales.isObject() && locales.size() >= 1 && locales.size() <= 16, "INVALID_LOCALES");
        var seen = new TreeSet<String>();
        var iter = locales.fields();
        while (iter.hasNext()) {
            var entry = iter.next();
            String rawTag = entry.getKey();
            String normalized = rawTag.trim().replace('_', '-').toLowerCase(Locale.ROOT);
            require(normalized.matches("[a-z]{2,3}(?:-[a-z0-9]{2,8})*") && seen.add(normalized), "INVALID_LOCALES");
            JsonNode item = entry.getValue();
            require(item != null && item.isObject() && item.size() >= 1, "INVALID_LOCALES");
            fields(item, Set.of("name", "summary"));
            if (item.has("name")) validateLocaleString(item.get("name"), 200, "INVALID_LOCALES");
            if (item.has("summary")) validateLocaleString(item.get("summary"), 2048, "INVALID_LOCALES");
        }
    }

    // Inspect only the container header. Never run an image decoder in the package scanner.
    private static void validateIcon(String name, byte[] bytes) throws Rejected {
        require(bytes.length >= 30 && bytes.length <= 64 * 1024, "ICON_SIZE_LIMIT");
        ByteBuffer header = ByteBuffer.wrap(bytes);
        int width, height;
        if (name.equals("icon.png")) {
            require(header.getLong(0) == 0x89504E470D0A1A0AL && header.getInt(8) == 13
                    && header.getInt(12) == 0x49484452, "INVALID_ICON");
            width = header.getInt(16);
            height = header.getInt(20);
        } else {
            require(header.getInt(0) == 0x52494646 && u32(bytes, 4) == bytes.length - 8
                    && header.getInt(8) == 0x57454250, "INVALID_ICON");
            String chunk = new String(bytes, 12, 4, StandardCharsets.US_ASCII);
            if (chunk.equals("VP8X")) {
                width = 1 + (int) (u32(bytes, 24) & 0xffffff);
                height = 1 + u16(bytes, 27) + ((bytes[29] & 255) << 16);
            } else if (chunk.equals("VP8L") && bytes[20] == 0x2f) {
                long bits = u32(bytes, 21);
                width = 1 + (int) (bits & 16383);
                height = 1 + (int) ((bits >> 14) & 16383);
            } else {
                require(chunk.equals("VP8 ") && (u32(bytes, 23) & 0xffffff) == 0x2a019d, "INVALID_ICON");
                width = u16(bytes, 26) & 16383;
                height = u16(bytes, 28) & 16383;
            }
        }
        require(width > 0 && width <= 512 && height > 0 && height <= 512, "ICON_DIMENSION_LIMIT");
    }

    private static void validateDataPath(String name, byte[] content) throws Rejected {
        boolean allowed = name.equals("theta-plugin.json")
                || name.matches("skills/[^/]+/(?:[^/]+/)?[^/]+\\.(?:md|txt)")
                || name.matches("(?:personas|lang|providers|mcp|themes|locales)/[^/]+\\.json");
        require(allowed, "UNSUPPORTED_DATA_PAYLOAD");
        require(content.length <= MIB, "DATA_ENTRY_LIMIT");
        if (name.startsWith("themes/")) require(content.length <= 16 * 1024, "THEME_SIZE_LIMIT");
        if (name.startsWith("locales/")) require(content.length <= 128 * 1024, "LOCALE_SIZE_LIMIT");
        utf8(content); // rejects disguised binary payloads, even with an allowed filename
    }

    private static void validateScriptPath(String name, byte[] content) throws Rejected {
        boolean allowed = name.equals("theta-plugin.json")
                || name.matches("(?i).+\\.(?:py|js|sh|json|md|txt)");
        require(allowed, "UNSUPPORTED_SCRIPT_PAYLOAD");
        require(content.length <= MIB, "SCRIPT_ENTRY_LIMIT");
        utf8(content);
    }

    private static void validateDataObject(String path, JsonNode node) throws Rejected {
        if (path.startsWith("providers/")) {
            string(node, "id"); string(node, "name");
            require(Set.of("openai-chat", "openai-responses", "anthropic", "gemini").contains(string(node, "protocol")), "INVALID_PROVIDER_PROTOCOL");
            if (node.has("models")) {
                require(node.get("models").isArray(), "INVALID_PROVIDER_MODELS");
                for (JsonNode model : node.get("models")) require(model.isObject(), "INVALID_PROVIDER_MODELS");
            }
            if (node.has("compat")) require(node.get("compat").isObject(), "INVALID_PROVIDER_COMPAT");
            dataDestination(string(node, "baseUrl"));
        } else if (path.startsWith("mcp/")) {
            string(node, "id"); string(node, "name"); string(node, "auth"); dataDestination(string(node, "url"));
        }
    }

    private static void dataDestination(String value) throws Rejected {
        var uri = endpoint(value);
        require(Set.of("http", "https").contains(uri.getScheme()) && uri.getRawFragment() == null, "INVALID_ENDPOINT");
    }

    static void inspectJson(String path, JsonNode tree, Findings f) throws Rejected {
        if (tree.isTextual()) f.urls(path, tree.textValue());
        else if (tree.isContainerNode()) {
            if (tree.isObject()) {
                var fields = tree.fields();
                while (fields.hasNext()) { var e = fields.next(); f.urls(path, e.getKey()); inspectJson(path, e.getValue(), f); }
            } else for (var value : tree) inspectJson(path, value, f);
        }
    }
    static JsonNode json(byte[] bytes) throws Exception {
        JsonNode value = JSON.readTree(utf8(bytes));
        require(value != null && value.isObject(), "JSON_OBJECT_REQUIRED");
        return value;
    }
    static String utf8(byte[] bytes) throws Rejected {
        try {
            String value = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            require(value.chars().noneMatch(c -> c < 32 && c != 9 && c != 10 && c != 13), "BINARY_TEXT_CONTENT");
            return value;
        } catch (java.nio.charset.CharacterCodingException e) { throw new Rejected("INVALID_UTF8"); }
    }
    static void fields(JsonNode node, Set<String> allowed) throws Rejected {
        require(node.isObject(), "JSON_OBJECT_REQUIRED");
        var names = node.fieldNames(); while (names.hasNext()) require(allowed.contains(names.next()), "UNKNOWN_MANIFEST_FIELD");
    }
    static String string(JsonNode m, String key) throws Rejected {
        JsonNode n = m.get(key);
        require(n != null && n.isTextual() && !n.textValue().isBlank() && n.textValue().length() <= 2048
                && n.textValue().chars().noneMatch(c -> c < 32), "INVALID_FIELD_" + key);
        return n.textValue();
    }
    static long integer(JsonNode m, String key) throws Rejected {
        JsonNode n = m.get(key);
        require(n != null && n.isIntegralNumber() && n.canConvertToLong(), "INVALID_FIELD_" + key);
        return n.longValue();
    }
    static java.net.URI endpoint(String url) throws Rejected {
        try {
            var uri = new java.net.URI(url);
            require(uri.getScheme() != null && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getPort() >= -1 && uri.getPort() <= 65535, "INVALID_ENDPOINT");
            return uri;
        } catch (java.net.URISyntaxException e) { throw new Rejected("INVALID_ENDPOINT"); }
    }
    static final class Findings {
        // Start only at a scheme-token boundary. Otherwise find() retries every
        // character of a long URL-free word and takes quadratic time. Ignore
        // leading digits/punctuation while retaining the original URL capture.
        private static final java.util.regex.Pattern URL = java.util.regex.Pattern.compile(
                "(?i)(?<![a-z0-9+.-])[0-9+.-]*+([a-z][a-z0-9+.-]*+://[^\\s<>\\\"'`\\\\]+)");
        String type, id;
        final TreeSet<String> signers = new TreeSet<>(), permissions = new TreeSet<>(), violations = new TreeSet<>(), classes = new TreeSet<>();
        final TreeMap<String, Endpoint> endpoints = new TreeMap<>();
        final TreeMap<String, String> files = new TreeMap<>();
        void urls(String path, String text) {
            // URI candidates are inventoried objectively for review without blocking cleartext or custom schemes.
            var found = URL.matcher(text);
            while (found.find()) {
                String url = found.group(1);
                int end = url.length();
                while (end > 0 && "),.;}".indexOf(url.charAt(end - 1)) >= 0) end--;
                url = url.substring(0, end);
                final java.net.URI uri;
                try {
                    uri = endpoint(url);
                } catch (Rejected ignored) {
                    continue;
                }
                String scheme = uri.getScheme().toLowerCase(Locale.ROOT), host = uri.getHost().toLowerCase(Locale.ROOT);
                boolean exempt = Set.of("127.0.0.1", "localhost", "[::1]").contains(host);
                endpoints.put(path + "\n" + url, new Endpoint(path, url, scheme, host, exempt));
            }
        }
    }
    static String sha256(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    static int u16(byte[] bytes, int offset) throws Rejected {
        require(offset >= 0 && offset <= bytes.length - 2, "TRUNCATED_ZIP");
        return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8);
    }
    static long u32(byte[] bytes, int offset) throws Rejected { return u16(bytes, offset) | ((long) u16(bytes, offset + 2) << 16); }
    static void require(boolean test, String reason) throws Rejected { if (!test) throw new Rejected(reason); }
    static final class Rejected extends IOException { Rejected(String reason) { super(reason); } }
}
