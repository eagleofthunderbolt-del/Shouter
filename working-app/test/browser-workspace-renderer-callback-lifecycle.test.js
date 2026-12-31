import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/BrowserWorkspaceActivity.kt", import.meta.url),
  "utf8"
);

test("profile reconciliation cancels delayed renderer callbacks before disposing a removed panel", () => {
  const start = source.indexOf("panels.keys.toList().filterNot { it in currentIds }.forEach { id ->");
  assert.ok(start >= 0, "onResume must reconcile profiles removed while the manager was foregrounded");

  const end = source.indexOf("        refreshGlobalQueueTargets()", start);
  assert.ok(end > start, "profile reconciliation block must remain present");
  const reconciliation = source.slice(start, end);
  const removePanel = reconciliation.indexOf("panels.remove(id)?.let { panel ->");
  const cancelCallbacks = reconciliation.indexOf("cancelRendererCallbacks(panel)", removePanel);
  const stopMonitor = reconciliation.indexOf("panel.monitor?.stop()", removePanel);

  assert.ok(removePanel >= 0, "removed profile panel must be disposed");
  assert.ok(cancelCallbacks > removePanel,
    "renderer callbacks must be cancelled for the removed panel");
  assert.ok(stopMonitor > cancelCallbacks,
    "callback cancellation must happen before the rest of panel disposal");
});

test("renderer callback cancellation remains wired to explicit collapse and Activity destruction", () => {
  const collapseStart = source.indexOf("private fun collapsePanel(");
  const collapseEnd = source.indexOf("\n    /**", collapseStart);
  assert.ok(collapseStart >= 0 && collapseEnd > collapseStart);
  assert.match(source.slice(collapseStart, collapseEnd), /cancelRendererCallbacks\(panel\)/);

  const destroyStart = source.indexOf("override fun onDestroy()");
  const destroyEnd = source.indexOf("\n    private fun resolveTheme()", destroyStart);
  assert.ok(destroyStart >= 0 && destroyEnd > destroyStart);
  assert.match(source.slice(destroyStart, destroyEnd), /cancelRendererCallbacks\(panel\)/);
});
