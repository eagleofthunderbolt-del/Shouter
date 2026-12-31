import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";

const source = readFileSync(
  new URL("../android/app/src/main/java/com/shouter/app/BrowserAutomationEngine.kt", import.meta.url),
  "utf8"
);
const startMarker = "const commandLinesBeyondVisiblePrefix = (fullText, visiblePrefix) => {";
const endMarker = "\n          const commandLines = commandLinesBeyondVisiblePrefix";
const start = source.indexOf(startMarker);
const end = source.indexOf(endMarker, start);
assert.ok(start >= 0 && end > start,
  "production command scanner must remain extractable for equivalence tests");
const declaration = source.slice(start, end).trim().replace(/;$/, "");
const scan = new Function(declaration + "; return commandLinesBeyondVisiblePrefix;")();

const referenceScan = (fullText, limit) => {
  const bodyText = fullText.slice(0, limit);
  const bodyLineSet = new Set(bodyText.split(/\r?\n/));
  return fullText.split(/\r?\n/)
    .filter(line => /\/\/Shouter-/i.test(line) && !bodyLineSet.has(line));
};

test("production scanner retains full-body command coverage without splitting the full body", () => {
  assert.match(source,
    /commandLinesBeyondVisiblePrefix\(fullBodyText, bodyText\)/,
    "the full loaded body must still be scanned beyond the visible-text cap");
  assert.doesNotMatch(source,
    /fullBodyText\.split\(/,
    "the recurring full-body split allocation must stay removed");
});

test("production scanner is equivalent across line endings, duplicates, and prefix boundaries", () => {
  const fixtures = [
    ["", 0],
    ["//Shouter-X", 0],
    ["//Shouter-X", 11],
    ["head\n//Shouter-X\n", 5],
    ["head\n//Shouter-X\n", 100],
    ["head\r\n//Shouter-X\r\n", 5],
    ["head\r\n//Shouter-X\r\n", 100],
    ["head\r//Shouter-X\r", 5],
    ["head\r//Shouter-X\r", 100],
    ["//Shouter-X\r", 5],
    ["//Shouter-X\r", 100],
    ["same\nsame\n//Shouter-X\n//Shouter-X\n", 0],
    ["//Shouter-X //Shouter-Y\n", 0],
    ["prefix ".repeat(10) + "//Shouter-X\n", 20],
    ["prefix ".repeat(10) + "//Shouter-X\n", 75],
    ["x".repeat(15990) + "\n//Shouter-X\n", 16000],
    ["x".repeat(15990) + "\n//Shouter-X\n", 15991],
    ["x".repeat(15999) + "//Shouter-X\n", 16000],
    ["x".repeat(15998) + "//Shouter-X\n", 16000],
    ["x".repeat(15999) + "\r\n//Shouter-X\r\n", 16000],
    ["x".repeat(15998) + "\r\n//Shouter-X\r\n", 16000],
    ["//Shouter-X\n" + "x".repeat(15990) + "\n//Shouter-Y\n", 16000],
    ["😀漢字\n//shouter-x\n", 4],
    ["abc//Shouter-X\nabc//Shouter-X\n", 13],
    ["\r\n//Shouter-A\r//Shouter-B\r\n", 20]
  ];

  for (const [fullText, limit] of fixtures) {
    assert.deepEqual(
      scan(fullText, fullText.slice(0, limit)),
      referenceScan(fullText, limit),
      "mismatch for fixture with visible-text limit " + limit
    );
  }
});

test("production scanner matches the previous split/filter behavior across 50,000 deterministic fixtures", () => {
  let seed = 0x5EED1234;
  const random = () => {
    seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
    return seed / 4294967296;
  };
  const fragments = [
    "ordinary text",
    "//Shouter-IMDeactivating id=123e4567-e89b-42d3-a456-426614174000",
    "//shouter-notify",
    "some //Shouter-Marker mid-line",
    "😀漢字",
    "",
    "CR\rinside"
  ];
  const endings = ["\n", "\r\n", "\r", ""];

  for (let index = 0; index < 50000; index++) {
    const count = Math.floor(random() * 25);
    let fullText = "";
    for (let line = 0; line < count; line++) {
      fullText += fragments[Math.floor(random() * fragments.length)] +
        endings[Math.floor(random() * endings.length)];
    }
    const limit = Math.floor(random() * (fullText.length + 5));
    assert.deepEqual(
      scan(fullText, fullText.slice(0, limit)),
      referenceScan(fullText, limit),
      "randomized fixture " + index
    );
  }
});
