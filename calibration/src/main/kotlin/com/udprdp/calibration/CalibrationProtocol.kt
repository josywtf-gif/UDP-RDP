package com.udprdp.calibration

import com.udprdp.common.Wire
import org.json.JSONObject

object CalibrationProtocol {
    const val SCHEMA = 1
    const val FRAMES = 36
    const val MAX_STAGES = 8
    const val MAX_MS = 14_000L
    const val OPEN = "preflightOpen"
    const val PING = "preflightPing"
    const val REPORT = "preflightReport"
    const val CLOSE = "preflightClose"
    fun isMessage(type: String) = type == OPEN || type == PING || type == REPORT || type == CLOSE
    fun fields(nonce: String, seq: Int) = JSONObject().put("wire", Wire.VERSION)
        .put("calSchema", SCHEMA).put("nonce", nonce).put("seq", seq)
    fun valid(j: JSONObject) = j.optInt("wire") == Wire.VERSION &&
        j.optInt("calSchema") == SCHEMA && j.optString("nonce").length in 16..64 &&
        j.optString("session").length in 16..64
}
