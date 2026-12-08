package poc.mesh

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.TextView

/**
 * No UI on purpose (out of scope): adb starts runs by launching this activity with extras,
 * because a visible activity is always allowed to start a foreground service.
 */
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.hasExtra("mode")) {
            startForegroundService(Intent(this, BenchService::class.java).putExtras(intent))
            finish()
            return
        }
        setContentView(TextView(this).apply {
            setPadding(48, 48, 48, 48)
            text = "Runs are started over adb, see README.\n\nCSVs: ${getExternalFilesDir(null)}"
        })
    }
}
