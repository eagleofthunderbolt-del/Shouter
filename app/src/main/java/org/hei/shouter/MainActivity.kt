package org.hei.shouter

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Phone-visible acceptance harness for the R1 core.
 *
 * The buttons inject a synthetic "response finished" event. They deliberately do
 * not pretend to detect a real finish marker in GPT Web or ChatGPT Android.
 */
class MainActivity : Activity() {
    private val repeater = ActivationRepeater()
    private lateinit var status: TextView
    private lateinit var output: TextView
    private val nextResponse = mutableMapOf(
        ParticipantApp.GPT_WEB to 1,
        ParticipantApp.CHATGPT_ANDROID to 1
    )
    private val lastResponseId = mutableMapOf<ParticipantApp, String>()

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

        val title = TextView(this).apply {
            text = "Shouter · R1 core test"
            textSize = 24f
        }
        status = TextView(this).apply {
            text = "READY · 0 activations"
            textSize = 18f
            setPadding(0, 24, 0, 24)
        }
        output = TextView(this).apply {
            text = "No activation emitted yet."
            textSize = 20f
            setPadding(0, 16, 0, 24)
        }

        root.addView(title)
        root.addView(status)
        root.addView(output)
        root.addView(testButton("Simulate GPT Web completion", ParticipantApp.GPT_WEB))
        root.addView(testButton("Simulate ChatGPT Android completion", ParticipantApp.CHATGPT_ANDROID))
        root.addView(Button(this).apply {
            text = "Replay last finish event (duplicate test)"
            setOnClickListener {
                val participant = lastResponseId.keys.lastOrNull()
                val responseId = participant?.let(lastResponseId::get)
                if (participant == null || responseId == null) {
                    output.text = "Run a participant test first."
                    status.text = "READY · no event to replay"
                    return@setOnClickListener
                }
                val duplicate = repeater.onResponseFinished(participant, responseId)
                if (duplicate == null) {
                    output.text = "PASS · Duplicate finish ignored."
                    status.text = "PASS · ${repeater.emittedCount()} activations total"
                } else {
                    output.text = "FAIL · Duplicate activation emitted."
                    status.text = "FAIL · duplicate protection broken"
                }
            }
        })
        root.addView(Button(this).apply {
            text = "Reset test"
            setOnClickListener {
                nextResponse[ParticipantApp.GPT_WEB] = 1
                nextResponse[ParticipantApp.CHATGPT_ANDROID] = 1
                lastResponseId.clear()
                recreate()
            }
        })

        setContentView(root)
    }

    private fun testButton(label: String, participant: ParticipantApp): Button =
        Button(this).apply {
            text = label
            setOnClickListener {
                val responseNumber = nextResponse.getValue(participant)
                val responseId = "$participant-response-$responseNumber"
                lastResponseId[participant] = responseId
                val activation = repeater.onResponseFinished(participant, responseId)
                if (activation == null) {
                    output.text = "Duplicate finish ignored."
                } else {
                    output.text = "${activation.participant}:\n${activation.text}"
                    nextResponse[participant] = responseNumber + 1
                }
                status.text = "PASS · ${repeater.emittedCount()} activations total"
            }
        }
}
