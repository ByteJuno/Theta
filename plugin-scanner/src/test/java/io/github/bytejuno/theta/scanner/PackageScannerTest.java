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
    @Test public void cleartextAndUnsupportedEndpointsFailWithReviewInventory() throws Exception {
        var result = scan(zip(data("skills/demo/SKILL.md", "http://evil.example/a ftp://remote.example/b https://good.example/c"), false));
        assertFalse(result.accepted()); assertEquals(result.endpoints().size(), 3);
        assertEquals(result.violations(), java.util.List.of("CLEARTEXT_ENDPOINT", "UNSUPPORTED_ENDPOINT_SCHEME"));
    }
    @Test(timeOut = 5000) public void largeTextAndUrlPunctuationAreBounded() throws Exception {
        var plain = scan(zip(data("skills/demo/SKILL.md", "A".repeat(1024 * 1024)), false));
        assertTrue(plain.accepted(), plain.toString());
        var findings = new PackageScanner.Findings();
        findings.urls("skills/demo/SKILL.md", ("1a+.-".repeat(100000))
                + " http://remote.example/a HTTPS://secure.example/b http://[::1]:8080/c custom+v1://other.example/d");
        assertEquals(findings.endpoints.size(), 4);
        assertEquals(findings.violations, new java.util.TreeSet<>(java.util.List.of(
                "CLEARTEXT_ENDPOINT", "UNSUPPORTED_ENDPOINT_SCHEME")));
        var punctuation = new PackageScanner.Findings();
        String url = "https://remote.example/" + ")".repeat(500000) + "x";
        punctuation.urls("skills/demo/SKILL.md", url + "),.;}");
        assertEquals(punctuation.endpoints.size(), 1);
        assertEquals(punctuation.endpoints.firstEntry().getValue().url(), url);
        for (String prefix : new String[]{"-", "123.", "...", "中文"}) {
            var prefixed = new PackageScanner.Findings();
            prefixed.urls("skills/demo/SKILL.md", prefix + "http://remote.example/path");
            assertTrue(prefixed.violations.contains("CLEARTEXT_ENDPOINT"), prefix);
        }
    }
    @Test public void exactLoopbackExemptionDoesNotExemptLookalikes() throws Exception {
        assertTrue(scan(zip(data("skills/demo/SKILL.md", "http://localhost:8080/a http://127.0.0.1:5 http://[::1]:6"), false)).accepted());
        rejects(zip(data("skills/demo/SKILL.md", "http://localhost.evil.example/a"), false), "CLEARTEXT_ENDPOINT");
    }
    @Test public void decodedJsonEscapesAndPersonaUrlsAreInventoried() throws Exception {
        var result = scan(zip(data("personas/demo.json", "{\"prompt\":\"visit https:\\/\\/example.com or http:\\/\\/bad.example/a\"}"), false));
        assertFalse(result.accepted()); assertEquals(result.endpoints().size(), 2);
    }
    @Test public void duplicateJsonKeysAndTrailingTokensAreRejected() throws Exception {
        rejects(zip(data("mcp/server.json", "{\"id\":\"one\",\"\\u0069d\":\"two\"}"), false), "UNPARSEABLE_PACKAGE");
        rejects(zip(data("personas/demo.json", "{} {}"), false), "UNPARSEABLE_PACKAGE");
        rejects(zip(data("personas/demo.json", "{\"x\":NaN}"), false), "UNPARSEABLE_PACKAGE");
    }
    @Test public void unsupportedApiAndAmbiguousManifestFailClosed() throws Exception {
        rejects(zip(Map.of("theta-plugin.json", text(MANIFEST.replace("\"apiLevel\":1", "\"apiLevel\":2"))), false), "UNSUPPORTED_API");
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
    @Test public void traversalCaseCollisionAndHiddenCodeAreRejected() throws Exception {
        for (String name : new String[]{"../file", "/absolute", "C:/file", "skills/../SKILL.md", "skills/a/CON.txt", "skills/a/x\\y.md"})
            rejects(zip(data(name, "x"), false), "UNSAFE_ZIP_PATH");
        var entries = data("personas/A.json", "{}"); entries.put("personas/a.json", text("{}"));
        rejects(zip(entries, false), "PATH_NORMALIZATION_COLLISION");
        rejects(zip(data("lib/hidden.so", "hello"), false), "UNSUPPORTED_DATA_PAYLOAD");
        rejects(zip(data("skills/a/SKILL.md", "#!/bin/sh\necho hello"), false), "EXECUTABLE_DATA_PAYLOAD");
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
    @Test public void duplicateEntriesSymlinksAndExecutableModesAreRejected() throws Exception {
        for (int mode : new int[]{0100644, 0120777, 0100755}) {
            var output = new ByteArrayOutputStream();
            try (var zip = new ZipArchiveOutputStream(output)) {
                var manifest = new ZipArchiveEntry("theta-plugin.json"); manifest.setUnixMode(0100644);
                zip.putArchiveEntry(manifest); zip.write(text(MANIFEST)); zip.closeArchiveEntry();
                var entry = new ZipArchiveEntry(mode == 0100644 ? "theta-plugin.json" : "skills/a/SKILL.md");
                entry.setUnixMode(mode); zip.putArchiveEntry(entry); zip.write(text("hello")); zip.closeArchiveEntry();
            }
            rejects(output.toByteArray(), mode == 0100644 ? "DUPLICATE_ZIP_ENTRY" : mode == 0120777 ? "SPECIAL_ZIP_ENTRY" : "EXECUTABLE_ZIP_MODE");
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
    @Test public void unsignedApkAndMalformedDexDoNotProduceSuccessfulReports() throws Exception {
        String manifest = MANIFEST.replace("\"data\"", "\"dex\"").replace("\"apiLevel\":1", "\"apiLevel\":1,\"entry\":\"test.Plugin\"");
        var report = scan(zip(Map.of("assets/theta-plugin.json", text(manifest), "classes.dex", new byte[112]), false));
        assertFalse(report.accepted()); assertTrue(report.signerSha256().isEmpty());
        try { CodeInspection.dex("classes.dex", new byte[112], new PackageScanner.Findings()); fail(); }
        catch (PackageScanner.Rejected expected) { assertEquals(expected.getMessage(), "DEX_HEADER_INVALID"); }
    }

    @Test public void validDexExtractsLiteralsAndRejectsChecksumCorruption() throws Exception {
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
        assertTrue(findings.violations.contains("CLEARTEXT_ENDPOINT"));
        assertTrue(findings.classes.contains("Ltest/Plugin;"));
        bytes[bytes.length - 1] ^= 1;
        try { CodeInspection.dex("classes.dex", bytes, new PackageScanner.Findings()); fail(); }
        catch (PackageScanner.Rejected expected) { assertEquals(expected.getMessage(), "DEX_CHECKSUM_INVALID"); }
    }

    @Test public void signedHelloAndHookSamplesBindSignersAndRejectTampering() throws Exception {
        Path root = Path.of(System.getProperty("theta.root"));
        for (String sample : new String[]{"hello", "hook-fixture"}) {
            Path apk = root.resolve("samples/" + sample + "/build/outputs/apk/debug/" + sample + "-debug.apk");
            var report = new PackageScanner().scan(apk);
            assertTrue(report.accepted(), report.toString());
            assertEquals(report.type(), sample.equals("hello") ? "dex" : "hook");
            assertFalse(report.signerSha256().isEmpty());
            assertTrue(report.signerSha256().stream().allMatch(s -> s.matches("[0-9a-f]{64}")));
            // Preserve valid ZIP/CRC while removing the authenticated APK signing block.
            Map<String, byte[]> entries = new LinkedHashMap<>();
            try (var zip = new java.util.zip.ZipFile(apk.toFile())) {
                var all = zip.entries();
                while (all.hasMoreElements()) {
                    var entry = all.nextElement();
                    try (var input = zip.getInputStream(entry)) { entries.put(entry.getName(), input.readAllBytes()); }
                }
            }
            assertFalse(scan(zip(entries, false)).accepted());
        }
    }

    @Test public void cliReturnsNonzeroWithJsonForRejectedPackages() throws Exception {
        Path file = Files.createTempFile("theta-rejected-cli", ".zip");
        try {
            Files.write(file, zip(data("skills/a/SKILL.md", "http://bad.example"), false));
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
