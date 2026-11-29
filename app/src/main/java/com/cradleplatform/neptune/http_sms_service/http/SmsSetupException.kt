package com.cradleplatform.neptune.http_sms_service.http

import java.io.IOException

class SmsSetupException(val reason: Reason) : IOException(reason.name) {
    enum class Reason {
        MISSING_RELAY,
        MISSING_PERMISSION
    }
}
