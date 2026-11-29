# Issue 180 validation

Implementation SHA: `fb9a52a04ddf5b6af9d4ffcec3ecd75b2075e137`.
Tested tree: `ccd30229062aea6ecc8e918060055e199a4630cb`.
RETURN source head: `f2ba7a5637bd27727826b2ae44a3485bc62c2b69`.
Latest fetched main: `cafd4c64c4a23a14c61eb8fd7a70ba956b0bcde2`.
Remote PR branch and main are included; no reviewer additions or conflicts were present.
APK / SHA-256: not generated.

Second RETURN repairs: schema 10 moves content-free request/session receipts out of cascading composer parts and migrates schema 9 receipts. Session deletion still removes text, images, documents and chunks. Receipt insertion remains atomic with the draft. Both in-memory and stored merged image/document totals are checked before admission; overflow preserves the existing draft and leaves the request retryable. Successful admission reloads the committed snapshot. Parser timeout displays the existing bilingual failure text; genuine lifecycle cancellation propagates, and unfinished imports remain retryable. Production deadlines and assertions retained.

Full python scripts/preflight.py passed in 118.6s with --configuration-cache --configuration-cache-problems=fail --no-build-cache. App: 1023 tests, 1014 passed, 9 skipped; core: 736 tests, 735 passed, 1 skipped; zero failures/errors. App results and lint are reused from the same unchanged app/production inputs in this round; core tests reran after correcting legacy-schema fixtures. Resource validation: 792 bilingual keys. Lint: 0 errors, 115 warnings. Storage fixture source validation and Kotlin compilation passed.

GPU host gpu: 57 targeted tests, zero failures, GRADLE_EXIT=0 in 135.1s. Includes all entry tests, ChatScreenStateTest, HostUiLifetimeTest and SharedImportPersistenceTest. Six added test methods cover schema 9 migration/deletion/reopen with no retained content; stored image/document overflow without poisoning the database; pending picker completion during mixed share for both attachment kinds and retry; successful storage-to-memory merge; stale Activity state after deleting the original session; real production 10000ms binding timeout, failure feedback, retry and lifecycle cancellation. Android queued time is advanced; no production timeout is changed.

Failures retained in this round: targeted-r1.log/XML (Robolectric service-binding harness NPE, fixed in ContextImpl shadow); preflight-final.log/XML (seven legacy schema fixtures retained the newly added table, corrected without removing assertions); gpu-final.log (exit 127, zero tests, CRLF archive conversion). Linux scratch wrapper was restored from the exact Git blob without modifying the repository wrapper. Final GPU and preflight tree equals the implementation commit tree.

Previous history remains in event-runs/74a6af2b-8bf0-4a57-890e-06c6b42082a7 and event-runs/1167015e-00a3-4ef6-869a-bb7e555d03fa. Earlier implementation SHAs c1836489e3c205e21be8c0e41abde604cd67c6b8 and 8f993854604e5ca18d2aced18176508701034a29 retain their own evidence; none is relabeled as current-head CI or device acceptance. The reviewer raw second-RETURN evidence is recorded locally in reviewer-evidence.log and reviewer-raw-excerpts.log. No raw logs, XML, Probe, APK or docs/testing summary committed by this writer.

未生成 APK（APK SHA 未生成），未操作手机或模拟器，视觉未验证。Robolectric Activity/Compose 与 GPU 主机 JVM 测试不等于当前 APK 像素、真实 URI 授权/解析子进程或系统旋转/进程死亡验收。QS/默认助手、输入法/合成器、OEM/Root/无障碍、API33 真机、R8/签名和 S1/S2 最终回归仍交独立审核端。本实现 SHA 的远端 CI 尚未运行，未复用旧 head 的 CI。

Evidence: `E:\Desktop\AI研究\theta-auto-loop\event-runs\92482850-e16a-4f6c-a1c7-cde6d935105b`.
