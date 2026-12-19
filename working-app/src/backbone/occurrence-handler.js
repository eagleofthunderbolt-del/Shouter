export class OccurrenceHandler {
  constructor(actionController) {
    this.actionController = actionController;
    this.handledIds = new Set();
    this.pendingIds = new Set();
  }

  hasHandled(id) {
    return this.handledIds.has(id);
  }

  async handle(command) {
    if (this.handledIds.has(command.id) || this.pendingIds.has(command.id)) {
      return false;
    }

    this.pendingIds.add(command.id);
    try {
      await this.actionController.execute(command);
      this.handledIds.add(command.id);
      return true;
    } finally {
      this.pendingIds.delete(command.id);
    }
  }
}
