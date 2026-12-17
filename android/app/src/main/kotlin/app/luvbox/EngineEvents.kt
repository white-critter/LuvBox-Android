package app.luvbox

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat

/** Engine events cross from the engine's process to the screen as app-private broadcasts. */
object EngineEvents {
    private const val ACTION = "app.luvbox.ENGINE_EVENT"
    private const val JSON = "json"

    /**
     * ``newestOnly``: where the save stands now, which makes the one before it useless. A screen
     * that is not in front gets its events when it comes back; without this a save of some hours
     * would play all its thousands of steps to it first.
     */
    fun send(context: Context, json: String, newestOnly: Boolean = false) {
        val intent = Intent(ACTION).setPackage(context.packageName).putExtra(JSON, json)
        if (newestOnly && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val options = BroadcastOptions.makeBasic()
                .setDeliveryGroupPolicy(BroadcastOptions.DELIVERY_GROUP_POLICY_MOST_RECENT)
                .setDeliveryGroupMatchingKey(ACTION, "progress")
            context.sendBroadcast(intent, null, options.toBundle())
        } else {
            context.sendBroadcast(intent)
        }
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
