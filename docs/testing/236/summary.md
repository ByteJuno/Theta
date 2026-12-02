# Issue 236 validation

Implementation SHA: `4a5f1f683d60ef66ed02e2458a7168ced652dd7e`
Tree: `99a898780efe5690039560bc42300cb63b5ac016`
Base: `28b10291db27d797dff5f79e15ed78993594692a`
Original implementation: `dc7bba7e91482578ac9a92e0dd018c5f43f2240d`

Resumed the existing `auto/236-plugin-scanner` implementation after PR capacity reopened. Merged current main without conflicts and verified all 10 issue236 implementation blobs unchanged. The merged tree contains the bounded fail-closed plugin scanner, existing CI script integration, SDK Maven Local packaging and authoring guide. No protected file or App runtime dependency changed. No testing summary was committed by the writer.

- Full `python scripts/preflight.py` passed with strict configuration cache. Successful retry: 149.58 seconds.
- App: 1183 total, 1174 passed, 9 platform skips, zero failures/errors. Fresh on this exact merged tree in the initial attempt; unchanged-input UP-TO-DATE result in the successful retry. The main changes' ChatRecoveryCard/ChatSessionOwner suites total 90 passing tests.
- Agent core: 786 total, 785 passed, 1 skip, zero failures/errors; fresh in successful retry.
- UI resources: 1016 English/Chinese keys; lint: 0 errors / 140 warnings. Storage source verification passed; compileDebugKotlin UP-TO-DATE.
- Scanner: original 17/17 tests retained. Current task is UP-TO-DATE on unchanged implementation/test/fixture inputs; no fresh scanner execution claimed. Per-file Git blob and fixture SHA checks recorded. The task remains wired into existing scripts/verify-plugins.sh CI entry.
- Scanner distribution, SDK publishToMavenLocal, official themes and Hello release Gradle tasks passed in 19.73 seconds with strict configuration cache. SDK metadata verifier passed: coordinates `io.github.bytejuno.theta:theta-sdk:0.1.0-SNAPSHOT`, MIT license, developer/SCM, Compose BOM and compile API scopes, sources/AAR and installed byte equality.
- CLI scans of Hello debug, Hello release and official themes all passed in this round. Hello release was repackaged and its new SHA is recorded below; it is a scanner fixture built from the tested tree before the merge commit was created, not host/device acceptance. Debug/Hook/theme/SDK bytes retain their prior verified SHA.
- Final static preflight and git diff checks passed before committing. HEAD tree exactly matches the tested index. Latest fetch confirmed main unchanged and one tracked open PR, #239. No remote branch or PR yet existed for issue236.

Failure history retained outside Git: first full preflight exited 1 after 441.97 seconds. HistoryProcessTest received `Picked up _JAVA_OPTIONS...` followed by the correct `BLOCKED` response, violating its exact child-output assertion. Only the validation child environment was corrected: omit `_JAVA_OPTIONS`, retain the existing ASCII temp directory using TEMP/TMP. Fresh core retry passed; no assertions/timeouts/source changed. First merge attempt needed the required per-command ByteJuno committer identity; retried successfully without changing Git global configuration. The original round's compile/fixture failures and fixes remain in its logs.

Sample/SDK artifact SHA-256 (no host APK generated):
- `samples/hello/build/outputs/apk/debug/hello-debug.apk`: `827c6ea00a93a6a16ff98b50c8ce5e1b7bf675f11f810c853bab35509f240e42`
- `samples/hello/build/outputs/apk/release/hello-release.apk`: `c5737b73ee7a7a767544b61fd2ea6e41a4cf4e9bb8bebe1239f4c3368e633e5c`
- `samples/hook-fixture/build/outputs/apk/debug/hook-fixture-debug.apk`: `b0445e192dca8034158dd61fa6f66e8b55a3658f0c90abd9f4c3982d206de2ad`
- `build/distributions/official-themes.zip`: `93f16a171ce4e20074ac9d09ed6e60e7d479422c292b0e2d0053d9211fce28d5`
- `sdk/build/outputs/aar/sdk-release.aar`: `3af456321c06c12da7d531bd4f22015464da4acf290c0bdfc5870898675c021f`
- `sdk/build/intermediates/source_jar/release/release-sources.jar`: `493aac5130656f12d936a5aafe4b7439a0fd621e21d32c5ddfcb67d02cde9b5a`

Limits: remote PR CI, paired-keep-size and independent final review/regression remain pending. No phone/emulator operation, host APK, visual, API33 device or device/R8 acceptance claimed. Full verify-plugins.sh host/link matrix was not rerun locally; its new scanner/publication commands were executed directly on Windows. Static scanning inventories literal URLs, not computed/encrypted destinations, and is not a malware safety guarantee. Actions attestation and expected source/workflow identity remain mandatory separate index-review checks. No Maven Central upload occurred.

Libraries: Commons Compress/Jackson/apksig Apache-2.0; dexlib2 2.5.2 BSD-3-Clause; test-only TestNG/Guava Apache-2.0. No library enters App runtime. Prior license evidence remains in the original round.

## Independent review, round 1

Reviewed `d833b68beb45c80a4f11496ed68524573e67be35` against the stated base. The implementation commit's tree matches `99a898780efe5690039560bc42300cb63b5ac016`; the only subsequent change was this summary, so the existing validation evidence applies to the reviewed implementation.

GPU probes found quadratic work in URL candidate discovery and trailing-punctuation removal. Before repair, URL-free 16/32 KiB text took 1063/4184 ms, and a valid stored ZIP containing 1 MiB of plain text did not finish within a 15-second child-process observation window; that probe child was forcibly stopped. A valid URL with 16/32 KiB of internal closing parentheses took 213/838 ms. These are retained failure observations, not passing acceptance results.

The repair searches once per scheme token, preserves URL detection after leading digits/punctuation, and trims trailing punctuation with a backward character scan. Added a permanent scanner regression covering the maximum data-text size, long scheme-like text, internal/trailing URL punctuation, and adjacent prefixes. No existing assertions or timeouts were weakened.

Final targeted verification used only the approved `theta-gpu-test :agent-core:test` entry with temporary, uncommitted scanner test wiring: `ScannerPolicyProbe.boundedPlainTextScan`, `schemeBoundariesKeepEndpointPolicy`, and `punctuationHeavyUrl` all passed (3 tests, zero failures, Gradle exit 0). The 1 MiB CLI scan completed in 249 ms including JVM startup; 500,000 internal punctuation characters took 7 ms. HTTP rejection, HTTPS inventory, IPv6 loopback exemption and unsupported-scheme rejection remained intact. The temporary wiring and probes are excluded from the repair commit. The scanner's full TestNG suite and device regression were not rerun by this reviewer; the controller's final-commit checks remain applicable.

## Build dependency resolution after CI return

Implementation `c430d563d0cc353fa3c20d785c0c17fb21de05c0` on reviewer head `a0ac7dbb388c6aaa8eac12ac036d1492d78bf729` and main `5d364f0d5ea023871bfd3bb50cb96e2eb0aae956`.

The failed build stopped while resolving the Kotlin 2.4.0 plugin classpath of the included build. CI searched only Plugin Portal. Added Maven Central before Plugin Portal in build-logic plugin management. All four Kotlin POMs identified in the failed log returned HTTP 200 from Maven Central. The previous build failed separately with HTTP 429 while fetching Robolectric. Dependencies, versions and regression assertions are unchanged.

Full preflight passed in 476.42 s with strict configuration-cache handling. The app suite executed 1,224 tests (1,215 passed, 9 skipped). Core was UP-TO-DATE. Storage fixture, resource verification and lint completed. The scanner suite executed all 18 tests successfully, including the reviewer's regression. SDK Maven Local publication and the POM, dependency scopes, AAR and sources verification passed. Local builds used existing Gradle dependency caches. No host APK was produced for acceptance, and no phone or emulator was used. Fresh GitHub CI, paired-keep-size and independent emulator regression remain pending for this head. The full verify-plugins.sh smoke sequence was not run locally this round.
