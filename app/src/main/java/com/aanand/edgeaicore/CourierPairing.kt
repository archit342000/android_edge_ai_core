package com.aanand.edgeaicore

import dev.architanand.courier.BundleException
import dev.architanand.courier.SourceBundle
import dev.architanand.courier.SourceKeys

/**
 * What to do with a scanned code. [SaveNew] and [AskReplace] carry the parsed bundle, which holds secrets and shows none in
 * `toString`; the scanned text itself is never kept past [CourierPairing.decide].
 */
sealed interface PairDecision {
    /** Nothing is paired (or the saved keys cannot be opened): save these keys. */
    class SaveNew(val bundle: SourceBundle) : PairDecision

    /** The same source and the same root key: the laptop made new keys; replace after asking in place. */
    class AskReplace(val bundle: SourceBundle) : PairDecision

    /** Not a Courier source code (another prefix or version, damaged, too large, or a pairing code for something else). */
    data object NotACourierCode : PairDecision

    /** A Courier code for another root key, source id or hostname than the keys on this phone: nothing changes. */
    data object OtherSetup : PairDecision
}

/** Pairing rules (AEAC-72), on the library's [SourceBundle] and [SourceKeys]. Plain Kotlin. */
object CourierPairing {
    /**
     * Decides what the scanned [text] means against the [stored] keys (null when none can be used). A refusal never repeats the
     * text. The root key is compared through the record the library writes, as it keeps the key itself internal; a record whose
     * root key cannot be read counts as another setup, so keys are never replaced on a guess.
     */
    fun decide(text: String, stored: SourceKeys?): PairDecision {
        val bundle = try {
            SourceBundle.parse(text)
        } catch (e: BundleException) {
            return PairDecision.NotACourierCode
        }
        if (stored == null) return PairDecision.SaveNew(bundle)
        val sameRoot = rootKeyOf(SourceKeys.from(bundle)).let { it != null && it == rootKeyOf(stored) }
        val sameSource = bundle.sourceId == stored.sourceId && bundle.hostname == stored.hostname
        return if (sameRoot && sameSource) PairDecision.AskReplace(bundle) else PairDecision.OtherSetup
    }

    private val ROOT_MEMBER = Regex("\"root_pubkey\":\"([A-Za-z0-9_-]+)\"")

    /** The pinned root public key (base64url) from the keys' record, or null if the record has none. */
    internal fun rootKeyOf(keys: SourceKeys): String? =
        ROOT_MEMBER.find(String(keys.encode(), Charsets.UTF_8))?.groupValues?.get(1)

    /** The fingerprint as the spec writes it (groups of four digits joined by a hyphen) on two lines of four groups. */
    fun fingerprintLines(fingerprint: String): List<String> = fingerprint.split('-').chunked(4).map { it.joinToString("-") }

    /**
     * The scanner closed without a code. The person closing it is not a refusal (no message); anything else (Google Play services
     * missing, off, or without the scanner module) is [ScanRefusal.SCANNER_UNAVAILABLE].
     */
    fun refusalFor(cancelled: Boolean): ScanRefusal? = if (cancelled) null else ScanRefusal.SCANNER_UNAVAILABLE
}
