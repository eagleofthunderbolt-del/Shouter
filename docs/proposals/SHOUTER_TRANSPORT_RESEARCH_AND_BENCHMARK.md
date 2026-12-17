# Shouter Transport Research and Benchmark

## 9. Research update — Android transport, reliability and benchmark (2026-12-17)

**Status remains suggestion only.** This section records technical findings and a proposed research/validation method. It does not adopt a design, change Shouter's command contract, create an implementation task, or authorize code.

### 9.1 The transport boundary: delivery is not execution

Android Intents are a mechanism for requesting an action from another app component. An implicit Intent is resolved only when a target app has declared a matching intent filter; an explicit Intent names a particular component. This does not create a universal command API for arbitrary apps. A target app must expose a compatible entry point and choose to handle the request. Android also warns that intent filters are not a security boundary and recommends careful use of exported components and explicit component targeting. Sources: [Android Intents and intent filters](https://developer.android.com/guide/components/intents-filters).

A NotificationListenerService can observe notifications posted or removed by apps, subject to notification-listener access and system connection state. A notification action may expose a PendingIntent and optional RemoteInput, but RemoteInput can be absent. Therefore Shouter may be able to observe an app notification without having a supported way to reply to it or submit a prompt. The target app's actual notification schema must be inspected on-device; support must not be assumed. Sources: [NotificationListenerService API](https://developer.android.com/reference/android/service/notification/NotificationListenerService), [Notification.Action API](https://developer.android.com/reference/android/app/Notification.Action.html), [Notification direct reply guide](https://developer.android.com/develop/ui/views/notifications/build-notification#reply-action).

If a target app exposes no supported Intent/notification action for the required operation, Accessibility-driven UI interaction is a different and weaker transport class: it can dispatch gestures and invoke accessibility actions, but success at dispatching a gesture does not prove that the target accepted the text, submitted it, or processed it. It must be validated against each target app's live UI and failure states. Source: [AccessibilityService API](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService).

**Required evidence ladder (do not collapse these into one “sent” flag):**
1. **Event observed:** Shouter detected a source-app event or an elapsed-time checkpoint.
2. **Command persisted:** the command and its identity were committed to local durable state.
3. **Dispatch attempted:** Shouter invoked the chosen transport.
4. **Target surface reached:** the intended app/screen was actually foregrounded or its declared component was invoked.
5. **Input accepted/submitted:** evidence shows the target app accepted the intended command, not merely that a tap was dispatched.
6. **Target response observed:** a new response attributable to that command was observed.
7. **Task outcome verified:** a separate task-specific check establishes completion. This is outside the minimum relay responsibility.

A lower rung must never be reported as a higher rung. In particular, an Intent launch, notification action invocation, successful gesture dispatch, or lack of a visible error is not proof of AI response or task completion.

### 9.2 Minimal durable command record (research candidate, not an adopted schema)

If a later experiment needs persistent state, test the smallest possible journal rather than a general task graph. Candidate fields:
- stable `command_id` and `correlation_id`;
- target package/application identifier and a narrowly enumerated command type;
- creation time, expiry time, and attempt counter;
- current transport state and last transition timestamp;
- evidence reference for each transition (for example, notification key, UI observation category, or result code), avoiding storage of full private chat text unless strictly required;
- terminal reason: acknowledged, expired, cancelled, or unresolved.

Candidate transport states: `CREATED → QUEUED → DISPATCH_ATTEMPTED → ACKNOWLEDGED`, with side exits to `EXPIRED`, `CANCELLED`, or `UNKNOWN`. Keep **transport acknowledgement** distinct from **target submission acknowledgement** and **response observed**. State transitions should be appendable/auditable; a retry must reuse the same logical command identity.

This is deliberately not a task manager: no task decomposition, ownership negotiation, dependency graph, AI role assignment, arbitration, or project-level progress database is needed to relay one fixed activation command or checkpoint notification.

### 9.3 Delivery semantics, retries and duplicate safety

- **Exactly-once execution cannot be promised by Shouter alone.** A sender can persist a command and retry, but if the target performs the side effect and the acknowledgement is lost, the sender cannot know whether retrying will duplicate the action.
- A stable command ID helps identify retries, but it prevents duplicate effects only if the receiver recognizes that ID and enforces deduplication. Third-party AI apps generally do not expose such a receiver contract to Shouter; this remains an on-device capability question, not an established fact about every app.
- A realistic transport objective, if later validated, is **at-least-once dispatch attempts with explicit uncertainty**, not exactly-once AI execution. For an ambiguous UI submission, do not blindly resend a non-idempotent prompt. Mark it `UNKNOWN`, observe the target for evidence, and require a controlled recovery decision.
- Retries should be bounded, use backoff for transient transport/scheduler failures, stop after expiry, and distinguish transient failure from permanent denial (permission revoked, target app unavailable, unsupported action).
- Duplicate suppression belongs at both ends where possible: Shouter should deduplicate repeated source events; a cooperating receiver should deduplicate command IDs. Without receiver cooperation, Shouter can reduce duplicate attempts but cannot prove duplicate-free execution.
- A local durable outbox/journal can preserve the intent to dispatch across process death. WorkManager stores scheduled work persistently, supports unique work and configurable retry/backoff, and reschedules work across device reboot. It is designed for persistent deferrable work, not precise real-time alarms. Source: [Android WorkManager persistent work](https://developer.android.com/develop/background-work/background-tasks/persistent).

### 9.4 Android timing and lifecycle constraints

- On Android 12+, an inexact alarm set with common APIs is invoked no earlier than its trigger time and ordinarily within one hour, unless battery-saving restrictions such as Doze or Battery Saver delay it further. Time-window alarms targeting Android 12+ can be delayed by at least 10 minutes. Exact alarms require the appropriate Alarms & reminders permission for apps targeting Android 12+. This is incompatible with a promise of precise checkpoint timing on all devices. Source: [Android alarm scheduling](https://developer.android.com/develop/background-work/services/alarms).
- WorkManager is appropriate for persistent, deferrable follow-up work; its stored work and retry policy improve recoverability but do not turn it into a real-time scheduler. Source: [Android WorkManager](https://developer.android.com/develop/background-work/background-tasks/persistent).
- Apps targeting Android 12+ generally cannot start a foreground service while already in the background except for documented exemptions. A design that assumes Shouter can always wake itself, launch a service, and immediately operate another app is therefore unsafe. Source: [Android background foreground-service restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start).
- Notification access is user-granted and can be disconnected; callbacks and notification content/actions are not an unconditional always-on control channel. Notification permissions also affect whether Shouter itself can surface user-facing alerts on Android 13+. Sources: [NotificationListenerService API](https://developer.android.com/reference/android/service/notification/NotificationListenerService), [Android notification permission](https://developer.android.com/develop/ui/compose/notifications/notification-permission).
- App process death, force-stop, device reboot, Doze, vendor battery management, notification access revocation, app updates, and target UI changes must be treated as separate failure conditions. “App is not currently responding” is not equivalent to “AI generation completed.”

### 9.5 Candidate minimum transport contract

If the Owner later authorizes a narrow experiment, the contract worth testing is:
- Shouter observes a supported source event or reaches a checkpoint using an external monotonic/wall-clock source.
- It persists one small event/command record before attempting dispatch.
- It dispatches only through a verified target capability: a documented target Intent/action, a usable notification action, or explicitly authorized Accessibility interaction.
- It records the highest evidence rung actually achieved.
- It uses bounded retries only where replay is safe; ambiguous prompt submission becomes `UNKNOWN`, not an automatic resend.
- It notifies the user when action is required, the target cannot be reached, or the result remains unresolved.
- It expires stale commands and never replays old activation prompts merely because the device rebooted.
- It stores minimal metadata and redacts prompt/response content from diagnostics by default.

This is a candidate research contract, not an approved Shouter command contract.

### 9.6 Small benchmark protocol (proposal only)

**Question:** Can a narrow relay reliably detect a relevant event, notify the user or attempt one predefined activation action, and report uncertainty honestly, without storing or managing the AIs' task plans?

**Test layers:**
A. Event observation (notification posted/removed or app inactivity signal).
B. Durable scheduling and recovery (process death, reboot, delayed worker/alarm).
C. Target dispatch (open intended app/screen or invoke a supported action).
D. Submission evidence (verify that the exact test prompt entered and was submitted).
E. Response observation (detect a new target response without mistaking an old response or an intermediate “stop generating” control for completion).

**Conditions to test separately:**
1. Both apps foreground and device awake.
2. Source app foreground, target app background.
3. Screen off / Doze or battery-saving conditions.
4. Target app process absent, unavailable, or force-stopped.
5. Source notification has no reply/action capability.
6. Target is actively generating when the checkpoint arrives.
7. Notification access or Accessibility permission is revoked.
8. Process death or device reboot occurs between persistence and dispatch.
9. Dispatch acknowledgement is lost or delayed, creating an ambiguous outcome.
10. Duplicate source events and out-of-order status observations.

**Pilot size:** 20 repetitions per principal normal-path condition, plus 10 repetitions for each fault-injection condition. This is an exploratory engineering pilot, not enough to certify high reliability. Repeat the main path at least 100 times before making a strong reliability claim. Use synthetic prompts and test accounts; do not score or retain private conversation content.

**Measurements:**
- event-detection precision and recall;
- time from event to observation, persistence, dispatch attempt, target submission evidence, and response observation (P50/P95);
- missed, late, duplicated, stale, and out-of-order events;
- duplicate prompt submissions;
- recovery rate after process death/reboot;
- false “completed” reports (must be zero in the test set);
- unresolved/UNKNOWN rate;
- user-intervention rate;
- battery impact and foreground-service/permission failures;
- amount of private content stored (target: none by default).

**Provisional acceptance gates for the experiment, not product requirements:**
- zero false claims of target submission or completion;
- every dispatch attempt has a durable record and stable command ID;
- duplicate event replay does not create duplicate dispatch attempts inside Shouter;
- ambiguous target submission is marked UNKNOWN and is not automatically resent;
- stale commands expire rather than replay after recovery;
- the report separates event detection, dispatch, target submission and response observation;
- timing claims use measured distributions and never treat model estimates as clocks.

**Comparison arms:** (1) manual/user-triggered baseline, (2) notification/event relay only, and (3) relay plus target-app automation where a supported action or Accessibility path exists. Compare reliability and user intervention separately; do not let an automation arm claim success based only on a successful tap or app launch.

### 9.7 Research conclusion

The technically defensible Shouter boundary remains narrow: **detect, persist, attempt a verified notification/trigger, report what is known, and notify the user when the path is blocked or uncertain.** Reliable task coordination, AI-to-AI command execution, and proof of task completion require cooperation or stronger observable evidence from the target applications. A general task-state manager is not justified by this transport research.

**Disposition unchanged:** suggestion only; not adopted; not an approved requirement; no implementation, testing, scope expansion, command-contract change, task promotion, or authorization. Existing HEI governance is unchanged.
