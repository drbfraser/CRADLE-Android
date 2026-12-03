package com.cradleplatform.neptune.http_sms_service.http

import java.io.IOException

class SmsSetupException(val reason: Reason) : IOException(reason.message) {
    enum class Reason(val message: String) {
        MISSING_RELAY("Select a Relay phone number in Settings, then try again. Your draft was kept."),
        MISSING_PERMISSION(
            "Allow SMS permissions for CRADLE in your device settings, then try again. Your draft was kept."
        )
    }
}
