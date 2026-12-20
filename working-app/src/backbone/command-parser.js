const UUID_V4 = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

const COMMANDS = new Set([
  "ImDeactivating",
  "NotifyButContinue",
  "NotifyOwner",
]);

export function parseCommandLine(line) {
  const match = line.trim().match(
    /^\/\/Shouter-(ImDeactivating|NotifyButContinue|NotifyOwner)\s+id=([0-9a-f-]+)(?:\s+\((.*)\))?$/
  );

  if (!match) return null;

  const [, type, id, message] = match;
  if (!COMMANDS.has(type) || !UUID_V4.test(id)) return null;

  if (type !== "ImDeactivating" && message === undefined) return null;
  if (type === "ImDeactivating" && message !== undefined) return null;

  return {
    type,
    id: id.toLowerCase(),
    message: message ?? null,
  };
}

export function parseCommands(text) {
  return text
    .split(/\r?\n/)
    .map(parseCommandLine)
    .filter(Boolean);
}
