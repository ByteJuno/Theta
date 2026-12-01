package io.github.bytejuno.theta.scanner;

import java.nio.file.Path;

/** Local package inspection only: never executes or installs plugin code. */
public final class ScanMain {
    private ScanMain() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            System.err.println("Usage: plugin-scanner <plugin.zip|plugin.apk>");
            System.exit(2);
        }
        var report = new PackageScanner().scan(Path.of(args[0]));
        System.out.println(PackageScanner.JSON.writeValueAsString(report));
        if (!report.accepted()) System.exit(1);
    }
}
