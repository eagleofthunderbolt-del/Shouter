package org.hei.shouter

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.hei.shouter.core.CommandDefinition
import org.hei.shouter.core.CommandParseResult
import org.hei.shouter.core.ShouterAction
import org.hei.shouter.core.ShouterCommandParser

/** Synthetic parser harness. It does not observe or control ChatGPT. */
class MainActivity : Activity() {
    private val parser = ShouterCommandParser(
        listOf(
            CommandDefinition("Shouter-ImDeactivating", ShouterAction.INSERT_ACTIVATION_TEXT),
            CommandDefinition("Shouter-NotifyOwner", ShouterAction.NOTIFY_OWNER),
            CommandDefinition("Shouter-NotifyButContinue", ShouterAction.NOTIFY_BUT_CONTINUE)
        )
    )
    private lateinit var status: TextView
    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            text = "Shouter · command parser test"
            textSize = 24f
        })
        status = TextView(this).apply {
            text = "READY · synthetic fixtures only"
            textSize = 18f
            setPadding(0, 24, 0, 24)
        }
        output = TextView(this).apply {
            text = "No command parsed."
            textSize = 18f
            setPadding(0, 16, 0, 24)
        }
        root.addView(status)
        root.addView(output)
        root.addView(testButton("Test activation command", "A response with a command:\\n> //Shouter-ImDeactivating"))
        root.addView(testButton("Test NotifyOwner command", "> //Shouter-NotifyOwner (I need input)"))
        root.addView(testButton("Test NotifyButContinue command", "> //Shouter-NotifyButContinue (Repeated output detected)"))
        root.addView(testButton("Test ordinary response", "This is an ordinary response with no command"))
        setContentView(root)
    }

    private fun testButton(label: String, response: String): Button =
        Button(this).apply {
            text = label
            setOnClickListener {
                when (val parsed = parser.parse(response)) {
                    is CommandParseResult.Recognized -> {
                        status.text = "PASS · ${parsed.action}"
                        output.text = buildString {
                            append("Recognized: ${parsed.commandToken}")
                            parsed.payload?.let { append("\\nNotification: ").append(it) }
                            append("\\nOther text: ").append(parsed.responseText)
                        }
                    }
                    CommandParseResult.NoCommand -> {
                        status.text = "PASS · no command"
                        output.text = "No action requested."
                    }
                    is CommandParseResult.Rejected -> {
                        status.text = "REJECTED"
                        output.text = parsed.reason
                    }
                }
            }
        }
}
