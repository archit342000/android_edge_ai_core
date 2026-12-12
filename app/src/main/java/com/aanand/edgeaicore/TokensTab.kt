package com.aanand.edgeaicore

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.StringRes
import androidx.appcompat.widget.TooltipCompat
import com.google.android.material.button.MaterialButton
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import dev.architanand.console.views.R as ConsoleR

/** A failed backup or restore, shown as a bad notice with one action until the next try of the same kind works (rule book 7.11). */
enum class TokenFileFailure(@StringRes val words: Int, @StringRes val action: Int) {
    RESTORE(R.string.restore_error, R.string.pick_another_file),
    BACKUP(R.string.backup_error, R.string.back_up_again),
}

/**
 * The Tokens page: the API token in a secret box (generate, show, copy, delete), backing up and restoring the tokens, and the
 * authorised apps. Applies only the [Controls] [render] is handed; [MainActivity.render] decides them.
 */
class TokensTab(
    private val host: TabHost,
    private val backupTokensLauncher: ActivityResultLauncher<String>,
    private val restoreTokensLauncher: ActivityResultLauncher<Array<String>>,
) {
    private val activity = host.activity
    private val noticeTokens: View = activity.findViewById(R.id.notice_tokens)
    private val llToken: View = activity.findViewById(R.id.ll_token)
    private val tvApiToken: TextView = activity.findViewById(R.id.tv_api_token)
    private val btnShowToken: MaterialButton = activity.findViewById(R.id.btn_show_token)
    private val btnGenerateToken: MaterialButton = activity.findViewById(R.id.btn_generate_token)
    private val btnCopyToken: MaterialButton = activity.findViewById(R.id.btn_copy_token)
    private val btnDeleteToken: MaterialButton = activity.findViewById(R.id.btn_delete_token)
    private val llNoToken: View = activity.findViewById(R.id.ll_no_token)
    private val btnGenerateFirst: MaterialButton = activity.findViewById(R.id.btn_generate_first)
    private val btnBackupTokens: MaterialButton = activity.findViewById(R.id.btn_backup_tokens)
    private val btnRestoreTokens: MaterialButton = activity.findViewById(R.id.btn_restore_tokens)
    private val tvBackupSecret: TextView = activity.findViewById(R.id.tv_backup_secret)
    private val tvTokenReason: TextView = activity.findViewById(R.id.tv_token_reason)
    private val llAuthorizedApps: LinearLayout = activity.findViewById(R.id.ll_authorized_apps)
    private val tvNoAuthorizedApps: TextView = activity.findViewById(R.id.tv_no_authorized_apps)
    private val labels = listOf(btnBackupTokens, btnRestoreTokens).associateWith { it.text }
    private val hiddenTextSize = activity.resources.getDimension(ConsoleR.dimen.console_text_code)
    private val shownTextSize = activity.resources.getDimension(R.dimen.secret_text_shown)
    private val tokenManager = TokenManager.getInstance(activity)
    private val gson = Gson()
    private var currentToken: String? = null
    /** Whether the eye is pressed: the token shows whole. Not remembered; every new token starts hidden. */
    private var shown = false
    private var failure: TokenFileFailure? = null

    /** Whether a token exists for the Copy and Delete buttons and the diagnostics tests. */
    val hasToken: Boolean get() = currentToken != null

    /** The failed backup or restore whose notice shows, by name, for the activity's saved state. */
    val failureName: String? get() = failure?.name

    /**
     * Shows the authorised apps and the saved token (logging that it was restored) and the notice of a failure saved before the
     * activity was re-created ([failureName]), then listens for the buttons.
     */
    fun restore(savedFailure: String?) {
        failure = TokenFileFailure.entries.firstOrNull { it.name == savedFailure }
        updateAuthorizedAppsUI()

        // Restore existing token (use the first one if any exist)
        val existingTokens = tokenManager.getAllTokens()
        if (existingTokens.isNotEmpty()) {
            setToken(existingTokens.first())
            host.appendLog(activity.getString(R.string.log_token_restored))
        }

        setupTokenListeners()
    }

    /**
     * The token controls or the none-yet block, the backup and restore buttons with their busy state, the line under them (what the
     * file holds, or why Back up is off) and the failure notice.
     */
    fun render(c: Controls) {
        val tokenShown = if (c.tokenControlsShown) View.VISIBLE else View.GONE
        llToken.visibility = tokenShown
        llNoToken.visibility = if (c.tokenControlsShown) View.GONE else View.VISIBLE
        btnCopyToken.isEnabled = c.copyToken.enabled
        btnDeleteToken.isEnabled = c.deleteToken.enabled
        btnBackupTokens.isEnabled = c.backup.enabled
        host.ui.setBusy(btnBackupTokens, c.backup.busy, labels.getValue(btnBackupTokens), activity.getString(R.string.busy_backing_up))
        btnRestoreTokens.isEnabled = c.restore.enabled
        host.ui.setBusy(btnRestoreTokens, c.restore.busy, labels.getValue(btnRestoreTokens), activity.getString(R.string.busy_restoring))
        host.showReason(tvTokenReason, c.tokenReason)
        tvBackupSecret.visibility = if (c.tokenReason == null) View.VISIBLE else View.GONE
        renderNotice(c)
    }

    /** The token the diagnostics tests send, generating one when none exists. */
    fun getOrGenerateToken(): String = currentToken ?: tokenManager.generateToken().also { setToken(it) }

    /** The backup file the person chose. */
    fun onBackupUri(uri: Uri) = performBackup(uri)

    /** The file the person chose to restore from. */
    fun onRestoreUri(uri: Uri) = performRestore(uri)

    /** Redraws the authorised apps from the token store, each with its Revoke access button. */
    fun updateAuthorizedAppsUI() {
        val mappings = tokenManager.getTokenMappings()
        llAuthorizedApps.removeAllViews()
        tvNoAuthorizedApps.visibility = if (mappings.isEmpty()) View.VISIBLE else View.GONE
        mappings.forEach { (pkgName, token) ->
            val row = activity.layoutInflater.inflate(R.layout.row_authorized_app, llAuthorizedApps, false)
            row.findViewById<TextView>(R.id.tv_app_package).text = pkgName
            row.findViewById<TextView>(R.id.tv_app_detail).text = activity.getString(R.string.app_has_token)
            row.findViewById<MaterialButton>(R.id.btn_revoke_app).setOnClickListener {
                host.ui.confirm(activity.getString(R.string.revoke_title, pkgName), activity.getString(R.string.revoke_body), activity.getString(R.string.revoke_access)) {
                    tokenManager.revokeToken(token)
                    if (currentToken == token) setToken(null)
                    updateAuthorizedAppsUI()
                    host.appendLog(activity.getString(R.string.log_revoked, pkgName))
                }
            }
            llAuthorizedApps.addView(row)
        }
    }

    private fun renderNotice(c: Controls) {
        val failed = failure ?: return host.ui.hideNotice(noticeTokens)
        val actionEnabled = when (failed) {
            TokenFileFailure.RESTORE -> c.restore.enabled
            TokenFileFailure.BACKUP -> c.backup.enabled
        }
        host.ui.showNotice(noticeTokens, activity.getString(failed.words), NoticeKind.BAD, activity.getString(failed.action), actionEnabled) {
            when (failed) {
                TokenFileFailure.RESTORE -> launchRestore()
                TokenFileFailure.BACKUP -> launchBackup()
            }
        }
    }

    private fun setupTokenListeners() {
        // Generating is not confirmed: it can be undone by generating again (only the irreversible asks first).
        btnGenerateToken.setOnClickListener { generateNewToken() }
        btnGenerateFirst.setOnClickListener { generateNewToken() }

        // The button has already toggled its checked state when the click arrives; the box follows it.
        btnShowToken.setOnClickListener {
            shown = btnShowToken.isChecked
            showSecret()
        }

        btnCopyToken.setOnClickListener {
            currentToken?.let { token ->
                val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText(activity.getString(R.string.section_api_token), token)
                clipboard.setPrimaryClip(clip)
                host.ui.brief(activity.getString(R.string.token_copied), BriefKind.DONE)
                host.appendLog(activity.getString(R.string.token_copied))
            }
        }

        btnDeleteToken.setOnClickListener {
            if (currentToken != null) {
                host.ui.confirm(activity.getString(R.string.delete_token_title), activity.getString(R.string.delete_token_body), activity.getString(R.string.delete_token)) {
                    // The token shown when the sheet is confirmed: a restore may have replaced it while the sheet was open.
                    currentToken?.let { tokenManager.revokeToken(it) }
                    setToken(null)
                    updateAuthorizedAppsUI()
                    host.ui.brief(activity.getString(R.string.token_deleted), BriefKind.DONE)
                    host.appendLog(activity.getString(R.string.token_deleted))
                }
            }
        }

        btnBackupTokens.setOnClickListener { launchBackup() }
        btnRestoreTokens.setOnClickListener { launchRestore() }
    }

    /** Opens the picker for where to save the backup file. */
    private fun launchBackup() = backupTokensLauncher.launch("edge_ai_tokens_${System.currentTimeMillis()}.json")

    /** Opens the picker for the file to restore from. */
    private fun launchRestore() = restoreTokensLauncher.launch(arrayOf("application/json"))

    private fun performBackup(uri: Uri) {
        host.startBusy(BusyTask.BACKUP)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val tokens = tokenManager.getAllTokens()
                val json = gson.toJson(tokens)
                val outputStream = activity.contentResolver.openOutputStream(uri) ?: throw IOException("No stream to write to")
                outputStream.use { it.write(json.toByteArray()) }
                withContext(Dispatchers.Main) {
                    if (failure == TokenFileFailure.BACKUP) failure = null
                    host.ui.brief(activity.getString(R.string.tokens_backed_up), BriefKind.DONE)
                    host.appendLog(activity.getString(R.string.log_backed_up, uri.toString()))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Backup failed", e)
                withContext(Dispatchers.Main) {
                    // With no token left (deleted while this ran) Back up again could not work: no notice.
                    if (currentToken != null) failure = TokenFileFailure.BACKUP
                    host.appendLog(activity.getString(R.string.log_backup_failed, e.message))
                }
            } finally {
                host.endBusy(BusyTask.BACKUP)
            }
        }
    }

    private fun performRestore(uri: Uri) {
        host.startBusy(BusyTask.RESTORE)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val inputStream = activity.contentResolver.openInputStream(uri) ?: throw IOException("No stream to read from")
                val json = inputStream.use { it.bufferedReader().readText() }
                val type = object : com.google.gson.reflect.TypeToken<Set<String>>() {}.type
                val tokens: Set<String> = gson.fromJson(json, type)

                tokenManager.addTokens(tokens)

                withContext(Dispatchers.Main) {
                    // The store now holds the file's token (or none): show that one, not the one shown before.
                    setToken(tokenManager.getAllTokens().firstOrNull())
                    if (failure == TokenFileFailure.RESTORE) failure = null
                    updateAuthorizedAppsUI()
                    host.ui.brief(activity.getString(R.string.tokens_restored), BriefKind.DONE)
                    host.appendLog(activity.getString(R.string.log_restored, uri.toString()))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Restore failed", e)
                withContext(Dispatchers.Main) {
                    failure = TokenFileFailure.RESTORE
                    host.appendLog(activity.getString(R.string.log_restore_failed, e.message))
                }
            } finally {
                host.endBusy(BusyTask.RESTORE)
            }
        }
    }

    private fun generateNewToken() {
        setToken(tokenManager.generateToken())
        updateAuthorizedAppsUI()
        host.ui.brief(activity.getString(R.string.token_generated), BriefKind.DONE)
        host.appendLog(activity.getString(R.string.token_generated))
        host.ripple()
    }

    /**
     * Keeps [token] as the one shown and asks for [TabHost.render]. A different token starts hidden; with none, a failed backup's
     * notice goes, since Back up is off until there is a token again.
     */
    private fun setToken(token: String?) {
        if (token != currentToken) shown = false
        currentToken = token
        if (token == null && failure == TokenFileFailure.BACKUP) failure = null
        showSecret()
        host.render()
    }

    /** The secret box: the token hidden but its last four, or whole and smaller while the eye is pressed; the eye's state spoken. */
    private fun showSecret() {
        val token = currentToken.orEmpty()
        tvApiToken.text = if (shown) token else SecretMask.mask(token)
        tvApiToken.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (shown) shownTextSize else hiddenTextSize)
        tvApiToken.contentDescription = if (shown) null else activity.getString(R.string.token_hidden_spoken, SecretMask.ending(token))
        btnShowToken.isChecked = shown
        val eyeName = activity.getString(if (shown) R.string.hide_token else R.string.show_token)
        btnShowToken.contentDescription = eyeName
        TooltipCompat.setTooltipText(btnShowToken, eyeName)
    }

    companion object {
        private const val TAG = "TokensTab"
    }
}
