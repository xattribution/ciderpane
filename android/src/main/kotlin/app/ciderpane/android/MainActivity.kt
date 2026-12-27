package app.ciderpane.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.key
import app.ciderpane.android.ui.PhoneTheme
import app.ciderpane.android.ui.DevicesScreen
import app.ciderpane.android.ui.SessionScreen

class MainActivity : ComponentActivity() {
    private val model get() = (application as CiderpaneApp).model

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PhoneTheme(model.here.isTv) {
                val session = model.session
                // Each session draws on a surface of its own, so trying again starts with a new screen.
                if (session == null) DevicesScreen(model) else key(session) { SessionScreen(model, session) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.onShown()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) model.onHidden()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) model.onFocused()
    }
}
