package com.aanand.edgeaicore

import android.util.Log
import dev.architanand.courier.SourceBundle
import dev.architanand.courier.SourceKeyStore
import dev.architanand.courier.SourceKeys
import dev.architanand.courier.StateException
import java.io.IOException

/** What the phone holds. */
sealed interface StoredKeys {
    data object None : StoredKeys
    class Present(val keys: SourceKeys) : StoredKeys

    /** A record exists but cannot be opened (the Keystore key is gone): pair again. */
    data object Unreadable : StoredKeys
}

/**
 * The only code that saves, replaces or forgets the Courier keys, and the only writer of [CourierSetting] besides the switch
 * (AEAC-72). Pairing again, replacing and forgetting end the final-state hold ([clearHold]) and leave Courier off. Each change ends by asking the service to apply it ([applyLink], the plain in-app action with no extras). Plain
 * Kotlin over the library's [SourceKeyStore], so it is tested with a fake; the app gives it the Keystore-sealed store.
 */
class CourierKeeper(
    private val store: SourceKeyStore,
    private val setSetting: (Boolean) -> Unit,
    /** Ends the held final state (removed, refused, keys unreadable); it does not switch Courier on. */
    private val clearHold: () -> Unit,
    /** The in-memory status goes back to Off with the hold, so the page does not read Removed or Refused until the service answers. */
    private val resetStatus: () -> Unit,
    /** Makes an access token when there is none, so a request that arrives over the link can be answered (AEAC-74). */
    private val ensureToken: () -> Unit,
    /** Asks the service to apply; false when it could not be reached. */
    private val applyLink: () -> Boolean,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    /** The saved keys, opened. */
    fun stored(): StoredKeys {
        val record = try {
            store.load()
        } catch (e: StateException) {
            Log.w(TAG, "The saved Courier keys cannot be opened")
            return StoredKeys.Unreadable
        } catch (e: IOException) {
            Log.w(TAG, "The saved Courier keys cannot be read")
            return StoredKeys.Unreadable
        } ?: return StoredKeys.None
        return try {
            StoredKeys.Present(SourceKeys.decode(record))
        } catch (e: StateException) {
            Log.w(TAG, "The saved Courier keys are malformed")
            StoredKeys.Unreadable
        }
    }

    /** What the scanned [text] means for the keys now saved. The text is not kept. */
    fun decide(text: String): PairDecision = CourierPairing.decide(text, (stored() as? StoredKeys.Present)?.keys)

    /** First pairing (or pairing again over keys that cannot be opened): saved, Courier off and ready to be switched on. True if the service was told. */
    @Throws(IOException::class)
    fun saveNew(bundle: SourceBundle): Boolean {
        store.save(SourceKeys.from(bundle).encode(nowMs()))
        ensureToken()
        setSetting(false)
        clearHold()
        resetStatus()
        return applyLink()
    }

    /** A re-enrolment, after the person confirmed: the old key stays valid for 24 hours (the library), Courier is off until switched on. */
    @Throws(IOException::class)
    fun replace(bundle: SourceBundle): Boolean {
        val current = (stored() as? StoredKeys.Present)?.keys ?: throw IOException("no keys to replace")
        store.save(current.rotatedTo(bundle, nowMs()).encode(nowMs()))
        ensureToken()
        setSetting(false)
        clearHold()
        resetStatus()
        return applyLink()
    }

    /**
     * Stops the link (setting off, then applied), deletes the sealed record and its Keystore key. The laptop is not told. Returns
     * whether the service was told to stop; false means a running link carries on until the next apply.
     */
    @Throws(IOException::class)
    fun forget(): Boolean {
        setSetting(false)
        clearHold()
        resetStatus()
        var told = false
        try {
            store.delete()
        } finally {
            told = applyLink()
        }
        return told
    }

    private companion object {
        const val TAG = "CourierKeeper"
    }
}
