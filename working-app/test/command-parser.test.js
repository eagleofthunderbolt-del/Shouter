import test from "node:test";
import assert from "node:assert/strict";
import { parseCommandLine, parseCommands } from "../src/backbone/command-parser.js";

const id = "550e8400-e29b-41d4-a716-446655440000";

test("parses all three command types", () => {
  assert.deepEqual(parseCommandLine(`//Shouter-ImDeactivating id=${id}`), {
    type: "ImDeactivating", id, message: null,
  });
  assert.deepEqual(parseCommandLine(`//Shouter-NotifyButContinue id=${id} (Continue)`), {
    type: "NotifyButContinue", id, message: "Continue",
  });
  assert.deepEqual(parseCommandLine(`//Shouter-NotifyOwner id=${id} (Stop)`), {
    type: "NotifyOwner", id, message: "Stop",
  });
});

test("rejects invalid UUIDs and malformed commands", () => {
  assert.equal(parseCommandLine("//Shouter-ImDeactivating id=not-a-uuid"), null);
  assert.equal(parseCommandLine(`//Shouter-NotifyOwner id=${id}`), null);
  assert.equal(parseCommandLine(`//Shouter-ImDeactivating id=${id} (extra)`), null);
});

test("parses command lines from a larger text block", () => {
  const result = parseCommands(`ordinary text\n//Shouter-ImDeactivating id=${id}\nmore text`);
  assert.equal(result.length, 1);
  assert.equal(result[0].id, id);
});
