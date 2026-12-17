const status = document.getElementById("status");
const start = document.getElementById("start");
const stop = document.getElementById("stop");

async function sendToActiveTab(message) {
  const [tab] = await chrome.tabs.query({ active: true, currentWindow: true });
  if (!tab?.id || !tab.url?.startsWith("https://chatgpt.com/")) {
    status.textContent = "Open chatgpt.com in the active tab first.";
    return null;
  }
  try {
    return await chrome.tabs.sendMessage(tab.id, message);
  } catch (_error) {
    status.textContent = "Reload the ChatGPT tab, then reopen Shouter.";
    return null;
  }
}

async function refresh() {
  const result = await sendToActiveTab({ type: "SHOUTER_GET_STATE" });
  if (result) status.textContent = result.enabled
    ? "Observer enabled. Waiting for visible assistant updates."
    : "Observer stopped.";
}

start.addEventListener("click", async () => {
  const result = await sendToActiveTab({ type: "SHOUTER_SET_ENABLED", enabled: true });
  if (result) status.textContent = "Observer enabled. Per-message scope and capture are not yet qualified.";
});

stop.addEventListener("click", async () => {
  const result = await sendToActiveTab({ type: "SHOUTER_SET_ENABLED", enabled: false });
  if (result) status.textContent = "Observer stopped.";
});

refresh();
