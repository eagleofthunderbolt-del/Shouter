# SHOUTER-T-002 implementation traceability

## Current authoritative status — 2026-12-17 (supersedes stale status below)

This current-state section supersedes all earlier status statements in the retained historical material below. Historical records are preserved unchanged for audit.

### Corrective implementation and independent review
- Original PR #7 remains OPEN / DRAFT / UNMERGED at `1f0f435c7c15fe314fb89e76cfa4a2843523bc79`. AI B's review of that original head remains **NOT ACCEPTED; changes required** because its public processor API bypassed ingress confirmation.
- Corrective PR #8 remains OPEN / DRAFT / UNMERGED, mergeable=true, six changed files, stacked on PR #7. Its latest branch commit is a documentation-only traceability correction after the reviewed implementation commit; consult the PR for the live head SHA.
- AI B submitted one GitHub review on PR #8 (state COMMENTED; review ID `6380830565`) with explicit disposition **ACCEPTED FOR T-002 IMPLEMENTATION** at implementation commit `a2328be9c07e3e356a7beef6b09a58dab2ed832d`. This is limited to the reconciled platform-neutral T-002 deliverable, not PR #7 standalone, downstream platform work or the Shouter product. There are zero inline review threads.
- The review verified the processor execution class is file-private and ingress-owned; public execution is available only through `accept(TerminalCommandObservation)`, requiring confirmed observation, known source identity, designated assistant-message scope and fully captured current message text under the later Owner correction and accepted PR #10 amendment; V01–V13 remain covered plus repeated-pause regression; and `versionName` is restored to `0.1.0` with `versionCode = 1`.
- Workflow #141 / run `49910162246` completed SUCCESS on implementation commit `a2328be9c07e3e356a7beef6b09a58dab2ed832d`. Verify job `153820876950` passed setup, checkout, Java/Gradle setup, JVM unit tests, debug APK assembly and artifact upload. A subsequent documentation-only status correction was committed; its own workflow is separate and must not be conflated with #141.
- Exact-head artifact `17049394895`, `shouter-debug-apk`, 820,597 bytes, SHA-256 `f655d3bb6e1dc8492585c9b26d7cf3bf6f7301bc31c14fbacbcb0dc0256f231e`, expires 2027-03-16. [Workflow #141](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49910162246) · [Artifact](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49910162246/artifacts/17049394895).
- Earlier workflow #140 / run `49909517799` passed on code/test commit `2637b9e840d827f4e96f020881b383ac98cba81e`; its artifact is historical and is not substituted for exact-head workflow #141.
- Exact latest-branch-head CI is now complete: workflow #143 / run `49911261728` passed on documentation-only head `c7f89fe081c02bc85e653fbd98441ed1cc8883f8`. Verify job `153824805139` passed JVM unit tests, debug APK assembly and artifact upload. Artifact `17051627263` (`shouter-debug-apk`), 820,598 bytes, SHA-256 `31fe09a6f5ea58e18794a8a4dcd8137b7a11fc95560fd872ab64f6147a5472a7`, expires 2027-03-16. [Workflow #143](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49911261728) · [Artifact](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49911261728/artifacts/17051627263).

No merge, release or deployment occurred.

### T-002 acceptance boundary and evidence
- **T-002 implementation is accepted by AI B at implementation commit `a2328be9c07e3e356a7beef6b09a58dab2ed832d`.** The subsequent change is documentation-only. The original PR #7 head remains not accepted as a standalone implementation.
- CI establishes JVM unit tests, debug APK assembly and artifact upload only. It does not establish Android instrumentation, production notifications, durable pause/clearance, Chrome/Android producers, composer insertion, Auto Follow, background/split-screen behavior or real device/browser operation.
- The current producer evidence requirement is the five-field command-observation contract recorded in the controlling amendment below: source identity, designated assistant-message text snapshot, observation disposition, designated assistant-message scope and text-capture disposition. Each platform producer must establish the designated message and full available text capture, and fail closed when source, scope or capture is unknown, mixed, clipped, truncated or ambiguous. Generation completion and whole-response finality are not prerequisites.
- Production Owner notification delivery, durable pause across process death and explicit clearance, Chrome and ChatGPT Android integrations, guarded composer insertion, Auto Follow, Android lifecycle/background/split-screen behavior, and instrumentation/device testing remain outstanding integrated-product requirements.
- The current in-memory pause is not production durability evidence. Automatic message submission remains disabled.
- TC-003–TC-009 remain NOT PROMOTED / NOT ASSIGNED / NOT STARTED. The Owner's breadth-first integrated implementation direction controls sequencing but does not waive HEI task-start or action-specific gates.
- No live external submission, message send, permission change, device installation, merge, release or deployment occurred.
- Concept C logo/launcher integration remains deferred and is not a T-002 acceptance blocker.

### Authoritative links
- Repository: https://github.com/eagleofthunderbolt-del/Shouter
- Original PR #7: https://github.com/eagleofthunderbolt-del/Shouter/pull/7
- Corrective PR #8: https://github.com/eagleofthunderbolt-del/Shouter/pull/8

---


## HISTORICAL SNAPSHOT — SUPERSEDED (retained for audit)

This section records an earlier checkpoint before AI B's corrective PR #8 review and before the latest branch-head CI. Its statements that PR #8 review was pending and that the correction was not accepted are historical only. The authoritative status is the current summary at the top of this file.

### Latest corrective work
- Corrective branch: `hei-pilot-002/shouter-ingress-boundary-fix`, based on reviewed PR #7 head `1f0f435c7c15fe314fb89e76cfa4a2843523bc79`.
- The processor execution class is now file-private in `ShouterCommandIngress.kt`; the public `ShouterCommandProcessor` type and direct `process(String)` API have been removed. The public ingress constructs and owns the private processor, and command execution can only be reached through `accept(TerminalCommandObservation)`.
- Processor behavior tests have been moved behind ingress observations. V01–V13 remain covered; an additional regression exercises repeated paused commands.
- The unexplained `versionName` bump from `0.1.0` to `0.2.0` has been reverted; `versionCode` remains 1.
- These commits are on a separate corrective branch. Exact-head push workflow #140 / run `49909517799` completed SUCCESS on `2637b9e840d827f4e96f020881b383ac98cba81e`; its verify job passed JVM unit tests, debug APK assembly and artifact upload. Artifact `17049658133` is 820,598 bytes, SHA-256 `1d5f20469e7af391088c5f10d73e947687592d333c53f408b649a3769be48016`, expires 2027-03-16. This is not Android instrumentation or device evidence.
- Corrective PR #8 is OPEN / DRAFT / UNMERGED, six changed files, mergeable=true. No AI B review has been submitted on PR #8; independent review remains pending. The correction is not accepted yet.
- Original PR #7 remains OPEN / DRAFT / UNMERGED and its implementation remains NOT ACCEPTED pending independent review of the correction.

### Original PR #7 review state
- GitHub PR review API has one submitted AI B review, state `COMMENTED`, with explicit disposition **NOT ACCEPTED; changes required**. There are zero inline review threads. The platform rejected `REQUEST_CHANGES` because the connected reviewer identity is also the PR author; the substantive disposition remains a comment, not acceptance.
- Original PR #7 exact-head workflow #133 passed JVM unit tests and debug APK assembly only. It does not establish Android instrumentation or product integration evidence.

### Repository and disposition
- Repository: https://github.com/eagleofthunderbolt-del/Shouter
- PR #7: https://github.com/eagleofthunderbolt-del/Shouter/pull/7
- Branch: `hei-pilot-002/shouter-command-core`; base: `hei-pilot-002/shouter-r1-core`.
- Shared-ingress implementation commit: `41bdd9dcc6b800c0b9d12e90a8722ba416ca9e04`; executable ingress-test commit: `d93e808b4e012daf210ec49475c7ebf63f3730db`.
- Shared contract v1.0 and the corrected vector classification are committed in the current branch history. The exact branch tip and its CI evidence are maintained in the PR #7 authoritative live-status block; this file does not embed the SHA of its own containing commit.
- PR #7 remains OPEN / DRAFT / UNMERGED; GitHub reports `mergeable=true`. No merge, release, or deployment.
- GitHub PR review API has one submitted AI B review (COMMENTED), explicitly NOT ACCEPTED; zero inline review threads. See the current review-state section above.

### Owner product contract
- Shouter is command-driven: the AI appends a designated Shouter command at the end of its response; Shouter recognises it and performs its defined action.
- `Shouter-ImDeactivating` returns exactly `Wake up and read`; no shutdown or other lifecycle effect is inferred.
- `Shouter-NotifyOwner` notifies the Owner and pauses subsequent Shouter command actions until explicit Owner-controlled clearance.
- `Shouter-NotifyButContinue` notifies the Owner and continues; it does not enter or clear pause.
- Only `Shouter-NotifyOwner` has pause-and-clear behavior. No timeout, silence-based resumption, inferred clearance, resume token, or invented wrapper syntax.
- Malformed, ambiguous, attached, or non-terminal command-like text fails closed.
- No response/identity ledger, 10,000-entry ledger, tombstones, migrations, ledger-based deduplication, 256-active-request limit, or equivalent request ceiling is required.
- Concept C logo/launcher integration is DEFERRED by Owner instruction and is not a current acceptance blocker.

### Implemented bounded core
- `ShouterCommandParser.kt` parses configured exact terminal tokens and rejects malformed/ambiguous/non-terminal command-like text.
- Command execution is implemented as a file-private processor in `ShouterCommandIngress.kt`; the separate `ShouterCommandProcessor.kt` contains only result types and the Owner-clearance gate contract. No public processor constructor or direct execution method is exposed.
- `ShouterCommandIngress.kt` is the shared platform-neutral producer gate. It invokes the processor only when response completion and terminal finality are both explicitly `CONFIRMED`; `NOT_CONFIRMED` and `AMBIGUOUS` return without command action.
- `docs/SHOUTER-CONTRACT-v1.0.md` freezes the semantic contract and vectors V01-V16. V01-V13 have executable JVM counterparts; V14-V16 are future platform acceptance vectors only.
- `Shouter-ImDeactivating` produces the exact payload `Wake up and read`.
- `Shouter-NotifyOwner` creates a typed local notification request and latches command processing in a paused state.
- `Shouter-NotifyButContinue` creates a typed local notification request without creating or clearing pause.
- While paused, subsequent valid commands are suppressed. An injected `OwnerClearanceGate` consumes a one-shot explicit clearance decision.
- `OwnerNotificationRequested` is a local typed request only, not delivered external notification.
- Production Owner-clearance provider is absent; pause is in-memory and not process-death durable.
- `MainActivity` remains a synthetic parser harness. `[[TEST_...]]` tokens are test fixtures, not product syntax.
- Ledger/database, migrations, tombstones, history, request ceiling and ledger deduplication infrastructure are absent.

### Exact-head CI
- Shared-contract branch tip `c83b6a2417d22fc44b216aa7957d8c772bfa2183` passed exact-head push workflow [49894680102](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49894680102) (run #127). Verify job `153764602832` passed checkout, Java/Gradle setup, unit tests, debug APK assembly, artifact upload and cleanup. Artifact [shouter-debug-apk / 17043594315](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49894680102/artifacts/17043594315), 820,591 bytes; SHA-256 `6810f579bd7df04152a231616c0bbf8b66cf2c2e5206fc75bf8cb851d70fdf53`.
- Prior implementation/source head `ecf5f5a0a2b5e2f83d57f3a9035e0887ba264ea3` passed exact-head push workflow [49877056190](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49877056190).
- Verify job `153702368267` passed checkout, Java/Gradle setup, unit tests, debug APK assembly, artifact upload and cleanup.
- Artifact [shouter-debug-apk / 17035069207](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49877056190/artifacts/17035069207), 817,237 bytes; SHA-256 `869bd6028789b5877ecb806f1caa3fbc2423c03e1eb74bd039ee17bcc57ee6a4`.
- Prior documentation-only branch tip `991652bd582faa0b95525e9024b70f3b864afecc` passed exact-head push workflow [49877944337](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49877944337).
- Verify job `153705468238` passed checkout, Java/Gradle setup, unit tests, debug APK assembly, artifact upload and cleanup.
- Artifact [shouter-debug-apk / 17037616229](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49877944337/artifacts/17037616229), 817,236 bytes; SHA-256 `dd199c5fdf6df1c94fba5301d643b48555f362f1a8d1d3881da81155425a63ca`.
- Subsequent documentation-only branch tip `baa52949bf179d5f509ace8e06c1c17f08eaede8` passed exact-head push workflow [49879407712](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49879407712); verify job `153710642570` passed unit tests, debug APK assembly and artifact upload.
- Artifact [shouter-debug-apk / 17036203948](https://github.com/eagleofthunderbolt-del/Shouter/actions/runs/49879407712/artifacts/17036203948), 817,236 bytes; SHA-256 `a999135bfc7e5801545f8b1fe41bcd404e31f6a47a40d3a7c4fc62b310e4b16c`.
- The traceability file records the implementation/source head and its CI. The PR live-status block records the current branch tip and its exact-head CI. A commit cannot contain its own final SHA in the file it commits without a self-referential Git object.
- These runs prove configured unit-test/build/artifact workflow success only, not product acceptance or Android device/runtime behavior.

### Independent review state
- AI B's latest independent reassessment on record was posted 2026-12-16 19:53:24 UTC against prior exact branch tip `4e81b155644893fc6c00e7274c812bd00fbd90e8`. A new independent review of shared-contract head `c83b6a2417d22fc44b216aa7957d8c772bfa2183` was requested in the Task Record; no acknowledgement or acceptance is inferred. Product disposition remains **NOT ACCEPTED**.
- AI B confirmed the parser KDoc correction and identified one residual documentation-only tense defect in this summary. The KDoc and reviewer-summary corrections were committed in `fc1e931...`; this revision removes the stale 'being reconciled' wording and records the review chronology as completed. No runtime logic or implementation behavior changes.
- The 19:43:26 UTC review confirmed PR #7 remained OPEN / DRAFT / UNMERGED, with nine changed files and zero submitted GitHub reviews. Exact-head workflow `49887677671` was still in progress at review time; no terminal result or artifact was available then.
- The earlier 19:40:40 UTC review of `9134af...` identified the two original documentation defects. Both were corrected in `fc1e931...`; the 19:43:26 UTC follow-up identified only the stale tense wording corrected here. Earlier review chronology remains preserved in the Notion Task Record and PR history.
- The 19:37:45 UTC reassessment corrected the earlier terminal-protocol blocker finding: the Owner-defined response-completion boundary plus exact literal terminal command is the contract; no additional sentinel, wrapper, Markdown fence or resume token is required or authorized. Producer-specific completion/finality proof remains required.
### Outstanding NOT IMPLEMENTED / NOT VERIFIED
1. External Owner notification delivery; current implementation only emits a local typed request.
2. Production Owner-clearance provider and durable pause across process death.
3. GPT Web/Chrome command producer and Chrome auto-follow.
4. ChatGPT Android command producer.
5. Android background/split-screen runtime, including lifecycle/process-death and real-device behavior.
6. Composer insertion/submission of `Wake up and read` and delivery verification.
7. Real-device instrumentation.
8. Chrome auto-follow remains separately scoped: follow streamed response content; keep terminal Shouter command visible at completion; follow composer and inserted payload; suspend on manual upward scroll; resume at bottom; never submit/send as a scrolling side effect. Resize, zoom, long conversations and UI-regression tests remain required.
- Concept C logo remains deferred and is not an acceptance blocker.
- No merge, release, or deployment.

---

## HISTORICAL SNAPSHOTS — SUPERSEDED; RETAINED FOR AUDIT ONLY

The following records are retained to preserve the implementation history and prior handoff claims. They are not current requirements or current status. In particular, any historical statement that Owner command semantics are unimplemented, that exact-head CI is pending, or that generic parser fixture actions are the final command contract is superseded by the authoritative current-state section above.

### Original parser-only corrective branch snapshot

- Repository: https://github.com/eagleofthunderbolt-del/Shouter
- Corrective branch: `hei-pilot-002/shouter-command-core`
- Parent baseline at that time: `e296f5d10d32b56444223796ff771d11f9ee75a0`
- The initial corrective branch introduced a pure configurable parser and removed the ledger-heavy approach.
- Initial parser actions were named `REACTIVATE`, `NOTIFY_OWNER_ATTENTION`, and `NOTIFY_OWNER_BROKEN_LOOP`. Those generic fixture action names were subsequently replaced by the Owner-defined processor mappings.
- The initial parser-only CI run and its test vectors are historical evidence only. They are not the current-head verification.

### Original parser test vectors — historical

The initial `ShouterCommandParserTest` exercised parser mechanics using synthetic fixture tokens, not product syntax: terminal configured token recognition, body preservation, ordinary response, non-terminal command-like text, trailing whitespace, missing separator, overlapping/duplicate/blank configuration, empty response, and empty configuration.

### Original unresolved-dependency snapshot — superseded

The earlier list stating that Owner command behavior was not implemented, that the Owner-defined command processor still needed to be added, and that exact-head CI was pending predates the subsequent processor implementation and successful current-head CI. Those statements are retained as history only. The actual remaining production/platform gaps are listed in the authoritative current-state section.

### Removed superseded implementation — historical

The corrective branch removed the previous SQLite `ShouterLedger`, schema/migration logic, normalized event model and platform adapter contracts coupled to that ledger workflow, 10,000-entry retained identity capacity, 256 active-request ceiling, reservations, tombstones, audit history, recovery/reconciliation machinery, ledger-specific fake adapter evidence and tests, and the old in-memory response-ID set. None of those are current Shouter requirements.



## AI B scope-reconciliation disposition and controlling amendment — 2026-12-17

AI B reviewed the proposed no-ledger reconciliation and returned **ACCEPT WITH REQUIRED CHANGES**. The architectural direction is accepted: the older ledger, identity-retention, tombstone, migration, ledger-deduplication and request-capacity design is superseded by the Owner's explicit command-driven correction. This amendment incorporates the four required changes below. It is append-only; the original candidate, T01–T31 definitions, prior task-start record and implementation history remain preserved as historical evidence. Where old fixed-scope clauses conflict with this amendment, this amendment is the controlling T-002 scope.

### 1. Individually reconciled T01–T31 vectors

Each original vector receives exactly one disposition. "Transferred" means the old acceptance obligation is replaced by a separately gated downstream task, not retained as T-002 acceptance. "Replaced" identifies current core vectors that preserve relevant non-ledger behavior. "Superseded" means the old ledger/event-ID behavior is no longer a Shouter requirement.

| Original vector | Disposition | Replacement or destination |
| --- | --- | --- |
| T01 — valid GPT Web ResponseFinished | TRANSFERRED | TC-005 owns Chrome producer evidence for intended source identity, isolation of one designated assistant message and complete available text capture. Generation completion/finality proof is not required. Core command semantics are covered by V01–V02. No response/event identity ledger. |
| T02 — valid ChatGPT Android ResponseFinished | TRANSFERRED | TC-006 owns Android producer evidence for intended source identity, isolation of one designated assistant message and complete available text capture. Generation completion/finality proof is not required. Core command semantics are covered by V01–V02. No response/event identity ledger. |
| T03 — replay same participant/event ID | SUPERSEDED | Event-ID deduplication is removed; no replacement identity store. |
| T04 — same response ID across participants | SUPERSEDED | Participant-scoped response identity is removed with the ledger. |
| T05 — two distinct consecutive response IDs | SUPERSEDED | Response-ID cardinality is not part of the command protocol. Each completed response is independently evaluated for a terminal command. |
| T06 — empty/whitespace event ID | SUPERSEDED | Event IDs are not part of the command wire contract. Malformed command text remains covered by V09–V10. |
| T07 — oversized/control-character event ID | SUPERSEDED | Event-ID validation is removed. Exact command parsing and malformed-input no-op behavior remain covered by V09–V10. |
| T08 — unsupported schema version | SUPERSEDED | The normalized event schema/version subsystem is not part of T-002. |
| T09 — missing response correlation | TRANSFERRED | TC-005 and TC-006 must establish intended source identity, one designated assistant-message scope and complete available text capture from their respective producers. Response completion and terminal finality are not required. Stable response IDs are not required by the Owner command protocol. |
| T10 — concurrent duplicate reservation | SUPERSEDED | No durable reservation or deduplication transaction exists in the corrected core. |
| T11 — repository/process recreation preserves identity key | TRANSFERRED | Only the production pause guarantee transfers to TC-004: NotifyOwner pause must survive process death/restart until explicit Owner clearance. Ledger-key persistence is superseded. |
| T12 — unresolved RESERVED/ACTION_ATTEMPTED recovery | TRANSFERRED | TC-004 owns crash-safe durable pause/clearance behavior. Ledger reservation uncertainty is superseded; notification transport uncertainty remains in TC-003. |
| T13 — SQLite transaction/storage failure | SUPERSEDED | T-002 has no SQLite ledger or storage transaction. |
| T14 — 10,000-entry retention/capacity | SUPERSEDED | No ledger retention, eviction policy, request ceiling or capacity subsystem is required. |
| T15 — OwnerAttentionRequested | REPLACED | V02 and V03 preserve both Owner-notification command behaviors. TC-003 owns production notification transport/delivery; T-002 only emits a local typed request. |
| T16 — BrokenLoopReported | SUPERSEDED | No broken-loop command/category or Shouter diagnosis is part of the three-command product contract. |
| T17 — no command event | REPLACED | V08–V10 require ordinary, non-terminal, malformed or attached command-like text to produce no action. |
| T18 — adapter outcome absent/ambiguous | TRANSFERRED | TC-003 owns notification transport outcomes; TC-008 owns composer insertion outcomes. REQUESTED, ACCEPTED, DELIVERED, INSERTED, SUBMITTED and verified delivery remain distinct. T-002 performs no external adapter action. |
| T19 — adapter explicitly rejects request | TRANSFERRED | TC-003/TC-008 own their respective adapter rejection and failure outcomes; no adapter implementation is included in T-002. |
| T20 — fake adapter delivery evidence | TRANSFERRED | TC-003/TC-008 define real adapter evidence within their own scopes. Fake delivery evidence and DELIVERY_VERIFIED are removed from T-002 acceptance; local request creation is not delivery. |
| T21 — same participant/response ID, different event IDs | SUPERSEDED | Response identity deduplication is removed. |
| T22 — response identity survives schema migration | SUPERSEDED | SQLite schema migration and identity preservation are removed. |
| T23 — same response ID across GPT Web and Android | SUPERSEDED | Cross-platform response-ID namespace isolation is removed with response identity storage. |
| T24 — command ID replay with different event IDs | SUPERSEDED | Command-ID identity and deduplication are not part of the command protocol. |
| T25 — command ID reused for another type | SUPERSEDED | Command IDs and typed command reservation are removed. Exact literal command mapping remains V01–V03. |
| T26 — crash before transaction commit | SUPERSEDED | No reservation/request database transaction exists in T-002. |
| T27 — crash after transaction commit | SUPERSEDED | No durable ledger/request transaction exists in T-002. |
| T28 — inconsistent reservation/request pair | SUPERSEDED | Ledger reconciliation states are removed. Production pause crash consistency is separately assigned to TC-004. |
| T29 — CONFIRM_REQUEST_EXISTS | SUPERSEDED | No local ledger/request reconciliation API is part of T-002. |
| T30 — CONFIRM_NO_REQUEST_NO_ACTION and retained tombstone | SUPERSEDED | No tombstones or identity-retention mechanism is required or permitted by the corrected scope. |
| T31 — ambiguous/mismatched ledger evidence | REPLACED | V06–V07 require ambiguous completion/finality to fail closed with no command action. Ledger evidence matching/reconciliation is superseded. |

Historical vector definitions, earlier results and review comments remain unchanged in the source Candidate and prior records. This table is the current per-vector disposition; it does not erase or rewrite the historical test record.

### 2. Revised SHOUTER-T-002 boundary

**T-002 deliverable:** the platform-neutral, deterministic command parser, processor and ingress core, its terminal-observation data contract, and deterministic JVM tests for the Owner-defined command semantics.

Included and retained in T-002:
- Exact parsing of the three literal terminal commands, with whitespace separation and trailing-whitespace handling.
- Exact mapping: Shouter-ImDeactivating → Wake up and read; Shouter-NotifyOwner → local Owner-notification request plus command pause; Shouter-NotifyButContinue → local Owner-notification request without entering or clearing pause.
- A platform-neutral terminal observation contract using the five fields specified in the controlling Owner-correction amendment below: source identity, designated assistant-message text snapshot, observation disposition, designated assistant-message scope and text-capture disposition. Command admission requires confirmed observation, known intended source, designated assistant-message scope and fully captured current message text. It does not require generation completion or whole-response finality.
- Fail-closed handling for incomplete, ambiguous, malformed, attached, ordinary and non-terminal command-like inputs.
- Explicit one-shot Owner-clearance gate at core level; NotifyButContinue never clears pause.
- Deterministic JVM tests V01–V13. V14–V16 remain future platform acceptance vectors, not completed T-002 tests.
- A local typed notification request only. T-002 does not perform external notification, composer or other platform side effects.

Explicitly OUT OF T-002 and subject to their own qualification, promotion, assignment and task-start gates:
- GPT Web/Google Chrome producer implementation and Chrome Auto Follow — TC-005.
- ChatGPT Android producer implementation — TC-006.
- Production Owner notification delivery, including transport/permission/channel handling — TC-003.
- Production Owner-clearance UX/provider and durable pause storage/crash consistency — TC-004.
- Android background/split-screen runtime behavior — TC-007.
- Composer insertion safeguards and any delivery verification — TC-008.
- Android instrumentation runner/dependencies and real-device/emulator execution — TC-009.

The TerminalCommandObservation and shared ingress contract are retained as platform-neutral T-002 interfaces. Concrete Chrome and Android producers/adapters are transferred to TC-005 and TC-006 respectively. No adapter implementation is implied by the interface.

### 3. Pause guarantee and downstream ownership

The current in-memory pause is acceptable only as a platform-neutral core behavior and is not production durability evidence. The production integration must preserve a NotifyOwner pause across process death and restart until an explicit Owner-controlled clearance is accepted. Process restart, app relaunch, notification delivery failure, silence, timeout, unrelated responses or NotifyButContinue must never clear that pause. TC-004 owns the durable state, crash-consistency, explicit clearance UX/provider and corresponding tests. PR #7 does not satisfy this production requirement.

### 4. Retained non-ledger correctness obligations

The following obligations remain mandatory:
- Only the exact three Owner-defined literal commands are recognized at the terminal position of the fully captured designated assistant-message text snapshot; terminal position is evaluated within that observed message text and is not proof that generation has ended. No sentinel, wrapper, Markdown fence, resume token or alternate wire syntax.
- Command admission requires a CONFIRMED observation, known intended source identity, designated assistant-message scope and FULLY_CAPTURED text snapshot. NOT_CONFIRMED or AMBIGUOUS observation, unknown/wrong source, user/mixed/unknown scope, or missing/clipped/truncated/ambiguous capture produces no action.
- Malformed, attached, ordinary, non-terminal or ambiguous command-like text produces no action.
- Shouter-ImDeactivating returns exactly Wake up and read, with no inferred shutdown or lifecycle behavior.
- Shouter-NotifyOwner enters pause and suppresses subsequent command actions until explicit one-shot Owner clearance.
- Shouter-NotifyButContinue requests notification but neither enters nor clears pause.
- Notification request, transport acceptance, actual delivery, composer insertion, submission and verified delivery are distinct states. A local request is not proof of delivery.
- Automatic message submission remains disabled and is not implied by insertion or scrolling behavior.
- No response/identity ledger, event/command ID deduplication, SQLite reservation, schema migration, tombstone, ledger reconciliation, 10,000-entry retention, 256-active-request ceiling or equivalent capacity subsystem is part of T-002.

### Reconciliation status

AI B's architectural disposition is **ACCEPT WITH REQUIRED CHANGES**. This addendum incorporates the requested per-vector map, revised boundary, durable-pause transfer and retained correctness obligations. The Task Record is reconciled at the specification level subject to AI B's verification of this incorporated amendment. This is not acceptance of PR #7 or the Shouter product. PR #7 remains NOT ACCEPTED pending independent review of the revised traceability and implementation evidence.


## Controlling Owner correction — observed-message contract (2026-12-17)

This addendum is the current controlling T-002 contract for this traceability file. It implements the Owner's explicit correction and aligns this record with AI B's accepted PR #10 platform-neutral implementation at `df074c0b7aebf93f681bb416ac33ba7f92f89425`. It supersedes conflicting completion/finality wording in the earlier T-002 reconciliation addendum and any earlier review description. Those earlier passages remain unchanged as historical records; they are not current requirements.

### Current five-field observation contract

Every producer observation supplied to the shared ingress carries these five independently inspectable fields:

1. **Source identity:** identifies the intended supported ChatGPT surface/source. Unknown or wrong source fails closed.
2. **Designated assistant-message text snapshot:** the text snapshot for one designated assistant-authored message, not an aggregate of user and assistant text or multiple messages.
3. **Observation disposition:** must be `CONFIRMED`; `NOT_CONFIRMED` or `AMBIGUOUS` fails closed.
4. **Designated assistant-message scope:** must establish that the snapshot belongs to one designated assistant-authored message. User, mixed, unknown, missing or ambiguous scope fails closed.
5. **Text-capture disposition:** must be `FULLY_CAPTURED` for the available text of that designated message in the current snapshot. Missing, clipped, truncated, unavailable or ambiguous capture fails closed.

Ingress accepts a command only when all five conditions are satisfied. `FULLY_CAPTURED` means that all text from the designated assistant message available in that current snapshot was captured. It does not mean, infer or prove that the assistant response or model generation has completed.

### Command grammar and terminal position

The parser evaluates the exact existing literal command grammar within the designated assistant-message text snapshot. A command must occupy the required terminal position within that observed text, subject to the existing literal separator and whitespace rules. Terminal position is a property of the observed message text; it is not evidence that generation has ended.

The exact command/action contract remains unchanged:

- `Shouter-NotifyButContinue`: notify the Owner, then continue.
- `Shouter-NotifyOwner`: notify the Owner and pause until explicit Owner clearance.
- `Shouter-ImDeactivating`: insert the exact payload `Wake up and read`; do not infer shutdown or pause.

Malformed, ordinary, attached, non-terminal or ambiguous command-like text remains a no-op. No alternate spelling, wrapper, sentinel, Stop-button heuristic, quiet-period timer, response-finished event or inferred generation-finality rule is introduced.

### Downstream producer qualification

- **TC-005 / Chrome:** establish the intended ChatGPT Web source, isolate one designated assistant-authored message, and demonstrate complete capture of that message's available text. Aggregating multiple assistant nodes, mixing user/assistant content, or relying on clipped/truncated DOM text is not acceptable. A browser response-finished event or proof of generation completion is not required.
- **TC-006 / Android:** establish the intended ChatGPT Android source, isolate one designated assistant-authored message, and demonstrate complete capture of that message's available text. A bounded accessibility-tree scan that cannot identify the message boundary or establish full capture must remain ambiguous and produce no action. A response-finished event or proof of generation completion is not required.
- Both producers must preserve the exact command grammar and terminal-position semantics and pass the fail-closed cases above. Platform instrumentation, real Chrome/Android producer behavior and device validation remain unverified until separately executed and reviewed.

### Verification boundary

AI B's PR #10 acceptance is limited to the platform-neutral ingress/parser/tests and the five-field observation contract. It does not establish that either live platform producer supplies valid evidence. Android instrumentation, physical-device behavior, process-death durability, notification delivery, composer insertion, Auto Follow and end-to-end product behavior remain unverified or outstanding. No downstream task is promoted or started by this documentation correction.

### Explicit supersession map

The following earlier statements are retained as historical text only and must not be used as current acceptance criteria:

- The earlier claim that both response completion and terminal finality must be independently `CONFIRMED`.
- The earlier four-field contract described as source, response text, completion disposition and terminal-finality disposition.
- The earlier T01/T02/T09 descriptions assigning response-completion or terminal-finality proof to TC-005/TC-006.
- Any requirement to detect a response-finished event, wait for a quiet period, infer generation completion, or prove whole-response finality before recognizing a command.

The current requirements are exclusively the five-field observed-message contract and command semantics in this controlling amendment. All earlier records remain preserved for audit.
