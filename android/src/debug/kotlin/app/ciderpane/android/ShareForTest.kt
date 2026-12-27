package app.ciderpane.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.ciderpane.link.Guest

/** Turns sharing on, for the viewer with this id. */
class ShareForTest : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as CiderpaneApp
        if (intent.getBooleanExtra("clear", false)) app.sharing.guests.guests.value.forEach { app.sharing.remove(it.key) }
        intent.getStringExtra("viewer")?.let { app.sharing.guests.add(Guest(it, "Test PC")) }
        intent.getStringExtra("remove")?.let { app.sharing.host.value?.remove(it) }
        if (intent.getBooleanExtra("on", true)) app.sharing.turnOn() else app.sharing.turnOff()
        intent.getStringExtra("copy")?.let { text ->
            context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("test", text))
        }
    }
}
