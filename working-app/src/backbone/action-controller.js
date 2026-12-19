export class ActionController {
  constructor({ notifyOwner, sendActivationMessage, turnOff }) {
    this.notifyOwner = notifyOwner;
    this.sendActivationMessage = sendActivationMessage;
    this.turnOff = turnOff;
  }

  async execute(command) {
    switch (command.type) {
      case "ImDeactivating":
        await this.sendActivationMessage();
        return;

      case "NotifyButContinue":
        await this.notifyOwner(command.message);
        await this.sendActivationMessage();
        return;

      case "NotifyOwner":
        await this.notifyOwner(command.message);
        await this.turnOff();
        return;

      default:
        throw new Error(`Unsupported Shouter command: ${command.type}`);
    }
  }
}
