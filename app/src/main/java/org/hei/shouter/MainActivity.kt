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

/** Synthetic parser harness. Fixture tokens are not product command syntax. */
class MainActivity : Activity() {
    private val parser = ShouterCommandParser(listOf(
        CommandDefinition("[[TEST_REACTIVATE]]", ShouterAction.REACTIVATE),
        CommandDefinition("[[TEST_OWNER_ATTENTION]]", ShouterAction.NOTIFY_OWNER_PAUSE),
        CommandDefinition("[[TEST_NOTIFY_BUT_CONTINUE]]", ShouterAction.NOTIFY_OWNER_CONTINUE)
    ))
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
        root.addView(testButton("Test reactivation command", "A completed response [[TEST_REACTIVATE]]"))
        root.addView(testButton("Test Owner attention command", "I need input [[TEST_OWNER_ATTENTION]]"))
        root.addView(testButton("Test Notify but continue command", "I am stuck [[TEST_NOTIFY_BUT_CONTINUE]]"))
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
                        output.text = "Recognized: ${parsed.commandToken}\nResponse: ${parsed.responseText}"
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
