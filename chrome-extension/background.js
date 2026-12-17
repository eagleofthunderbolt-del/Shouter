let lastObservationAt = 0;
let lastObservedLength = 0;

chrome.runtime.onMessage.addListener((message, _sender, sendResponse) => {
  if (message?.type !== "SHOUTER_WEB_OBSERVATION") return false;

  // This is a legacy, candidate-only payload. It discards response text and
  // retains diagnostic metadata only. The completion/finality properties are
  // obsolete and are not part of the amended command-recognition contract.
  lastObservationAt = Date.now();
  lastObservedLength = Math.min(String(message.text || "").length, 20000);
  chrome.action.setBadgeText({ text: "?" });
  chrome.action.setBadgeBackgroundColor({ color: "#8a6d3b" });
  sendResponse({
    observed: true,
    responseCompletion: "AMBIGUOUS",
    terminalFinality: "AMBIGUOUS",
    capturedCharacters: lastObservedLength,
    observedAt: lastObservationAt
  });
  return true;
});

chrome.runtime.onInstalled.addListener(() => {
  chrome.action.setBadgeText({ text: "" });
});
