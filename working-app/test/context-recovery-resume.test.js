import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/ShouterAccessibilityService.kt", import.meta.url),
  "utf8"
);

test("pending recovery intent survives callback cancellation and is re-armed by window events", () => {
  assert.match(source, /private val pendingContextRecoveries = mutableSetOf<String>\(\)/);

  const cancelStart = source.indexOf("private fun cancelAllExternalWork()");
  const cancelEnd = source.indexOf("\n    }", cancelStart);
  const cancel = source.slice(cancelStart, cancelEnd);
  assert.match(cancel, /contextRecoveryCallbacks\.clear\(\)/);
  assert.doesNotMatch(cancel, /pendingContextRecoveries\.clear\(\)/);
  assert.doesNotMatch(cancel, /pendingRecoveryCommands\.clear\(\)/);

  const scheduleStart = source.indexOf("private fun scheduleContextRecovery(");
  const scheduleEnd = source.indexOf("private fun resumePendingContextRecovery", scheduleStart);
  const schedule = source.slice(scheduleStart, scheduleEnd);
  assert.match(schedule, /pendingContextRecoveries\.add\(key\)/);
  assert.match(schedule, /contextRecoveryCallbacks\[key\]\?\.isNotEmpty\(\)/);

  const inspectStart = source.indexOf("private fun inspectWindow(");
  const inspectEnd = source.indexOf("private fun queueCommandsUntilRecovery", inspectStart);
  const inspect = source.slice(inspectStart, inspectEnd);
  assert.ok((inspect.match(/resumePendingContextRecovery\(profile, window\.id\)/g) || []).length >= 2);
});

test("continuation and composer waits do not abandon held commands after a fixed retry count", () => {
  assert.doesNotMatch(source, /composerRetry\s*<\s*20/);
  assert.doesNotMatch(source, /retry\s*<\s*20/);
  assert.match(source, /pendingContextRecoveries\.remove\(recoveryKey\(profile\.packageName, windowId\)\)/);
  assert.match(source, /ContextRecoveryRetryPolicy\.delayMillis/);
});
