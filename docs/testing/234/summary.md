# Issue 234 validation

Implementation commit: `305361326748c6e07d762926d291f3e359d69958`
Base: `6c87f8d5a2747fa770e5a9bbada6d770792ad0ff`
Branch: `auto/234-market-engine`

Implemented schema-1 strict bounded market parsing; exact-byte Ed25519 verification with explicitly configured host trust; expiration/selection gates; public-HTTPS streaming mirror downloads with pinned DNS, redirect validation, archive caps and SHA-256/APK signer checks; manager-owned data/code staging and explicit confirmation; durable revocation notices using ordinary plugin disable with manual re-enable preserved.

Validation on the implementation tree before this commit:
- `python scripts/preflight.py` with strict `--configuration-cache --configuration-cache-problems=fail`: PASSED, 298.85 seconds.
- App unit tests: 1190 total, 1181 passed, 9 skipped, 0 failures/errors. The skips are existing Windows/POSIX and native graphics scenarios.
- New market tests: 18 passed, 0 skipped. Real JCA Ed25519 signatures, real HTTPS via test socket routing, public-address checks, redirect downgrade/private DNS rejection, fixed/chunked/gzip caps, mirror network/digest fallback, signer mismatch policy, cancellation cleanup, real plugin stores and API-33 Robolectric manager lifecycle.
- Agent-core task UP-TO-DATE with unchanged inputs; existing result 786 total, 785 passed, 1 skipped. Not represented as a fresh core run.
- UI resource verifier: 1008 paired English/Chinese keys. Lint: 0 errors, 136 warnings. Storage fixture checks passed/up-to-date as recorded in preflight.log.
- `git diff --check`: passed. Final fetch showed origin/main already contained; no remote feature branch existed. No protected files changed.

Limits and follow-up:
- APK: not generated. No device/emulator operations; no current-build visual validation (backend-only change).
- JCA crypto tests use the desktop provider. Actual Android API-33 Ed25519 and platform APK signer verification, R8 and final emulator regression remain with the independent reviewer; fake APK signer fixtures are policy evidence only.
- This is a backend entry point. No live production market URL/public key is invented or installed. A host caller must supply pinned or explicitly user-approved third-party keys and feed signed bytes. The marketplace page/index refresh UI belongs to its subsequent integration; normal install confirmation also requires explicit acknowledgement of maintainer revocation authority.
- Hook entries parse and verify, but staging fails closed because the existing manager has no hook package loader.
- Revocation notice/acknowledgement survives restart; failed disables retain an intent for the next accepted-index retry. Manual re-enable is not repeatedly overridden by an identical notice. In-process timestamp rollback is rejected; this does not claim durable cross-restart anti-rollback or trusted wall-clock protection.

Evidence: this event directory's preflight.log, preflight-result.json, market-tests-1.log, market-tests-2.log and six market test XML files. No test logs/APKs or docs/testing summary were committed by the writer. Independent review/CI have not run on this implementation commit yet.
