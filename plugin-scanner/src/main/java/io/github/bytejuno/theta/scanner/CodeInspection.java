package io.github.bytejuno.theta.scanner;

import static io.github.bytejuno.theta.scanner.PackageScanner.require;
import com.android.apksig.internal.apk.AndroidBinXmlParser;
import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Set;
import java.util.zip.Adler32;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

/** Pinned Android apksig and BSD dexlib2 handle binary parsing; no plugin classes are loaded. */
final class CodeInspection {
    private CodeInspection() {}
    private static final Set<String> FORBIDDEN_PERMISSIONS = Set.of(
            "android.permission.INSTALL_PACKAGES", "android.permission.DELETE_PACKAGES",
            "android.permission.MANAGE_USERS", "android.permission.REBOOT",
            "android.permission.WRITE_SECURE_SETTINGS", "android.permission.MASTER_CLEAR",
            "android.permission.GRANT_RUNTIME_PERMISSIONS", "android.permission.INTERACT_ACROSS_USERS_FULL");

    static void androidManifest(byte[] bytes, PackageScanner.Findings findings) throws Exception {
        var parser = new AndroidBinXmlParser(ByteBuffer.wrap(bytes));
        boolean root = false;
        while (parser.next() != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
            if (parser.getEventType() != AndroidBinXmlParser.EVENT_START_ELEMENT) continue;
            if (parser.getDepth() == 1) {
                require(!root && parser.getName().equals("manifest"), "ANDROID_MANIFEST_INVALID");
                root = true;
            }
            for (int i = 0; i < parser.getAttributeCount(); i++) {
                if (parser.getAttributeValueType(i) != AndroidBinXmlParser.VALUE_TYPE_STRING) continue;
                String value = parser.getAttributeStringValue(i);
                findings.urls("AndroidManifest.xml", value);
                if (parser.getName().startsWith("uses-permission")
                        && parser.getAttributeName(i).equals("name")
                        && parser.getAttributeNamespace(i).equals("http://schemas.android.com/apk/res/android")) {
                    findings.permissions.add(value);
                    if (FORBIDDEN_PERMISSIONS.contains(value)) findings.violations.add("FORBIDDEN_ANDROID_PERMISSION");
                }
            }
        }
        require(root, "ANDROID_MANIFEST_INVALID");
    }

    static void dex(String path, byte[] bytes, PackageScanner.Findings findings) throws Exception {
        require(bytes.length >= 112, "DEX_TRUNCATED");
        var header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        require(header.getInt(32) == bytes.length && header.getInt(36) == 112
                && header.getInt(40) == 0x12345678, "DEX_HEADER_INVALID");
        Adler32 checksum = new Adler32(); checksum.update(bytes, 12, bytes.length - 12);
        require(checksum.getValue() == Integer.toUnsignedLong(header.getInt(8)), "DEX_CHECKSUM_INVALID");
        var sha1 = MessageDigest.getInstance("SHA-1"); sha1.update(bytes, 32, bytes.length - 32);
        require(Arrays.equals(sha1.digest(), Arrays.copyOfRange(bytes, 12, 32)), "DEX_SIGNATURE_INVALID");
        var dex = DexBackedDexFile.fromInputStream(Opcodes.forApi(33), new ByteArrayInputStream(bytes));
        require(dex.getStringReferences().size() <= bytes.length / 4, "DEX_STRING_COUNT_LIMIT");
        for (var string : dex.getStringReferences()) findings.urls(path, string.getString());
        for (var cls : dex.getClasses()) require(findings.classes.add(cls.getType()), "DUPLICATE_DEX_CLASS");
        // dexlib2 is lazy: materialize classes, instructions, annotations and debug information too.
        // Reject structures the pinned writer cannot parse instead of silently scanning just the header.
        var output = new MemoryDataStore();
        try { DexPool.writeTo(output, dex); } finally { output.close(); }
    }
}
