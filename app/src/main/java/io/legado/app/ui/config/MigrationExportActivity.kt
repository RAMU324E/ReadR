package io.legado.app.ui.config

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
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
import io.legado.app.help.book.clearLocalUriCache
import io.legado.app.help.storage.AppMigration
import io.legado.app.help.storage.needsAllFilesAccess
import io.legado.app.help.storage.openAllFilesAccessSettings
import io.legado.app.model.localBook.LocalBook
import io.legado.app.ui.widget.dialog.WaitDialog
import io.legado.app.utils.toastOnUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val EXTRA_USER_CANCELLED = "io.legado.app.EXTRA_USER_CANCELLED"
private const val EXTRA_ERROR_SHOWN = "io.legado.app.EXTRA_ERROR_SHOWN"

private fun Context.migrationFailure(error: Throwable): String {
    val reason = error.localizedMessage?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
    return getString(R.string.migration_failed_detail, reason)
}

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
                val privateBooks = AppCompatCheckBox(this@MigrationExportActivity).apply {
                    setText(R.string.migration_include_private_books)
                    isChecked = true
                }
                val llmApiKey = AppCompatCheckBox(this@MigrationExportActivity).apply {
                    setText(R.string.migration_include_llm_api_key)
                }
                val padding = (20 * resources.displayMetrics.density).toInt()
                val content = LinearLayout(this@MigrationExportActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(padding, padding / 2, padding, 0)
                    addView(TextView(context).apply { text = summary })
                    addView(privateBooks)
                    addView(llmApiKey)
                }
                dialog = AlertDialog.Builder(this@MigrationExportActivity)
                    .setTitle(R.string.migration_export_title)
                    .setView(ScrollView(this@MigrationExportActivity).apply { addView(content) })
                    .setPositiveButton(R.string.migration_confirm_export) { _, _ ->
                        export(privateBooks.isChecked, llmApiKey.isChecked)
                    }
                    .setNegativeButton(R.string.cancel) { _, _ -> cancelExport() }
                    .setOnCancelListener { cancelExport() }
                    .show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
            }
        }
    }

    private fun cancelExport() {
        setResult(RESULT_CANCELED, Intent().putExtra(EXTRA_USER_CANCELLED, true))
        finish()
    }

    private fun export(includePrivateBooks: Boolean, includeLlmApiKey: Boolean) {
        dialog = migrationProgress()
        lifecycleScope.launch {
            try {
                val bundle = AppMigration.exportMigrationBundle(
                    applicationContext, includePrivateBooks, includeLlmApiKey
                )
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
            } catch (e: Exception) {
                failed(e)
            }
        }
    }

    private fun failed(error: Exception) {
        setResult(RESULT_CANCELED, Intent().putExtra(EXTRA_ERROR_SHOWN, true))
        dialog?.dismiss()
        dialog = AlertDialog.Builder(this)
            .setMessage(migrationFailure(error))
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
// result in memory across recreation. Save pending launches and permission requests.
class MigrationReceiver(private val saved: SavedStateHandle) : ViewModel() {
    private val state = MutableLiveData<Result<AppMigration.MigrationResult>?>()
    private var consumed = false
    val active get() = saved.get<String>("peer") != null || (state.isInitialized && !consumed)

    fun start(peer: AppMigration.PeerAppInfo, launch: (Intent) -> Unit) {
        saved["peer"] = peer.packageName
        saved["startedAt"] = SystemClock.elapsedRealtime()
        try {
            launch(peer.exportIntent())
        } catch (e: Exception) {
            saved.remove<String>("peer")
            saved.remove<Long>("startedAt")
            consumed = false
            state.value = Result.failure(e)
        }
    }

    fun receive(context: Context, result: ActivityResult, onOutdated: (() -> Unit)? = null) {
        val expected = saved.remove<String>("peer")
        val startedAt = saved.remove<Long>("startedAt")
        if (result.resultCode != Activity.RESULT_OK) {
            if (result.resultCode == Activity.RESULT_CANCELED && result.data?.extras == null &&
                expected == AppMigration.DEBUG_PACKAGE && startedAt != null &&
                SystemClock.elapsedRealtime() - startedAt in 0L until 600L
            ) {
                if (onOutdated != null) onOutdated()
                else context.toastOnUi(R.string.migration_peer_outdated_hint)
            }
            return
        }
        val app = context.applicationContext
        consumed = false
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
            override fun onResume(owner: LifecycleOwner) {
                if (saved.remove<Boolean>("awaitingAccess") != true) return
                if (!needsAllFilesAccess()) {
                    clearLocalUriCache()
                    LocalBook.clearCoverRepairCache()
                    viewModelScope.launch(IO) { LocalBook.repairMissingLocalCovers() }
                }
            }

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
            fun done() {
                consumed = true
                onDone()
            }
            builder.setPositiveButton(R.string.ok) { _, _ -> done() }
            if (result == null) {
                builder.setMessage(host.migrationFailure(checkNotNull(outcome.exceptionOrNull())))
            } else {
                val counts = host.getString(R.string.migration_result, result.booksCount,
                    result.sourcesCount, result.ttsCount, result.localBooksMigrated, result.skipped)
                val key = if (result.emotionApiKeyMigrated) R.string.migration_key_restored
                    else R.string.migration_key_skipped
                val message = counts + "\n" + host.getString(key)
                builder.setTitle(R.string.migration_complete)
                if (result.safLocalBooksCount > 0 && needsAllFilesAccess()) {
                    val hint = host.getString(R.string.migration_external_books, result.safLocalBooksCount)
                    builder.setMessage("$message\n\n$hint")
                        .setPositiveButton(R.string.grant_all_files_access) { _, _ ->
                            if (host.openAllFilesAccessSettings { host.startActivity(it) }) {
                                saved["awaitingAccess"] = true
                            } else {
                                host.toastOnUi(R.string.all_files_settings_unavailable)
                            }
                            done()
                        }
                        .setNegativeButton(R.string.all_files_later) { _, _ -> done() }
                } else {
                    builder.setMessage(message)
                }
            }
            dialog = builder.setOnCancelListener { done() }.show()
        }
    }
}
