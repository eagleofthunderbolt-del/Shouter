import test from "node:test";
import assert from "node:assert/strict";
import { OccurrenceHandler } from "../src/backbone/occurrence-handler.js";

test("same ID is handled only once", async () => {
  let calls = 0;
  const handler = new OccurrenceHandler({ execute: async () => { calls++; } });
  const command = { type: "ImDeactivating", id: "same-id", message: null };

  assert.equal(await handler.handle(command), true);
  assert.equal(await handler.handle(command), false);
  assert.equal(calls, 1);
});

test("different IDs with identical command text are each handled", async () => {
  let calls = 0;
  const handler = new OccurrenceHandler({ execute: async () => { calls++; } });
  const first = { type: "NotifyOwner", id: "id-one", message: "Stop" };
  const second = { type: "NotifyOwner", id: "id-two", message: "Stop" };

  assert.equal(await handler.handle(first), true);
  assert.equal(await handler.handle(second), true);
  assert.equal(calls, 2);
});

test("simultaneous observations of one ID trigger one execution", async () => {
  let calls = 0;
  const handler = new OccurrenceHandler({
    execute: async () => {
      calls++;
      await new Promise(resolve => setTimeout(resolve, 5));
    },
  });
  const command = { type: "ImDeactivating", id: "one-id", message: null };

  const results = await Promise.all([handler.handle(command), handler.handle(command)]);
  assert.deepEqual(results, [true, false]);
  assert.equal(calls, 1);
});

test("failed action can be attempted again", async () => {
  let calls = 0;
  const handler = new OccurrenceHandler({
    execute: async () => {
      calls++;
      if (calls === 1) throw new Error("temporary failure");
    },
  });
  const command = { type: "ImDeactivating", id: "retry-id", message: null };

  await assert.rejects(handler.handle(command), /temporary failure/);
  assert.equal(await handler.handle(command), true);
  assert.equal(calls, 2);
});
