package com.aanand.edgeaicore

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import com.google.android.material.button.MaterialButton
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Tokens page: the API token (generate, copy, delete), backing up and restoring the tokens, and the authorised apps.
 * Applies only the [Controls] [render] is handed; [MainActivity.render] decides them.
 */
class TokensTab(
    private val host: TabHost,
    private val backupTokensLauncher: ActivityResultLauncher<String>,
    private val restoreTokensLauncher: ActivityResultLauncher<Array<String>>,
) {
    private val activity = host.activity
    private val tvApiToken: TextView = activity.findViewById(R.id.tv_api_token)
    private val btnGenerateToken: MaterialButton = activity.findViewById(R.id.btn_generate_token)
    private val btnCopyToken: MaterialButton = activity.findViewById(R.id.btn_copy_token)
    private val btnDeleteToken: MaterialButton = activity.findViewById(R.id.btn_delete_token)
    private val btnBackupTokens: MaterialButton = activity.findViewById(R.id.btn_backup_tokens)
    private val btnRestoreTokens: MaterialButton = activity.findViewById(R.id.btn_restore_tokens)
    private val tvTokenReason: TextView = activity.findViewById(R.id.tv_token_reason)
    private val llAuthorizedApps: LinearLayout = activity.findViewById(R.id.ll_authorized_apps)
    private val tvNoAuthorizedApps: TextView = activity.findViewById(R.id.tv_no_authorized_apps)
    private val labels = listOf(btnBackupTokens, btnRestoreTokens).associateWith { it.text }
    private val tokenManager = TokenManager.getInstance(activity)
    private val gson = Gson()
    private var currentToken: String? = null

    /** Whether a token exists for the Copy and Delete buttons and the diagnostics tests. */
    val hasToken: Boolean get() = currentToken != null

    /** Shows the authorised apps and the saved token (logging that it was restored), then listens for the buttons. */
    fun restore() {
        updateAuthorizedAppsUI()

        // Restore existing token (use the first one if any exist)
        val existingTokens = tokenManager.getAllTokens()
        if (existingTokens.isNotEmpty()) {
            currentToken = existingTokens.first()
            updateTokenUI()
            host.appendLog(activity.getString(R.string.log_token_restored))
        }

        setupTokenListeners()
    }

    /** The token buttons, the reason line, and the backup and restore buttons with their busy state. */
    fun render(c: Controls) {
        btnCopyToken.isEnabled = c.copyToken.enabled
        btnDeleteToken.isEnabled = c.deleteToken.enabled
        host.showReason(tvTokenReason, c.tokenReason)
        btnBackupTokens.isEnabled = c.backup.enabled
        host.ui.setBusy(btnBackupTokens, c.backup.busy, labels.getValue(btnBackupTokens), activity.getString(R.string.busy_backing_up))
        btnRestoreTokens.isEnabled = c.restore.enabled
        host.ui.setBusy(btnRestoreTokens, c.restore.busy, labels.getValue(btnRestoreTokens), activity.getString(R.string.busy_restoring))
    }

    /** The token the diagnostics tests send, generating one when none exists. */
    fun getOrGenerateToken(): String = currentToken ?: tokenManager.generateToken().also {
        currentToken = it
        updateTokenUI()
    }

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
                    if (currentToken == token) {
                        currentToken = null
                        updateTokenUI()
                    }
                    updateAuthorizedAppsUI()
                    host.appendLog(activity.getString(R.string.log_revoked, pkgName))
                }
            }
            llAuthorizedApps.addView(row)
        }
    }

    private fun setupTokenListeners() {
        // Generating is not confirmed: it can be undone by generating again (only the irreversible asks first).
        btnGenerateToken.setOnClickListener { generateNewToken() }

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
            currentToken?.let { token ->
                host.ui.confirm(activity.getString(R.string.delete_token_title), activity.getString(R.string.delete_token_body), activity.getString(R.string.delete_token)) {
                    tokenManager.revokeToken(token)
                    currentToken = null
                    updateTokenUI()
                    updateAuthorizedAppsUI()
                    host.ui.brief(activity.getString(R.string.token_deleted), BriefKind.DONE)
                    host.appendLog(activity.getString(R.string.token_deleted))
                }
            }
        }

        btnBackupTokens.setOnClickListener {
            val fileName = "edge_ai_tokens_${System.currentTimeMillis()}.json"
            backupTokensLauncher.launch(fileName)
        }

        btnRestoreTokens.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
            }
            restoreTokensLauncher.launch(arrayOf("application/json"))
        }
    }

    private fun performBackup(uri: Uri) {
        host.startBusy(BusyTask.BACKUP)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val tokens = tokenManager.getAllTokens()
                val json = gson.toJson(tokens)
                activity.contentResolver.openOutputStream(uri)?.use { outputStream ->
                    outputStream.write(json.toByteArray())
                }
                withContext(Dispatchers.Main) {
                    host.ui.brief(activity.getString(R.string.tokens_backed_up), BriefKind.DONE)
                    host.appendLog(activity.getString(R.string.log_backed_up, uri.toString()))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Backup failed", e)
                withContext(Dispatchers.Main) {
                    host.ui.brief(activity.getString(R.string.backup_error))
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
                activity.contentResolver.openInputStream(uri)?.use { inputStream ->
                    val json = inputStream.bufferedReader().readText()
                    val type = object : com.google.gson.reflect.TypeToken<Set<String>>() {}.type
                    val tokens: Set<String> = gson.fromJson(json, type)

                    tokenManager.addTokens(tokens)

                    withContext(Dispatchers.Main) {
                        if (currentToken == null && tokens.isNotEmpty()) {
                            currentToken = tokens.first()
                            updateTokenUI()
                        }
                        updateAuthorizedAppsUI()
                        host.ui.brief(activity.getString(R.string.tokens_restored), BriefKind.DONE)
                        host.appendLog(activity.getString(R.string.log_restored, uri.toString()))
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Restore failed", e)
                withContext(Dispatchers.Main) {
                    host.ui.brief(activity.getString(R.string.restore_error))
                    host.appendLog(activity.getString(R.string.log_restore_failed, e.message))
                }
            } finally {
                host.endBusy(BusyTask.RESTORE)
            }
        }
    }

    private fun generateNewToken() {
        currentToken = tokenManager.generateToken()
        updateTokenUI()
        updateAuthorizedAppsUI()
        host.ui.brief(activity.getString(R.string.token_generated), BriefKind.DONE)
        host.appendLog(activity.getString(R.string.token_generated))
        host.ripple()
    }

    private fun updateTokenUI() {
        tvApiToken.text = currentToken ?: activity.getString(R.string.no_token_generated)
        host.render()
    }

    companion object {
        private const val TAG = "TokensTab"
    }
}
