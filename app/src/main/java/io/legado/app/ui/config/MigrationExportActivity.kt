package io.legado.app.ui.config

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.ActivityResult
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatCheckBox
import androidx.core.content.FileProvider
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import io.legado.app.BuildConfig
import io.legado.app.R
import io.legado.app.help.storage.AppMigration
import io.legado.app.ui.widget.dialog.WaitDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MigrationExportActivity : AppCompatActivity() {
    private var dialog: Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val caller = callingActivity?.packageName
        if (!AppMigration.isAllowedCallerPackage(caller, packageName) ||
            intent.action != AppMigration.ACTION_EXPORT_MIGRATION
        ) {
            finish()
            return
        }
        lifecycleScope.launch {
            try {
                val stats = withContext(IO) { AppMigration.summary(applicationContext) }
                if (isFinishing) return@launch
                val summary = getString(R.string.migration_export_summary, caller, stats.books,
                    stats.sources, stats.engines, stats.local, stats.bytes / 1048576.0)
                val checkbox = AppCompatCheckBox(this@MigrationExportActivity)
                checkbox.setText(R.string.migration_extras)
                checkbox.isChecked = true
                val padding = (20 * resources.displayMetrics.density).toInt()
                val content = LinearLayout(this@MigrationExportActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(padding, padding / 2, padding, 0)
                    addView(TextView(context).apply { text = summary })
                    addView(checkbox)
                }
                dialog = AlertDialog.Builder(this@MigrationExportActivity)
                    .setTitle(R.string.migration_export_title)
                    .setView(ScrollView(this@MigrationExportActivity).apply { addView(content) })
                    .setPositiveButton(R.string.migration_confirm_export) { _, _ -> export(checkbox.isChecked) }
                    .setNegativeButton(R.string.cancel) { _, _ -> finish() }
                    .setOnCancelListener { finish() }
                    .show()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed()
            }
        }
    }

    private fun export(includePrivateExtras: Boolean) {
        dialog = migrationProgress()
        lifecycleScope.launch {
            try {
                val bundle = AppMigration.exportMigrationBundle(applicationContext, includePrivateExtras)
                val uri = FileProvider.getUriForFile(this@MigrationExportActivity,
                    "${BuildConfig.APPLICATION_ID}.fileProvider", bundle.file)
                val data = Intent().setData(uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(AppMigration.EXTRA_TRANSFER_KEY, bundle.keyBase64)
                    .putExtra(AppMigration.EXTRA_SOURCE_PACKAGE, BuildConfig.APPLICATION_ID)
                setResult(RESULT_OK, data)
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed()
            }
        }
    }

    private fun failed() {
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setMessage(R.string.migration_failure)
            .setPositiveButton(R.string.ok, null)
            .setOnDismissListener { finish() }
            .show()
    }

    override fun onDestroy() {
        dialog?.dismiss()
        super.onDestroy()
    }
}

private fun Context.migrationProgress() = WaitDialog(this).apply {
    setText(R.string.migration_progress)
    setCancelable(false)
    show()
}

// Restore applies the theme and recreates its host. Keep the running job and the
// result in memory across recreation, saving only the requested package name.
class MigrationReceiver(private val saved: SavedStateHandle) : ViewModel() {
    private val state = MutableLiveData<Result<AppMigration.MigrationResult>?>()
    private var consumed = false
    val active get() = saved.get<String>("peer") != null || (state.isInitialized && !consumed)

    fun start(peer: AppMigration.PeerAppInfo, launch: (Intent) -> Unit) {
        consumed = false
        saved["peer"] = peer.packageName
        try {
            launch(peer.exportIntent())
        } catch (e: Exception) {
            saved.remove<String>("peer")
            state.value = Result.failure(e)
        }
    }

    fun receive(context: Context, result: ActivityResult) {
        val expected = saved.remove<String>("peer")
        if (result.resultCode != Activity.RESULT_OK) return
        val app = context.applicationContext
        state.value = null
        viewModelScope.launch {
            state.value = runCatching {
                val data = requireNotNull(result.data)
                val uri = requireNotNull(data.data)
                require(AppMigration.isAllowedCallerPackage(expected, app.packageName))
                require(expected == data.getStringExtra(AppMigration.EXTRA_SOURCE_PACKAGE))
                require(uri.authority == "$expected.fileProvider")
                val key = requireNotNull(data.getStringExtra(AppMigration.EXTRA_TRANSFER_KEY))
                data.removeExtra(AppMigration.EXTRA_TRANSFER_KEY)
                AppMigration.importMigrationBundle(app, uri, key)
            }
        }
    }

    fun bind(host: FragmentActivity, owner: LifecycleOwner, onDone: () -> Unit = {}) {
        var dialog: Dialog? = null
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                dialog?.dismiss()
            }
        })
        state.observe(owner) { outcome ->
            if (consumed) return@observe
            dialog?.dismiss()
            if (outcome == null) {
                dialog = host.migrationProgress()
                return@observe
            }
            val result = outcome.getOrNull()
            val builder = AlertDialog.Builder(host)
            if (result == null) {
                builder.setMessage(R.string.migration_failure)
            } else {
                val counts = host.getString(R.string.migration_result, result.booksCount,
                    result.sourcesCount, result.ttsCount, result.localBooksMigrated, result.skipped)
                val key = if (result.emotionApiKeyMigrated) R.string.migration_key_restored
                    else R.string.migration_key_skipped
                builder.setTitle(R.string.migration_complete)
                    .setMessage(counts + "\n" + host.getString(key))
            }
            fun done() {
                consumed = true
                onDone()
            }
            dialog = builder.setPositiveButton(R.string.ok) { _, _ -> done() }
                .setOnCancelListener { done() }.show()
        }
    }
}
