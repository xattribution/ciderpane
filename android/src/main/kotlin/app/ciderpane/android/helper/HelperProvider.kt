package app.ciderpane.android.helper

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the helper hands itself to the app. Only Android's shell gets in. */
class HelperProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (Binder.getCallingUid() !in listOf(Process.SHELL_UID, Process.ROOT_UID)) throw SecurityException("only for the shell")
        val binder = extras?.getBinder(HELPER)
        if (method == MEET && binder != null) meet(IHelper.Stub.asInterface(binder))
        return Bundle.EMPTY
    }

    private fun meet(new: IHelper) {
        new.asBinder().linkToDeath({
            Log.i(TAG, "the helper is gone")
            _helper.compareAndSet(new, null)
        }, 0)
        val old = _helper.value
        _helper.value = new
        if (old != null && old.asBinder() != new.asBinder()) runCatching { old.stop() }
        Log.i(TAG, "met the helper")
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0

    companion object {
        const val MEET = "meet"
        const val HELPER = "helper"
        private const val TAG = "Ciderpane"

        fun authority(app: String) = "$app.helper"

        private val _helper = MutableStateFlow<IHelper?>(null)

        /** The helper, while it runs. */
        val helper: StateFlow<IHelper?> = _helper.asStateFlow()
    }
}
