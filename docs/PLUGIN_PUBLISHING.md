# Build, scan and submit a Theta plugin

Theta API level **1** supports trusted in-process code plugins and declarative
data plugins. Code plugins can access the host process and its credentials;
the SDK is a cooperation contract, not a sandbox. A successful static scan is
input to human review, not a claim that a package is safe.

## SDK and authoring

Build the SDK without release credentials (Windows: `gradlew.bat`):

```sh
./gradlew --configuration-cache --configuration-cache-problems=fail :sdk:publishToMavenLocal
python3 -I scripts/verify-sdk-publication.py
```

Coordinates: `io.github.bytejuno.theta:theta-sdk:0.1.0-SNAPSHOT`. The generated
release AAR, sources JAR and POM carry MITNC-1.0 license, developer and SCM metadata.
The POM exposes Compose runtime, coroutines and serialization as compile API
dependencies and imports the Compose BOM. Local publication does not require a
signing key. This prepares packaging; this repository change does **not** publish
to Maven Central. Central release credentials, non-snapshot version selection,
signing and repository onboarding remain a maintainer release operation.

For a local external author project, explicitly enable `mavenLocal()` and use
`compileOnly("io.github.bytejuno.theta:theta-sdk:0.1.0-SNAPSHOT")`. Shared SDK,
Kotlin, Compose, coroutine and serialization classes must not be bundled into
the APK. Use `samples/hello` and the existing `build-logic` plugin as the build
reference; its `theta { ... }` block generates `assets/theta-plugin.json`.
Choose your own reverse-domain ID, entry class, display name and increasing
`versionCode`. Keep `apiLevel = 1`. Sign the APK and keep the same signer on
updates. The sample's debug signature is for testing, not author authentication.

Data packages need no Android toolchain or signature. Put `theta-plugin.json`
at the ZIP root (`schema: 1`, `type: "data"`, `id`, `name`, `version`,
`versionCode`, `apiLevel: 1`). Supported payloads are `skills/<id>/SKILL.md`
(Markdown/text), and JSON objects under `personas/`, `providers/`, `mcp/`,
`lang/`, `themes/`, `locales/`. No executable files, symlinks or native code.
For theme fields, contrast and host installation tests use
[PLUGIN_THEMES.md](PLUGIN_THEMES.md) and `samples/official-themes`:

```sh
./gradlew packageOfficialThemes
# build/distributions/official-themes.zip
```

Hook APKs use the current schema-1 `assets/theta-hook.json` with `id`, integer
`version`, `target`, `entry`; this legacy schema implies API 1 when `apiLevel`
is absent. If present, only API 1 is accepted. See `samples/hook-fixture`.
When the generated `theta-plugin.json` is also present, ID, version code and
entry must agree with the Hook manifest; both manifests are validated.
The scanner rejects known forbidden critical targets. Default launcher/dialer
targets still require host/device checks because they vary by device.

## Local scan and CI

```sh
./gradlew --configuration-cache --configuration-cache-problems=fail \
  :plugin-scanner:test :plugin-scanner:installDist
plugin-scanner/build/install/plugin-scanner/bin/plugin-scanner path/to/plugin.zip
# Windows: use plugin-scanner.bat at the same path
```

The CLI emits one deterministic schema-1 JSON report to stdout and exits **0**
only on acceptance, **1** on a package/policy violation, **2** on wrong usage.
The report includes the original archive SHA-256, payload digests, plugin ID and
type, verified APK signer certificate SHA-256 values, declared Android permissions,
external URI literals with their source entry, and stable violation categories.
There are no timestamps or machine paths in reports. Never execute a submitted
plugin to inspect it. APK verification and scanning use the same immutable byte
snapshot. Data ZIPs have no signer and do not authenticate an author.

Limits: archives 64 MiB, 4,096 entries, 32 MiB per entry, 128 MiB expanded and
200:1 compression ratio. Data ZIPs additionally allow only 16 MiB compressed,
512 entries, 1 MiB per file and 32 MiB expanded. Manifests are 64 KiB, themes
16 KiB and locale packs 128 KiB. Invalid UTF-8/JSON, duplicate JSON keys,
truncated/ambiguous ZIP structures, CRC disagreement, duplicate or unsafe paths,
special/executable entries and unsupported DEX fail closed. No ZIP entry is
extracted. APK signature verification uses Android apksig; DEX strings and
structures use dexlib2, including materialization of lazy class/method data.

External `http://` and `ws://` literals are rejected except exact `localhost`,
`127.0.0.1` and `[::1]` endpoints for local development MCP/provider services.
These exceptions are reported and never resolved through DNS. Other URI
transports are reported and rejected. HTTP documentation links are also rejected
by this conservative policy. JSON strings are decoded before scanning so escaped
URLs are visible. Credentials in URLs are rejected. The scanner lists literal
URLs; computed, encrypted or fragmented destinations still need source review.
It does not connect to reported addresses. Keep submitted packages/reports free
of secrets. Android install/delete packages, manage users, reboot, secure settings,
master clear, granting permissions and cross-user-full permissions are forbidden.
Other declared permissions remain visible for human review; declarations are not
a sandbox for same-process code.

The existing `scripts/verify-plugins.sh` CI step runs scanner tests, scans current
Hello debug/release APKs and official-theme ZIPs, publishes the SDK to Maven Local
and checks POM/scopes/sources/AAR. No workflow edit or App runtime dependency is
needed. The tests cover valid data, the actual generated themes, malicious ZIPs,
cleartext/escaped URLs, invalid manifests and binary/parser failures. The CLI is
an independent build-time JVM application; it is not shipped in the host APK.

Parser dependencies: dexlib2 2.5.2 (**BSD-3-Clause**); Commons Compress 1.27.1,
Jackson 2.18.1 and Android apksig 9.4.1 (**Apache-2.0**). TestNG 7.10.2 is
test-only (**Apache-2.0**). Upstream library license notices stay in their JARs.
No GPL, AGPL or LGPL component is introduced.

## Submit a version

Current hosts support SDK API levels **1..2** (`THETA_MIN_API_LEVEL = 1`, `THETA_API_LEVEL = 2`).
`ByteJuno/theta-plugins` also publishes a static web directory (`https://bytejuno.github.io/theta-plugins/`)
and a companion `v1/stats.json` (GitHub Releases download counts + independent-repo stars) without
altering the strict `v1/index.json` schema.

- **Fast path (recommended)**: Open the **Submit / Update Plugin** Issue Form in
  `ByteJuno/theta-plugins`. Actions downloads the package, runs `plugin-scanner`, extracts
  `version` / `versionCode` / `apiLevel` / `sha256` / signer fingerprints, and opens a standard PR.
- **Manual PR path**:

1. Publish the source and add the **`theta-plugin`** GitHub topic. Build the exact
   source commit in GitHub Actions, attach the package and artifact attestation.
2. Run the scanner, review every listed URL/permission and submit the JSON report
   with an index PR to `ByteJuno/theta-plugins`. Supply ID, type, API minimum,
   version, HTTPS download URL(s), original package SHA-256, source repository and
   full commit. Code/Hook versions also need the verified signer fingerprint(s).
3. The index reviewer verifies attestation with the expected repository/workflow
   identity (for example `gh attestation verify <package> --repo <owner/repo>`).
   The local scanner does **not** authenticate Actions provenance or grant index
   admission. These identity checks remain mandatory before publication.
4. Per [DESIGN.md §10](DESIGN.md#10-其他设计), data needs one reviewer, code two
   approvals including one maintainer, Hook two maintainers. Authors and conflicted
   reviewers recuse themselves. During the documented single-owner bootstrap,
   single-person review is disclosed; normal dual review begins with the second
   maintainer. Review code diffs for every version and read all data content.
5. Index signing belongs to the protected main-branch environment. Reviewers do
   not receive keys. Approved versions may be rescanned or revoked; report issues
   publicly. Revocation can disable an installed version, with the user's manual
   re-enable choice preserved. Review is not a safety warranty.
