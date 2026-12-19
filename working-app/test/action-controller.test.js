import test from "node:test";
import assert from "node:assert/strict";
import { ActionController } from "../src/backbone/action-controller.js";

function makeController(log) {
  return new ActionController({
    notifyOwner: async message => log.push(`notify:${message}`),
    sendActivationMessage: async () => log.push("send:Wake up and read"),
    turnOff: async () => log.push("off"),
  });
}

test("ImDeactivating sends the activation message", async () => {
  const log = [];
  await makeController(log).execute({ type: "ImDeactivating" });
  assert.deepEqual(log, ["send:Wake up and read"]);
});

test("NotifyButContinue notifies and sends activation message", async () => {
  const log = [];
  await makeController(log).execute({ type: "NotifyButContinue", message: "Continue" });
  assert.deepEqual(log, ["notify:Continue", "send:Wake up and read"]);
});

test("NotifyOwner notifies and turns Shouter off", async () => {
  const log = [];
  await makeController(log).execute({ type: "NotifyOwner", message: "Stop" });
  assert.deepEqual(log, ["notify:Stop", "off"]);
});
