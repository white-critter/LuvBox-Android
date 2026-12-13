package app.luvbox

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat

/** Engine events cross from the engine's process to the screen as app-private broadcasts. */
object EngineEvents {
    private const val ACTION = "app.luvbox.ENGINE_EVENT"
    private const val JSON = "json"

    fun send(context: Context, json: String) {
        context.sendBroadcast(Intent(ACTION).setPackage(context.packageName).putExtra(JSON, json))
    }

    fun listen(context: Context, onEvent: (String) -> Unit): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                intent.getStringExtra(JSON)?.let(onEvent)
            }
        }
        ContextCompat.registerReceiver(
            context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        return receiver
    }
}
