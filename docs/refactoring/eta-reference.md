# Eta-informed Theta refactoring

## Reference and boundaries

- Correct upstream reference: https://github.com/Mangi-11/Eta at
  `0e8657e69e88df2730c8698c819a635d98fabd1c` (main), checked out separately
  in `/workspace/Eta-upstream`.
- Correction: batch 1 initially inspected the user's fork, ByteJuno/Eta at
  `c86d5cd`, not its upstream. GitHub repository metadata confirms both parent
  and source are Mangi-11/Eta. Keep that fork checkout only as historical context;
  it is not the reference for subsequent refactoring.
- Theta starting point: `07ea7a9` (main).
- Eta is a single Android module. Theta already separates `sdk`, `agent-core`,
  host/plugin execution and application UI. Preserve these stronger boundaries;
  do not replace Theta with Eta or migrate users' databases as a side effect.
- The actual upstream checkout has a GNU GPL v3 LICENSE; the previously inspected
  fork has PolyForm Noncommercial 1.0.0. Theta uses MIT. This work compares
  responsibilities, not source text transplantation. No Eta implementation is
  copied. Any future source reuse needs a separate license/notice review.

## Observations

Eta's `agent/runtime/AgentRuntimeSession.kt` gives one run explicit ownership of
its runtime state and guards terminal publication. Its
`agent/model/AgentContextSession.kt` separates replaceable model context from
append-only transcript and commits a context snapshot before swapping it.
These are useful architectural references, not drop-in implementations for
Theta's ledger, journal, checkpoint and uncertain-effect recovery protocols.

Theta's `ChatSessionOwner.kt` started at 1,226 lines, combining UI projections,
stream buffers, run resources, history selection, approvals and finalization.
Its existing per-session execution maps and application-owned coroutine scope
must remain intact. Moving names alone is not a full runtime redesign.

### Recheck against actual upstream

The two reference classes were compared directly, normalizing package names only.
They are not equivalent to the user's fork:

- Runtime separates IPC/archive packages and exposes a committing state. Terminal
  publication includes a host callback outside the session lock, before result
  subscribers are notified, so session ownership can be released before a client
  submits another turn. This makes finalization/reentrancy a concrete next review
  target, not a claim that batch 1 already implements it.
- Context management uses typed `AgentMessage` lists rather than JSON arrays,
  accepts tool/projection/cache/subagent context inputs, and reports compaction
  usage/archive outcomes. It still persists a candidate before replacing context.
- Fork-specific enqueue and display flags are not present in that runtime class;
  do not attribute those additions to upstream or remove Theta features to match.

Batch 1 remains a Theta-local state/stream extraction. Its implementation has not
been replaced with upstream code. Hold merge pending review against the corrected
reference and CI; the correction is not a full architecture audit.

## Batch 1: runtime/presentation boundary

Implemented:

- `ChatState`: immutable UI projection in its own file; no serialized format change.
- `ChatSessionRun`: run-owned history reference, job, timing, scheduled context
  and stream. The owner still serializes admission and resource hand-off.
- `ChatRunStream`: synchronized, bounded text preview/live tail, request changes,
  retired-request rejection and irreversible close. A new request clears the
  live tail even if its first event contains no text; previously the separate
  cached live-thought value could retain the preceding request's tail.
- Owner delegates stream updates and final cleanup; no changes to provider
  selection, SDK interfaces, tool permissions, history schemas or durable
  recovery. Late-event filtering applies to presentation buffers only; it does
  not claim to redesign entry-channel delivery or durable result publication.

Regression coverage: text/reasoning projection, whitespace, request transitions,
retired events, finish/failure, idempotent close, independent sessions, bounds,
and concurrent callbacks/close. Existing `ChatMultiSessionParallelTest`,
`ChatSessionOwnerTest`, scheduled-run and SDK tests remain integration coverage.

Validation: use Theta's existing GitHub Actions PR Check (compile, unit tests,
lint). No local Gradle or device installation is part of this batch. Test source
presence is not evidence of a passing run; consult the PR's check results.

## Next batches (not implemented here)

1. **Run finalization coordinator:** isolate final outcome, notification delivery,
   history hand-off and queue continuation; inject failures at each boundary.
   Do not let a notification/plugin exception strand active UI state.
2. **Context lifecycle:** isolate proactive compaction, mandatory request limits,
   durable checkpoint commit and retry decisions while preserving ledger/journal
   evidence. Never automatically replay an uncertain side effect.
3. **Timeline projection:** derive UI sections from stable message/call identity,
   keep streaming updates local, preserve tool approval and recovery actions.
4. **Presence routing:** use one foreground/background policy for in-app status,
   floating window and fluid cloud, retaining execution identity for actions.

Keep each batch independently reviewable. Existing model-per-session and chat
readability PRs are not folded into this branch; recheck integration on merge.
