import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/ShouterAccessibilityService.kt", import.meta.url),
  "utf8"
);

test("AccessibilityService interruption cancels transient external work and records retained commands", () => {
  const match = source.match(/override fun onInterrupt\(\)\s*\{([\s\S]*?)\n    \}/);
  assert.ok(match, "AccessibilityService interruption handler must exist");
  const handler = match[1];

  assert.match(handler, /cancelAllExternalWork\(\)/);
  assert.match(handler, /SERVICE_RUNNING, false/);
  assert.match(handler, /deferred commands retained/);

  const eventStart = source.indexOf("override fun onAccessibilityEvent(event: AccessibilityEvent?)");
  const eventEnd = source.indexOf("\n    private fun", eventStart);
  assert.ok(eventStart >= 0 && eventEnd > eventStart, "accessibility event handler must exist");
  const eventHandler = source.slice(eventStart, eventEnd);
  assert.match(eventHandler, /putBoolean\(ShouterState\.SERVICE_RUNNING, true\)/);
});

test("interrupt cleanup cancels AutoFollow and delayed recovery callbacks without deleting queued commands", () => {
  const start = source.indexOf("private fun cancelAllExternalWork()");
  const end = source.indexOf("\n    }", start);
  assert.ok(start >= 0 && end > start, "shared external-work cancellation path must exist");
  const cleanup = source.slice(start, end);

  assert.match(cleanup, /autoFollow\.cancel\(\)/);
  assert.match(cleanup, /contextRecoveryCallbacks\.clear\(\)/);
  assert.doesNotMatch(cleanup, /pendingRecoveryCommands\.clear\(\)/);
  assert.doesNotMatch(cleanup, /handledIds\.clear\(\)/);
});
