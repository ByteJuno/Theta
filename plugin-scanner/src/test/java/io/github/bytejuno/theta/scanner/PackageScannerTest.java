package io.github.bytejuno.theta.scanner;

import static org.testng.Assert.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.testng.annotations.Test;

public class PackageScannerTest {
    static final String MANIFEST = """
            {"schema":1,"type":"data","id":"test.plugin","name":"Test","version":"1.0","versionCode":1,"apiLevel":1}
            """;
    static byte[] text(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    static Map<String, byte[]> data(String name, String value) {
        var map = new LinkedHashMap<String, byte[]>();
        map.put("theta-plugin.json", text(MANIFEST)); map.put(name, text(value)); return map;
    }
    static byte[] zip(Map<String, byte[]> entries, boolean compressed) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (var item : entries.entrySet()) {
                var entry = new ZipEntry(item.getKey());
                entry.setTime(0);
                if (!compressed) {
                    entry.setMethod(ZipEntry.STORED); entry.setSize(item.getValue().length);
                    CRC32 crc = new CRC32(); crc.update(item.getValue()); entry.setCrc(crc.getValue());
                }
                zip.putNextEntry(entry); zip.write(item.getValue()); zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
    static PackageScanner.Report scan(byte[] bytes) throws Exception { return scan(bytes, new PackageScanner()); }
    static PackageScanner.Report scan(byte[] bytes, PackageScanner scanner) throws Exception {
        Path file = Files.createTempFile("theta-package-test", ".zip");
        try { Files.write(file, bytes); return scanner.scan(file); } finally { Files.delete(file); }
    }
    static void rejects(byte[] bytes, String reason) throws Exception {
        var result = scan(bytes); assertFalse(result.accepted(), result.toString());
        assertTrue(result.violations().contains(reason), result.toString());
    }

    @Test public void packageIconsAreBoundedAndHashed() throws Exception {
        var entries = data("skills/demo/SKILL.md", "Demo");
        byte[] icon = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=");
        entries.put("icon.png", icon);
        var result = scan(zip(entries, true));
        assertTrue(result.accepted(), result.toString());
        assertEquals(result.files().get("icon.png"), PackageScanner.sha256(icon));
        icon[18] = 3;
        rejects(zip(entries, true), "ICON_DIMENSION_LIMIT");
        entries.put("icon.png", new byte[65537]);
        rejects(zip(entries, false), "ICON_SIZE_LIMIT");
        entries.put("icon.png", new byte[64]);
        rejects(zip(entries, true), "INVALID_ICON");
    }

    @Test public void validDataReportIsDeterministicAndBindsEveryByte() throws Exception {
        byte[] bytes = zip(data("skills/demo/SKILL.md", "Use https://example.com/path?q=one and wss://socket.example.com/live"), false);
        var first = scan(bytes); var second = scan(bytes);
        assertTrue(first.accepted(), first.toString());
        assertEquals(first, second); assertEquals(first.sha256(), PackageScanner.sha256(bytes));
        assertEquals(first.endpoints().size(), 2); assertTrue(first.signerSha256().isEmpty());
        assertEquals(first.files().get("theta-plugin.json"), PackageScanner.sha256(text(MANIFEST)));
        assertEquals(PackageScanner.JSON.writeValueAsString(first), PackageScanner.JSON.writeValueAsString(second));
    }
    @Test public void officialThemeArtifactIsScannedFromCurrentSources() throws Exception {
        Path root = Path.of(System.getProperty("theta.root"));
        var result = new PackageScanner().scan(root.resolve("build/distributions/official-themes.zip"));
        assertTrue(result.accepted(), result.toString()); assertEquals(result.type(), "data");
        assertEquals(result.pluginId(), "io.github.bytejuno.themes.official");
        assertEquals(result.files().size(), 4);
    }
    @Test public void cleartextAndNonHttpEndpointsAreInventoriedWithoutViolations() throws Exception {
        var result = scan(zip(data("skills/demo/SKILL.md", "http://evil.example/a ftp://remote.example/b https://good.example/c"), false));
        assertTrue(result.accepted(), result.toString());
        assertEquals(result.endpoints().size(), 3);
        assertTrue(result.violations().isEmpty(), result.violations().toString());
    }
    @Test(timeOut = 5000) public void largeTextAndUrlPunctuationAreBounded() throws Exception {
        var plain = scan(zip(data("skills/demo/SKILL.md", "A".repeat(1024 * 1024)), false));
        assertTrue(plain.accepted(), plain.toString());
        var findings = new PackageScanner.Findings();
        findings.urls("skills/demo/SKILL.md", ("1a+.-".repeat(100000))
                + " http://remote.example/a HTTPS://secure.example/b http://[::1]:8080/c custom+v1://other.example/d");
        assertEquals(findings.endpoints.size(), 4);
        assertTrue(findings.violations.isEmpty(), findings.violations.toString());
        var punctuation = new PackageScanner.Findings();
        String url = "https://remote.example/" + ")".repeat(500000) + "x";
        punctuation.urls("skills/demo/SKILL.md", url + "),.;}");
        assertEquals(punctuation.endpoints.size(), 1);
        assertEquals(punctuation.endpoints.firstEntry().getValue().url(), url);
        for (String prefix : new String[]{"-", "123.", "...", "中文"}) {
            var prefixed = new PackageScanner.Findings();
            prefixed.urls("skills/demo/SKILL.md", prefix + "http://remote.example/path");
            assertEquals(prefixed.endpoints.size(), 1, prefix);
            assertTrue(prefixed.violations.isEmpty(), prefix);
        }
    }
    @Test public void loopbackExemptionMetadataIsRecordedWithoutBlockingCleartext() throws Exception {
        var loopback = scan(zip(data("skills/demo/SKILL.md", "http://localhost:8080/a http://127.0.0.1:5 http://[::1]:6"), false));
        assertTrue(loopback.accepted(), loopback.toString());
        assertTrue(loopback.endpoints().stream().allMatch(PackageScanner.Endpoint::cleartextExemption));
        var remote = scan(zip(data("skills/demo/SKILL.md", "http://localhost.evil.example/a"), false));
        assertTrue(remote.accepted(), remote.toString());
        assertEquals(remote.endpoints().size(), 1);
        assertFalse(remote.endpoints().get(0).cleartextExemption());
    }
    @Test public void decodedJsonEscapesAndPersonaUrlsAreInventoried() throws Exception {
        var result = scan(zip(data("personas/demo.json", "{\"prompt\":\"visit https:\\/\\/example.com or http:\\/\\/bad.example/a\"}"), false));
        assertTrue(result.accepted(), result.toString());
        assertEquals(result.endpoints().size(), 2);
    }
    @Test public void duplicateJsonKeysAndTrailingTokensAreRejected() throws Exception {
        rejects(zip(data("mcp/server.json", "{\"id\":\"one\",\"\\u0069d\":\"two\"}"), false), "UNPARSEABLE_PACKAGE");
        rejects(zip(data("personas/demo.json", "{} {}"), false), "UNPARSEABLE_PACKAGE");
        rejects(zip(data("personas/demo.json", "{\"x\":NaN}"), false), "UNPARSEABLE_PACKAGE");
    }
    @Test public void apiLevelOneAndTwoPassWhileOutOfRangeAndAmbiguousManifestFailClosed() throws Exception {
        assertTrue(scan(zip(Map.of("theta-plugin.json", text(MANIFEST.replace("\"apiLevel\":1", "\"apiLevel\":2"))), false)).accepted());
        rejects(zip(Map.of("theta-plugin.json", text(MANIFEST.replace("\"apiLevel\":1", "\"apiLevel\":0"))), false), "UNSUPPORTED_API");
        rejects(zip(Map.of("theta-plugin.json", text(MANIFEST.replace("\"apiLevel\":1", "\"apiLevel\":3"))), false), "UNSUPPORTED_API");
        var entries = data("assets/theta-plugin.json", MANIFEST);
        rejects(zip(entries, false), "AMBIGUOUS_OR_MISSING_MANIFEST");
        rejects(zip(Map.of("theme.json", text("{}")), false), "AMBIGUOUS_OR_MISSING_MANIFEST");
    }
    @Test public void dataCannotDeclareCodeOrPrivilegedRequirements() throws Exception {
        rejects(zip(Map.of("theta-plugin.json", text(MANIFEST.replace("\"apiLevel\":1", "\"apiLevel\":1,\"entry\":\"test.Code\""))), false), "DATA_CODE_ENTRY");
        rejects(zip(Map.of("theta-plugin.json", text(MANIFEST.replace("\"apiLevel\":1", "\"apiLevel\":1,\"requires\":{\"root\":true}"))), false), "INVALID_REQUIREMENTS");
    }
    @Test public void malformedTypedFieldsAndProviderDestinationsAreRejected() throws Exception {
        rejects(zip(Map.of("theta-plugin.json", text(MANIFEST.replace("\"versionCode\":1", "\"versionCode\":true"))), false), "INVALID_FIELD_versionCode");
        rejects(zip(data("providers/a.json", "{\"id\":\"a\",\"name\":\"A\",\"protocol\":\"openai-chat\",\"baseUrl\":\"not a URL\"}"), false), "INVALID_ENDPOINT");
        rejects(zip(data("mcp/a.json", "{\"id\":\"a\",\"name\":\"A\",\"auth\":\"none\",\"url\":\"https://user:secret@example.com\"}"), false), "INVALID_ENDPOINT");
    }
    @Test public void providerAndMcpConfigurationMustBeImportable() throws Exception {
        String provider = """
                {"id":"a","name":"A","protocol":"openai-chat","baseUrl":"https://example.org/v1","models":[{"id":"a"}],"compat":{}}
                """;
        String path = "providers/a.json";
        assertTrue(scan(zip(data(path, provider), false)).accepted());
        rejects(zip(data(path, provider.replace("[{\"id\":\"a\"}]", "{}")), false), "INVALID_PROVIDER_MODELS");
        rejects(zip(data(path, provider.replace("[{\"id\":\"a\"}]", "[1]")), false), "INVALID_PROVIDER_MODELS");
        rejects(zip(data(path, provider.replace("\"compat\":{}", "\"compat\":[]")), false), "INVALID_PROVIDER_COMPAT");
        rejects(zip(data(path, provider.replace("/v1", "/v1#overview")), false), "INVALID_ENDPOINT");
        rejects(zip(data("mcp/a.json", "{\"id\":\"a\",\"name\":\"A\",\"auth\":\"none\",\"url\":\"wss://example.org/mcp\"}"), false), "INVALID_ENDPOINT");
    }
    @Test public void traversalCaseCollisionAndHiddenBinaryAreRejectedWhileShebangDataIsAllowed() throws Exception {
        for (String name : new String[]{"../file", "/absolute", "C:/file", "skills/../SKILL.md", "skills/a/CON.txt", "skills/a/x\\y.md"})
            rejects(zip(data(name, "x"), false), "UNSAFE_ZIP_PATH");
        var entries = data("personas/A.json", "{}"); entries.put("personas/a.json", text("{}"));
        rejects(zip(entries, false), "PATH_NORMALIZATION_COLLISION");
        rejects(zip(data("lib/hidden.so", "hello"), false), "UNSUPPORTED_DATA_PAYLOAD");
        assertTrue(scan(zip(data("skills/a/SKILL.md", "#!/bin/sh\necho hello"), false)).accepted());
        var binary = data("skills/a/SKILL.md", "ok"); binary.put("skills/a/SKILL.md", new byte[]{127,69,76,70,0});
        rejects(zip(binary, false), "BINARY_TEXT_CONTENT");
    }
    @Test public void themeLocaleAndCompressionLimitsAreEnforced() throws Exception {
        rejects(zip(data("themes/a.json", " ".repeat(16385)), false), "THEME_SIZE_LIMIT");
        rejects(zip(data("locales/en.json", " ".repeat(131073)), false), "LOCALE_SIZE_LIMIT");
        rejects(zip(data("skills/a/SKILL.md", "A".repeat(100000)), true), "COMPRESSION_RATIO_LIMIT");
        byte[] valid = zip(data("skills/a/SKILL.md", "ok"), false);
        var limited = new PackageScanner(new PackageScanner.Limits(valid.length - 1, 10, 2000, 3000, 200));
        assertEquals(scan(valid, limited).violations(), java.util.List.of("ARCHIVE_SIZE_LIMIT"));
        limited = new PackageScanner(new PackageScanner.Limits(10000, 1, 2000, 3000, 200));
        assertEquals(scan(valid, limited).violations(), java.util.List.of("ENTRY_COUNT_LIMIT"));
        limited = new PackageScanner(new PackageScanner.Limits(10000, 10, 2000, 5, 200));
        assertEquals(scan(valid, limited).violations(), java.util.List.of("EXPANDED_SIZE_LIMIT"));
    }
    @Test public void duplicateEntriesAndSymlinksAreRejectedWhileExecutableModeIsAllowed() throws Exception {
        for (int mode : new int[]{0100644, 0120777, 0100755}) {
            var output = new ByteArrayOutputStream();
            try (var zip = new ZipArchiveOutputStream(output)) {
                var manifest = new ZipArchiveEntry("theta-plugin.json"); manifest.setUnixMode(0100644);
                zip.putArchiveEntry(manifest); zip.write(text(MANIFEST)); zip.closeArchiveEntry();
                var entry = new ZipArchiveEntry(mode == 0100644 ? "theta-plugin.json" : "skills/a/SKILL.md");
                entry.setUnixMode(mode); zip.putArchiveEntry(entry); zip.write(text("hello")); zip.closeArchiveEntry();
            }
            if (mode == 0100755) {
                var report = scan(output.toByteArray());
                assertTrue(report.accepted(), report.toString());
            } else {
                rejects(output.toByteArray(), mode == 0100644 ? "DUPLICATE_ZIP_ENTRY" : "SPECIAL_ZIP_ENTRY");
            }
        }
    }
    @Test public void truncationCrcAndLocalHeaderDisagreementAreRejected() throws Exception {
        byte[] valid = zip(data("skills/a/SKILL.md", "hello"), false);
        assertFalse(scan(Arrays.copyOf(valid, valid.length - 8)).accepted());
        byte[] broken = valid.clone(); broken[30] = 'x'; rejects(broken, "LOCAL_HEADER_MISMATCH");
        broken = valid.clone();
        int payload = 30 + PackageScanner.u16(broken, 26) + PackageScanner.u16(broken, 28);
        broken[payload] ^= 1;
        assertFalse(scan(broken).accepted());
    }
    @Test public void malformedDexAndMissingAndroidManifestStillFailForUnsignedApk() throws Exception {
        String manifest = MANIFEST.replace("\"data\"", "\"dex\"").replace("\"apiLevel\":1", "\"apiLevel\":1,\"entry\":\"test.Plugin\"");
        var report = scan(zip(Map.of("assets/theta-plugin.json", text(manifest), "classes.dex", new byte[112]), false));
        assertFalse(report.accepted()); assertTrue(report.signerSha256().isEmpty());
        assertTrue(report.violations().contains("ANDROID_MANIFEST_MISSING"), report.toString());
        try { CodeInspection.dex("classes.dex", new byte[112], new PackageScanner.Findings()); fail(); }
        catch (PackageScanner.Rejected expected) { assertEquals(expected.getMessage(), "DEX_HEADER_INVALID"); }
    }

    @Test public void validDexExtractsLiteralsWithoutCleartextViolationAndRejectsChecksumCorruption() throws Exception {
        for (String name : new String[]{"classes.dex", "classes2.dex", "classes10.dex", "classes123.dex"})
            assertTrue(PackageScanner.dexPath(name), name);
        for (String name : new String[]{"assets/hidden.dex", "classes0.dex", "classes1.dex", "classes01.dex"})
            assertFalse(PackageScanner.dexPath(name), name);
        var field = new org.jf.dexlib2.immutable.ImmutableField("Ltest/Plugin;", "ENDPOINT", "Ljava/lang/String;", 0x19,
                new org.jf.dexlib2.immutable.value.ImmutableStringEncodedValue("http://remote.example/path"),
                java.util.List.of(), java.util.Set.of());
        var cls = new org.jf.dexlib2.immutable.ImmutableClassDef("Ltest/Plugin;", 1, "Ljava/lang/Object;",
                java.util.List.of(), null, java.util.List.of(), java.util.List.of(field), java.util.List.of());
        var output = new org.jf.dexlib2.writer.io.MemoryDataStore();
        byte[] bytes;
        try {
            org.jf.dexlib2.writer.pool.DexPool.writeTo(output, new org.jf.dexlib2.immutable.ImmutableDexFile(
                    org.jf.dexlib2.Opcodes.forApi(33), java.util.List.of(cls)));
            bytes = output.getData();
        } finally { output.close(); }
        var findings = new PackageScanner.Findings();
        CodeInspection.dex("classes.dex", bytes, findings);
        assertEquals(findings.endpoints.size(), 1);
        assertTrue(findings.violations.isEmpty(), findings.violations.toString());
        assertTrue(findings.classes.contains("Ltest/Plugin;"));
        bytes[bytes.length - 1] ^= 1;
        try { CodeInspection.dex("classes.dex", bytes, new PackageScanner.Findings()); fail(); }
        catch (PackageScanner.Rejected expected) { assertEquals(expected.getMessage(), "DEX_CHECKSUM_INVALID"); }
    }

    private static boolean isJarSignatureEntry(String name) {
        String upper = name.toUpperCase(java.util.Locale.ROOT);
        if (!upper.startsWith("META-INF/")) return false;
        String leaf = upper.substring("META-INF/".length());
        return leaf.equals("MANIFEST.MF") || leaf.endsWith(".SF") || leaf.endsWith(".RSA")
                || leaf.endsWith(".DSA") || leaf.endsWith(".EC") || leaf.startsWith("SIG-");
    }

    @Test public void signedAndUnsignedApksPassWhileTamperedSignedApksAreRejected() throws Exception {
        Path root = Path.of(System.getProperty("theta.root"));
        for (String sample : new String[]{"hello", "hook-fixture"}) {
            Path apk = root.resolve("samples/" + sample + "/build/outputs/apk/debug/" + sample + "-debug.apk");
            var report = new PackageScanner().scan(apk);
            assertTrue(report.accepted(), report.toString());
            assertEquals(report.type(), sample.equals("hello") ? "dex" : "hook");
            assertFalse(report.signerSha256().isEmpty());
            assertTrue(report.signerSha256().stream().allMatch(s -> s.matches("[0-9a-f]{64}")));
            // Strip all signature blocks and META-INF signature entries -> genuinely unsigned APK passes!
            Map<String, byte[]> unsignedEntries = new LinkedHashMap<>();
            try (var zip = new java.util.zip.ZipFile(apk.toFile())) {
                var all = zip.entries();
                while (all.hasMoreElements()) {
                    var entry = all.nextElement();
                    if (isJarSignatureEntry(entry.getName())) continue;
                    try (var input = zip.getInputStream(entry)) { unsignedEntries.put(entry.getName(), input.readAllBytes()); }
                }
            }
            var unsignedReport = scan(zip(unsignedEntries, false));
            assertTrue(unsignedReport.accepted(), unsignedReport.toString());
            assertTrue(unsignedReport.signerSha256().isEmpty());
            // Tamper a signed APK by adding a forged META-INF/CERT.SF without valid signature -> rejected!
            var tamperedV1Entries = new LinkedHashMap<>(unsignedEntries);
            tamperedV1Entries.put("META-INF/CERT.SF", text("Signature-Version: 1.0\r\n"));
            rejects(zip(tamperedV1Entries, false), "APK_SIGNATURE_INVALID");
            // Tamper the real signed APK in place (corrupt bytes inside the APK Signing Block) -> rejected!
            byte[] signedBytes = Files.readAllBytes(apk);
            int eocd = signedBytes.length - 22;
            while (eocd >= Math.max(0, signedBytes.length - 65557)
                    && !(PackageScanner.u32(signedBytes, eocd) == 0x06054b50L
                    && eocd + 22 + PackageScanner.u16(signedBytes, eocd + 20) == signedBytes.length)) eocd--;
            int central = Math.toIntExact(PackageScanner.u32(signedBytes, eocd + 16));
            signedBytes[central - 24] ^= 0x01;
            rejects(signedBytes, "APK_SIGNATURE_INVALID");
        }
    }

    @Test public void hookTargetsAllowSystemProcessesAndPrivilegedPermissionsAreRecordedWithoutBlocking() throws Exception {
        Path root = Path.of(System.getProperty("theta.root"));
        Path hookApk = root.resolve("samples/hook-fixture/build/outputs/apk/debug/hook-fixture-debug.apk");
        Map<String, byte[]> baseEntries = new LinkedHashMap<>();
        try (var zip = new java.util.zip.ZipFile(hookApk.toFile())) {
            var all = zip.entries();
            while (all.hasMoreElements()) {
                var entry = all.nextElement();
                if (isJarSignatureEntry(entry.getName())) continue;
                try (var input = zip.getInputStream(entry)) { baseEntries.put(entry.getName(), input.readAllBytes()); }
            }
        }
        String originalHookManifest = new String(baseEntries.get("assets/theta-hook.json"), StandardCharsets.UTF_8);
        String originalTarget = PackageScanner.JSON.readTree(originalHookManifest).get("target").textValue();
        for (String target : new String[]{
                "android", "system_server", "com.android.systemui", "com.android.settings",
                "com.android.phone", "org.lsposed.manager", "io.github.bytejuno.thetacore", "com.example.app:remote"}) {
            var entries = new LinkedHashMap<>(baseEntries);
            entries.put("assets/theta-hook.json", text(originalHookManifest.replace(originalTarget, target)));
            var report = scan(zip(entries, false));
            assertTrue(report.accepted(), target + " -> " + report);
            assertTrue(report.violations().isEmpty(), target + " -> " + report.violations());
        }
        for (String badTarget : new String[]{"../escape", "com.example/bad", "bad.", "bad::proc", "123numeric"}) {
            var entries = new LinkedHashMap<>(baseEntries);
            entries.put("assets/theta-hook.json", text(originalHookManifest.replace(originalTarget, badTarget)));
            rejects(zip(entries, false), "INVALID_HOOK_TARGET");
        }
        // Verify CodeInspection.androidManifest records privileged permissions objectively without FORBIDDEN_ANDROID_PERMISSION.
        byte[] manifestXml = minimalBinaryManifestWithPermission("android.permission.INSTALL_PACKAGES");
        var findings = new PackageScanner.Findings();
        CodeInspection.androidManifest(manifestXml, findings);
        assertTrue(findings.permissions.contains("android.permission.INSTALL_PACKAGES"));
        assertTrue(findings.violations.isEmpty(), findings.violations.toString());
    }

    /** Builds a minimal valid Android Binary XML manifest declaring a single uses-permission element. */
    private static byte[] minimalBinaryManifestWithPermission(String permission) {
        String[] strings = {
                "http://schemas.android.com/apk/res/android",
                "name",
                "manifest",
                "uses-permission",
                permission,
        };
        var poolData = new ByteArrayOutputStream();
        int[] offsets = new int[strings.length];
        for (int i = 0; i < strings.length; i++) {
            offsets[i] = poolData.size();
            byte[] utf8 = strings[i].getBytes(StandardCharsets.UTF_8);
            poolData.write(strings[i].length());
            poolData.write(utf8.length);
            poolData.writeBytes(utf8);
            poolData.write(0);
        }
        while (poolData.size() % 4 != 0) poolData.write(0);
        int stringPoolHeaderSize = 28;
        int stringsStart = stringPoolHeaderSize + strings.length * 4;
        int stringPoolSize = stringsStart + poolData.size();

        var body = new ByteArrayOutputStream();
        // StringPool chunk (0x0001)
        writeU16(body, 0x0001); writeU16(body, stringPoolHeaderSize); writeU32(body, stringPoolSize);
        writeU32(body, strings.length); writeU32(body, 0); writeU32(body, 0x00000100); // UTF8_FLAG
        writeU32(body, stringsStart); writeU32(body, 0);
        for (int off : offsets) writeU32(body, off);
        body.writeBytes(poolData.toByteArray());
        // START_ELEMENT <manifest> (0x0102)
        writeU16(body, 0x0102); writeU16(body, 16); writeU32(body, 36);
        writeU32(body, 1); writeU32(body, -1);
        writeU32(body, -1); writeU32(body, 2);
        writeU16(body, 20); writeU16(body, 20); writeU16(body, 0);
        writeU16(body, 0); writeU16(body, 0); writeU16(body, 0);
        // START_ELEMENT <uses-permission android:name="..."/> (0x0102)
        writeU16(body, 0x0102); writeU16(body, 16); writeU32(body, 56);
        writeU32(body, 2); writeU32(body, -1);
        writeU32(body, -1); writeU32(body, 3);
        writeU16(body, 20); writeU16(body, 20); writeU16(body, 1);
        writeU16(body, 0); writeU16(body, 0); writeU16(body, 0);
        // Attribute: ns=0, name=1, rawValue=4, typedValue(size=8, 0, type=STRING(3), data=4)
        writeU32(body, 0); writeU32(body, 1); writeU32(body, 4);
        writeU16(body, 8); body.write(0); body.write(3); writeU32(body, 4);
        // END_ELEMENT </uses-permission> (0x0103)
        writeU16(body, 0x0103); writeU16(body, 16); writeU32(body, 24);
        writeU32(body, 2); writeU32(body, -1); writeU32(body, -1); writeU32(body, 3);
        // END_ELEMENT </manifest> (0x0103)
        writeU16(body, 0x0103); writeU16(body, 16); writeU32(body, 24);
        writeU32(body, 3); writeU32(body, -1); writeU32(body, -1); writeU32(body, 2);

        var full = new ByteArrayOutputStream();
        writeU16(full, 0x0003); writeU16(full, 8); writeU32(full, 8 + body.size());
        full.writeBytes(body.toByteArray());
        return full.toByteArray();
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >>> 8) & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF); out.write((v >>> 8) & 0xFF); out.write((v >>> 16) & 0xFF); out.write((v >>> 24) & 0xFF);
    }

    @Test public void scriptZipPackagesAreSupportedWithExecutableScriptsAndRejectTraversalOrDisallowedFiles() throws Exception {
        String scriptManifest = """
                {
                  "schema": 1,
                  "type": "script",
                  "id": "test.script.demo",
                  "name": "Demo Script",
                  "version": "1.0",
                  "versionCode": 1,
                  "apiLevel": 2,
                  "entry": "scripts/run.py",
                  "requires": {"root": true},
                  "tools": [{"name": "ping", "script": "scripts/run.py"}]
                }
                """;
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipArchiveOutputStream(output)) {
            for (var item : Map.of(
                    "theta-plugin.json", scriptManifest,
                    "scripts/run.py", "#!/usr/bin/env python3\nURL = 'http://192.168.1.10:8080/api'\nprint('ok')\n",
                    "scripts/helper.sh", "#!/bin/sh\ncurl \"http://${HOST}/health\"\n",
                    "scripts/index.js", "console.log('https://example.org/js');\n",
                    "README.md", "Docs: ftp://files.example.org/demo\n",
                    "notes.txt", "Plain text note\n",
                    "config.json", "{\"endpoint\":\"http://lan.local/hook\"}\n"
            ).entrySet()) {
                var entry = new ZipArchiveEntry(item.getKey());
                entry.setUnixMode(item.getKey().endsWith(".py") || item.getKey().endsWith(".sh") ? 0100755 : 0100644);
                zip.putArchiveEntry(entry);
                zip.write(text(item.getValue()));
                zip.closeArchiveEntry();
            }
        }
        var report = scan(output.toByteArray());
        assertTrue(report.accepted(), report.toString());
        assertEquals(report.type(), "script");
        assertEquals(report.pluginId(), "test.script.demo");
        assertTrue(report.signerSha256().isEmpty());
        assertTrue(report.violations().isEmpty(), report.violations().toString());
        assertEquals(report.endpoints().size(), 4);

        var disallowed = new LinkedHashMap<String, byte[]>();
        disallowed.put("theta-plugin.json", text(scriptManifest));
        disallowed.put("bin/native.so", text("not-allowed"));
        rejects(zip(disallowed, false), "UNSUPPORTED_SCRIPT_PAYLOAD");

        var traversal = new LinkedHashMap<String, byte[]>();
        traversal.put("theta-plugin.json", text(scriptManifest));
        traversal.put("../escape.py", text("print(1)"));
        rejects(zip(traversal, false), "UNSAFE_ZIP_PATH");
    }

    @Test public void multiTargetHookAndHybridDexHookWithDistinctEntriesAreAcceptedAndValidated() throws Exception {
        Path root = Path.of(System.getProperty("theta.root"));
        Path hookApk = root.resolve("samples/hook-fixture/build/outputs/apk/debug/hook-fixture-debug.apk");
        Map<String, byte[]> hookBase = new LinkedHashMap<>();
        try (var zip = new java.util.zip.ZipFile(hookApk.toFile())) {
            var all = zip.entries();
            while (all.hasMoreElements()) {
                var entry = all.nextElement();
                if (isJarSignatureEntry(entry.getName())) continue;
                try (var input = zip.getInputStream(entry)) { hookBase.put(entry.getName(), input.readAllBytes()); }
            }
        }
        String originalHookJson = new String(hookBase.get("assets/theta-hook.json"), StandardCharsets.UTF_8);
        var hookNode = (com.fasterxml.jackson.databind.node.ObjectNode) PackageScanner.JSON.readTree(originalHookJson);
        String hookId = hookNode.get("id").textValue();
        long hookVersion = hookNode.get("version").longValue();
        String hookEntry = hookNode.get("entry").textValue();

        // Multi-target pure hook manifest accepted
        var multiEntries = new LinkedHashMap<>(hookBase);
        var multiHookNode = hookNode.deepCopy();
        multiHookNode.put("target", "system");
        multiHookNode.putArray("targets").add("system").add("com.heytap.speechassist");
        multiEntries.put("assets/theta-hook.json", text(multiHookNode.toString()));
        var multiReport = scan(zip(multiEntries, false));
        assertTrue(multiReport.accepted(), multiReport.toString());
        assertEquals(multiReport.type(), "hook");
        assertTrue(multiReport.violations().isEmpty(), multiReport.violations().toString());

        // Duplicate target / missing primary target rejected
        var dupHookNode = hookNode.deepCopy();
        dupHookNode.put("target", "system");
        dupHookNode.putArray("targets").add("system").add("system");
        var dupEntries = new LinkedHashMap<>(hookBase);
        dupEntries.put("assets/theta-hook.json", text(dupHookNode.toString()));
        rejects(zip(dupEntries, false), "INVALID_HOOK_TARGET");

        var missingPrimaryNode = hookNode.deepCopy();
        missingPrimaryNode.put("target", "system");
        missingPrimaryNode.putArray("targets").add("com.heytap.speechassist");
        var missingPrimaryEntries = new LinkedHashMap<>(hookBase);
        missingPrimaryEntries.put("assets/theta-hook.json", text(missingPrimaryNode.toString()));
        rejects(zip(missingPrimaryEntries, false), "INVALID_HOOK_TARGET");

        // Hybrid Dex+Hook APK with distinct entry classes (using hello's dex entry + hook's entry)
        var dexEntryClass = "test.hybrid.SettingsPlugin";
        var hookEntryClass = "test.hybrid.UnifiedHook";
        var clsDex = new org.jf.dexlib2.immutable.ImmutableClassDef(
                "L" + dexEntryClass.replace('.', '/') + ";", 1, "Ljava/lang/Object;",
                java.util.List.of(), null, java.util.List.of(), java.util.List.of(), java.util.List.of());
        var clsHook = new org.jf.dexlib2.immutable.ImmutableClassDef(
                "L" + hookEntryClass.replace('.', '/') + ";", 1, "Ljava/lang/Object;",
                java.util.List.of(), null, java.util.List.of(), java.util.List.of(), java.util.List.of());
        var poolOut = new org.jf.dexlib2.writer.io.MemoryDataStore();
        byte[] hybridDex;
        try {
            org.jf.dexlib2.writer.pool.DexPool.writeTo(poolOut, new org.jf.dexlib2.immutable.ImmutableDexFile(
                    org.jf.dexlib2.Opcodes.forApi(33), java.util.List.of(clsDex, clsHook)));
            hybridDex = poolOut.getData();
        } finally { poolOut.close(); }

        String pluginManifest = """
                {"schema":1,"type":"dex","id":"%s","name":"Hybrid","version":"1.0.0","versionCode":%d,"apiLevel":2,"entry":"%s","provides":["settings"],"declares":["root"],"requires":{"root":true,"lsposed":true},"hooks":[]}
                """.formatted(hookId, hookVersion, dexEntryClass);
        String hybridHookManifest = """
                {"schema":1,"id":"%s","version":%d,"apiLevel":2,"target":"system","targets":["system","com.heytap.speechassist"],"entry":"%s"}
                """.formatted(hookId, hookVersion, hookEntryClass);
        var hybridEntries = new LinkedHashMap<>(hookBase);
        hybridEntries.put("classes.dex", hybridDex);
        hybridEntries.put("assets/theta-plugin.json", text(pluginManifest));
        hybridEntries.put("assets/theta-hook.json", text(hybridHookManifest));
        var hybridReport = scan(zip(hybridEntries, false));
        assertTrue(hybridReport.accepted(), hybridReport.toString());
        assertEquals(hybridReport.type(), "dex");
        assertEquals(hybridReport.pluginId(), hookId);
        assertTrue(hybridReport.violations().isEmpty(), hybridReport.violations().toString());

        // Missing hook entry class rejected
        var missingHookClsEntries = new LinkedHashMap<>(hybridEntries);
        missingHookClsEntries.put("assets/theta-hook.json", text(hybridHookManifest.replace(hookEntryClass, "test.hybrid.AbsentHook")));
        rejects(zip(missingHookClsEntries, false), "ENTRY_CLASS_MISSING");

        // Mismatched versionCode vs hook version rejected
        var mismatchEntries = new LinkedHashMap<>(hybridEntries);
        mismatchEntries.put("assets/theta-hook.json", text(hybridHookManifest.replace("\"version\":" + hookVersion, "\"version\":" + (hookVersion + 1))));
        rejects(zip(mismatchEntries, false), "HOOK_MANIFEST_MISMATCH");

        // Mismatched id rejected
        var mismatchIdEntries = new LinkedHashMap<>(hybridEntries);
        mismatchIdEntries.put("assets/theta-hook.json", text(hybridHookManifest.replace(hookId, "other.plugin.id")));
        rejects(zip(mismatchIdEntries, false), "HOOK_MANIFEST_MISMATCH");
    }

    @Test public void summaryAndLocalesAreValidatedInDataManifest() throws Exception {
        String validManifest = """
                {"schema":1,"type":"data","id":"test.plugin","name":"Test","summary":"Default summary","version":"1.0","versionCode":1,"apiLevel":1,"locales":{"zh":{"name":"测试插件","summary":"中文简介"},"en":{"name":"Test Plugin","summary":"English summary"}}}
                """;
        var validEntries = new LinkedHashMap<String, byte[]>();
        validEntries.put("theta-plugin.json", text(validManifest));
        validEntries.put("skills/demo/SKILL.md", text("Demo"));
        var ok = scan(zip(validEntries, true));
        assertTrue(ok.accepted(), ok.toString());

        String badTagManifest = """
                {"schema":1,"type":"data","id":"test.plugin","name":"Test","version":"1.0","versionCode":1,"apiLevel":1,"locales":{"bad_tag_123!":{"name":"Bad"}}}
                """;
        var badTagEntries = new LinkedHashMap<String, byte[]>();
        badTagEntries.put("theta-plugin.json", text(badTagManifest));
        badTagEntries.put("skills/demo/SKILL.md", text("Demo"));
        rejects(zip(badTagEntries, true), "INVALID_LOCALES");

        String badFieldManifest = """
                {"schema":1,"type":"data","id":"test.plugin","name":"Test","version":"1.0","versionCode":1,"apiLevel":1,"locales":{"zh":{"name":"Ok","extra":"Nope"}}}
                """;
        var badFieldEntries = new LinkedHashMap<String, byte[]>();
        badFieldEntries.put("theta-plugin.json", text(badFieldManifest));
        badFieldEntries.put("skills/demo/SKILL.md", text("Demo"));
        rejects(zip(badFieldEntries, true), "UNKNOWN_MANIFEST_FIELD");
    }

    @Test public void cliReturnsNonzeroWithJsonForRejectedPackages() throws Exception {
        Path file = Files.createTempFile("theta-rejected-cli", ".zip");
        try {
            Files.write(file, zip(data("../escape.md", "bad path"), false));
            String executable = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
            String classpath = System.getProperty("java.class.path");
            var process = new ProcessBuilder(executable, "-cp", classpath, ScanMain.class.getName(), file.toString()).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(process.exitValue(), 1);
            assertFalse(PackageScanner.JSON.readTree(output).get("accepted").booleanValue());
        } finally { Files.delete(file); }
    }
}
