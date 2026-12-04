package com.webtrit.callkeep.services.services.active_call

import android.app.Notification
import android.app.Service
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import com.webtrit.callkeep.PCallkeepMicrophoneServiceStatus
import com.webtrit.callkeep.common.CallDataConst
import com.webtrit.callkeep.common.Log
import com.webtrit.callkeep.common.PermissionsHelper
import com.webtrit.callkeep.common.startForegroundServiceCompat
import com.webtrit.callkeep.services.broadcaster.CallMediaEvent
import com.webtrit.callkeep.services.core.CallkeepCore
import com.webtrit.callkeep.services.services.connection.StandaloneCallService

/**
 * Promotes the service of an active call to the foreground and tells which part of
 * [requestedTypes] Android accepted for the microphone.
 *
 * The microphone type is dropped when the RECORD_AUDIO permission is missing
 * ([PCallkeepMicrophoneServiceStatus.MISSING_PERMISSION]). On Android 14+ a promotion from the
 * background rejects the microphone type with [SecurityException]; the service then falls back
 * to [fallbackType] so it does not crash-loop, and the result is
 * [PCallkeepMicrophoneServiceStatus.REJECTED]. The camera type, when requested, is dropped with
 * it.
 */
internal fun Service.startCallForeground(
    notificationId: Int,
    notification: Notification,
    requestedTypes: Int?,
    fallbackType: Int?,
): PCallkeepMicrophoneServiceStatus {
    val microphoneType =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
    val microphoneRequested = requestedTypes != null && requestedTypes and microphoneType != 0
    val microphoneAllowed = microphoneRequested && PermissionsHelper(this).hasMicrophonePermission()
    val types = if (microphoneRequested && !microphoneAllowed) requestedTypes?.and(microphoneType.inv()) else requestedTypes

    return try {
        startForegroundServiceCompat(this, notificationId, notification, types)
        when {
            microphoneAllowed -> PCallkeepMicrophoneServiceStatus.GRANTED
            microphoneRequested -> PCallkeepMicrophoneServiceStatus.MISSING_PERMISSION
            else -> PCallkeepMicrophoneServiceStatus.NOT_REQUIRED
        }
    } catch (e: SecurityException) {
        Log.w(TAG, "startCallForeground: types $types rejected, falling back to $fallbackType", e)
        startForegroundServiceCompat(this, notificationId, notification, fallbackType)
        PCallkeepMicrophoneServiceStatus.REJECTED
    }
}

/**
 * Promotes whichever active-call service holds [callId] to the foreground again. Returns the
 * microphone outcome, or null when no running service holds [callId]. Must run on the main
 * thread.
 */
fun retryCallMicrophoneService(callId: String): PCallkeepMicrophoneServiceStatus? {
    Log.i(TAG, "retryCallMicrophoneService: callId=$callId")

    return ActiveCallService.retryMicrophoneService(callId)
        ?: StandaloneCallService.retryMicrophoneService(callId)
}

/**
 * Carries the microphone outcome of an active-call service promotion to the listeners of
 * [CallMediaEvent.MicrophoneServiceStatusChanged] in the main process, where both active-call
 * services run.
 */
internal object MicrophoneServiceStatusEvent {
    private const val TAG = "MicrophoneServiceStatusEvent"
    private const val EXTRA_STATUS = "microphoneServiceStatus"

    fun report(
        callId: String,
        status: PCallkeepMicrophoneServiceStatus,
    ) {
        Log.i(TAG, "report: callId=$callId status=$status")
        CallkeepCore.instance.notifyConnectionEvent(
            CallMediaEvent.MicrophoneServiceStatusChanged,
            Bundle().apply {
                putString(CallDataConst.CALL_ID, callId)
                putInt(EXTRA_STATUS, status.raw)
            },
        )
    }

    fun fromBundle(data: Bundle?): Pair<String, PCallkeepMicrophoneServiceStatus>? {
        val callId = data?.getString(CallDataConst.CALL_ID) ?: return null
        val status = PCallkeepMicrophoneServiceStatus.ofRaw(data.getInt(EXTRA_STATUS, -1)) ?: return null

        return callId to status
    }
}

private const val TAG = "CallMicrophoneService"
