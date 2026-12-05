package com.dailytally.app

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView

/** Shown by Health Connect when the user asks why Daily Tally wants health data. */
class HealthPrivacyActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = TextView(this).apply {
            setPadding(48, 64, 48, 64)
            textSize = 16f
            text = """
                How Daily Tally uses your health data

                Daily Tally reads calories burned, exercise sessions, steps and weight from Health Connect so it can compare them with the food you log.

                It can also save weight entries you type in Daily Tally to Health Connect.

                This data stays on your phone. It is only sent anywhere if you use the Ask feature, which sends your log and these daily totals to Anthropic (Claude) with your own API key to answer your question.

                You can turn off access at any time in Health Connect settings.
            """.trimIndent()
        }
        setContentView(ScrollView(this).apply { addView(text) })
    }
}
