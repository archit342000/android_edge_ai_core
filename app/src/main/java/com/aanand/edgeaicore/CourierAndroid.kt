package com.aanand.edgeaicore

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log
import courier.Model
import dev.architanand.courier.FileReplayStore
import dev.architanand.courier.RelaySource
import dev.architanand.courier.SourceKeyStore
import dev.architanand.courier.SourceKeys
import dev.architanand.courier.SourceListener
import dev.architanand.courier.StateException
import dev.architanand.courier.SourceOptions
import dev.architanand.courier.android.AndroidSourceKeyStore
import java.io.File
import java.io.IOException

/**
 * Makes the library's [RelaySource] for the service: the keys sealed under the Android Keystore in `noBackupFilesDir`
 * ([AndroidSourceKeyStore]), the replay memory and the roster beside them (also no-backup: a restore never brings back a
 * sealed record whose Keystore key is gone), a [LoopbackForwarder] that reads the token per request, and the heartbeat's models.
 * Android classes: covered by the device checks (`docs/testing-on-device.md`), not unit tests.
 */
class AndroidCourierSourceFactory(
    private val context: Context,
    private val token: () -> String?,
    private val models: () -> List<Model>,
) : CourierSourceFactory {
    private val keyStore by lazy { AndroidSourceKeyStore.create(context) }

    override fun hasKeys(): Boolean = File(context.noBackupFilesDir, AndroidSourceKeyStore.FILE_NAME).isFile

    @Throws(IOException::class)
    override fun start(listener: SourceListener): CourierSourceHandle {
        // a record that cannot be opened or read as keys is final (pair again); a missing file or a failed write may pass
        val record = try {
            keyStore.load()
        } catch (e: StateException) {
            throw CourierKeysUnreadableException(e)
        } ?: throw IOException("no source record")
        var keys = try {
            SourceKeys.decode(record)
        } catch (e: StateException) {
            throw CourierKeysUnreadableException(e)
        }
        val pruned = keys.pruned(System.currentTimeMillis())
        if (pruned !== keys) {
            // retired keys whose 24 hours are over must not stay on disk
            keyStore.save(pruned.encode())
            keys = pruned
        }
        val options = SourceOptions(
            // null in release; a debug build may point the link at the emulator harness (CourierGatewayOverride)
            gatewayOverride = CourierGatewayOverride.read(context),
            replayStore = FileReplayStore(File(context.noBackupFilesDir, REPLAY_FILE)),
            // fixed one-line messages: state changes and refusal names, never a key, a secret or a payload
            log = { Log.i(TAG, it) },
        )
        val source = RelaySource.start(
            keys = keys,
            forwarder = LoopbackForwarder(token),
            models = models,
            listener = listener,
            rosterStore = FileSourceRosterStore(File(context.noBackupFilesDir, ROSTER_FILE)),
            options = options,
        )
        return object : CourierSourceHandle {
            override fun stop() = source.stop()
            override fun onNetworkAvailable() = source.onNetworkAvailable()
        }
    }

    companion object {
        private const val TAG = "CourierSource"
        const val REPLAY_FILE = "courier-replay.txt"
        const val ROSTER_FILE = "courier-roster.json"
    }
}

/** The Keystore-sealed key record the pairing screens use: the same file the service's [AndroidCourierSourceFactory] reads. */
object AndroidCourierKeys {
    fun store(context: Context): SourceKeyStore = AndroidSourceKeyStore.create(context)

    /** Cheap: a record exists (no decryption). */
    fun hasKeys(context: Context): Boolean = File(context.noBackupFilesDir, AndroidSourceKeyStore.FILE_NAME).isFile
}

/** Watches the default network while the link runs and says when one is available (`ACCESS_NETWORK_STATE`). */
class ConnectivityNetworkWatcher(context: Context) : NetworkWatcher {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    override fun watch(onAvailable: () -> Unit) {
        unwatch()
        val made = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onAvailable()
        }
        try {
            manager.registerDefaultNetworkCallback(made)
            callback = made
        } catch (e: RuntimeException) {
            // The link still runs and retries on its own timer; it only misses the quick reconnect.
            Log.w(TAG, "Could not watch the network: ${e.javaClass.simpleName}")
        }
    }

    @Synchronized
    override fun unwatch() {
        val old = callback ?: return
        callback = null
        try {
            manager.unregisterNetworkCallback(old)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "The network watch was already gone")
        }
    }

    private companion object {
        const val TAG = "CourierNetwork"
    }
}

/** The hold in the app's own Courier prefs ([CourierSetting.hold]). */
class PrefsCourierHoldStore(private val context: Context) : CourierHoldStore {
    override fun get(): CourierStatusSnapshot? = CourierSetting.hold(context)
    override fun save(held: CourierStatusSnapshot) = CourierSetting.saveHold(context, held)
}
