package com.aanand.edgeaicore

import courier.Codec
import courier.Keys

/**
 * Source bundle texts (`courier-source:1:` and base64url of the JSON, spec/pairing.md section 6) made from made-up keys: nothing
 * here is a real key. The library keeps the encoder internal, so the JSON is written here.
 */
internal object CourierTestBundles {
    fun text(
        sourceId: String = "phone",
        hostname: String = "courier-phone.architanand.dev",
        root: Int = 1,
        hpke: Int = 2,
        heartbeat: Int = 3,
        clientSecret: String = "made-up-secret-value",
    ): String {
        fun key(seed: Int) = Codec.b64urlEncode(ByteArray(32) { (seed + it).toByte() })
        val hpkePrivate = ByteArray(32) { (hpke + it).toByte() }
        val keyId = Codec.keyIdHex(Keys.x25519Public(hpkePrivate))
        val json = """{"v":1,"source_id":"$sourceId","hostname":"$hostname","root_pubkey":"${key(root)}",""" +
            """"gateway_url":"https://courier.architanand.dev","hpke_private_key":"${key(hpke)}","hpke_key_id":"$keyId",""" +
            """"heartbeat_private_key":"${key(heartbeat)}","access":{"client_id":"made-up-id.access","client_secret":"$clientSecret"}}"""
        return "courier-source:1:" + Codec.b64urlEncode(json.toByteArray(Charsets.UTF_8))
    }
}
