package org.hei.shouter

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.hei.shouter.core.ShouterCommandIngress
import org.hei.shouter.core.ShouterExecutionResult
import org.hei.shouter.core.ShouterIngressResult
import org.hei.shouter.core.ShouterObservationDisposition
import org.hei.shouter.core.ShouterObservationSource
import org.hei.shouter.core.TerminalCommandObservation
import org.hei.shouter.platform.OwnerNotificationDelivery
import org.hei.shouter.platform.OwnerNotificationDeliveryResult
import org.hei.shouter.platform.SharedPreferencesOwnerPauseStore

/** Local integration exerciser. Platform response observers are not connected. */
class MainActivity : Activity() {
    private lateinit var pauseStore: SharedPreferencesOwnerPauseStore
    private lateinit var ingress: ShouterCommandIngress
    private lateinit var notificationDelivery: OwnerNotificationDelivery
    private lateinit var status: TextView
    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pauseStore = SharedPreferencesOwnerPauseStore(this)
        ingress = ShouterCommandIngress(pauseStore)
        notificationDelivery = OwnerNotificationDelivery(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 32, 24, 24)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(TextView(this).apply {
            text = "Shouter · local integration exerciser"
            textSize = 23f
        })
        root.addView(TextView(this).apply {
            text = "Platform response observers are not connected. Notification delivery is active when Android permission allows it."
            textSize = 14f
            setPadding(0, 8, 0, 16)
        })
        status = TextView(this).apply {
            textSize = 18f
            setPadding(0, 16, 0, 16)
        }
        output = TextView(this).apply {
            textSize = 16f
            setPadding(0, 8, 0, 16)
        }
        root.addView(status)
        root.addView(output)
        root.addView(commandButton("Exercise Shouter-ImDeactivating", "Shouter-ImDeactivating"))
        root.addView(commandButton("Exercise Shouter-NotifyOwner", "Shouter-NotifyOwner"))
        root.addView(commandButton("Exercise Shouter-NotifyButContinue", "Shouter-NotifyButContinue"))
        root.addView(Button(this).apply {
            text = "Grant explicit Owner clearance"
            setOnClickListener {
                val granted = pauseStore.grantExplicitOwnerClearance()
                output.text = if (granted) {
                    "One-shot clearance recorded. It will be consumed by the next confirmed command."
                } else {
                    "No active Owner pause to clear."
                }
                refreshState()
            }
        })
        root.addView(Button(this).apply {
            text = "Test Owner notification"
            setOnClickListener { output.text = describeDelivery(notificationDelivery.deliver()) }
        })
        setContentView(root)
        refreshState()
    }

    private fun commandButton(label: String, command: String): Button =
        Button(this).apply {
            text = label
            setOnClickListener {
                val result = ingress.accept(
                    TerminalCommandObservation(
                        source = ShouterObservationSource.TEST,
                        responseText = command,
                        responseCompletion = ShouterObservationDisposition.CONFIRMED,
                        terminalFinality = ShouterObservationDisposition.CONFIRMED
                    )
                )
                output.text = when (result) {
                    is ShouterIngressResult.Processed -> when (val action = result.result) {
                        is ShouterExecutionResult.ReactivationRequested ->
                            "Local result: " + action.responseText
                        is ShouterExecutionResult.OwnerNotificationRequested -> {
                            val delivery = notificationDelivery.deliver()
                            "Owner notification requested. Pause=" +
                                action.pauseSubsequentCommands + ". " + describeDelivery(delivery)
                        }
                        is ShouterExecutionResult.CommandSuppressedWhilePaused ->
                            "Command suppressed while Owner pause is active: " + action.action
                        ShouterExecutionResult.NoCommand -> "No command."
                    }
                    is ShouterIngressResult.NoCommand -> "No command."
                    is ShouterIngressResult.NotConfirmed -> "Command not confirmed."
                    is ShouterIngressResult.Ambiguous -> "Command observation ambiguous."
                }
                refreshState()
            }
        }

    private fun describeDelivery(result: OwnerNotificationDeliveryResult): String =
        when (result) {
            OwnerNotificationDeliveryResult.SubmittedToSystem -> "Notification submitted to Android. Display and receipt depend on system settings."
            OwnerNotificationDeliveryResult.PermissionNotGranted ->
                "Not delivered: Android notification permission is not granted. Enable it in system settings."
            OwnerNotificationDeliveryResult.NotificationsDisabled ->
                "Not delivered: notifications are disabled for Shouter in Android settings."
            is OwnerNotificationDeliveryResult.Failed ->
                "Notification delivery failed: " + result.reason
        }

    private fun refreshState() {
        status.text = if (ingress.isPausedForOwner) {
            "OWNER PAUSE ACTIVE · persisted"
        } else {
            "OWNER PAUSE INACTIVE"
        }
    }
}
