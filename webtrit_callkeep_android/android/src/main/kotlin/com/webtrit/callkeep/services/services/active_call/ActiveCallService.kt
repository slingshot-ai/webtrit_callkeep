package com.webtrit.callkeep.services.services.active_call

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import com.webtrit.callkeep.PCallkeepMicrophoneServiceStatus
import com.webtrit.callkeep.common.AssetCacheManager
import com.webtrit.callkeep.common.ContextHolder
import com.webtrit.callkeep.common.Log
import com.webtrit.callkeep.common.PermissionsHelper
import com.webtrit.callkeep.common.parcelableArrayList
import com.webtrit.callkeep.models.CallMetadata
import com.webtrit.callkeep.models.NotificationAction
import com.webtrit.callkeep.notifications.ActiveCallNotificationBuilder
import com.webtrit.callkeep.services.core.CallkeepCore
import com.webtrit.callkeep.services.services.incoming_call.IncomingCallService

class ActiveCallService : Service() {
    private val activeCallNotificationBuilder = ActiveCallNotificationBuilder()
    private var callsMetadata = mutableListOf<CallMetadata>()

    override fun onCreate() {
        super.onCreate()
        ContextHolder.init(applicationContext)
        AssetCacheManager.init(applicationContext)
        Log.initFromContext(applicationContext)
        running = this
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        // Handle the hangup action from the notification
        if (NotificationAction.Decline.action == intent?.action) {
            hungUpCall(intent.extras?.let(CallMetadata::fromBundleOrNull), startId)

            return START_NOT_STICKY
        }

        callsMetadata =
            intent
                ?.parcelableArrayList<Bundle>(EXTRA_CALLS_METADATA)
                ?.map { CallMetadata.fromBundle(it) }
                ?.toMutableList() ?: mutableListOf()

        activeCallNotificationBuilder.setCallsMetaData(callsMetadata)

        // startForeground must be called even when there are no calls to show: the service may
        // have been (re)started as foreground and skipping the promotion would kill the process
        // with ForegroundServiceDidNotStartInTimeException.
        //
        // On Android 14+ the MICROPHONE type is rejected with SecurityException when the
        // promotion happens from the background - the START_STICKY restart after a process
        // kill, or a call connected while the app is in the background. The promotion falls back
        // to the phone-call type (not while-in-use restricted) so it, and the empty-metadata
        // guard below, run instead of crash-looping the restart.
        val microphoneStatus = promoteToForeground()

        if (callsMetadata.isEmpty()) {
            // Empty metadata means a START_STICKY restart delivered a null intent after the
            // process was killed. The NotificationManager static list of active calls lives in
            // the :callkeep_core process and died with it, so nothing will ever stop this
            // orphaned instance - an ongoing notification left here would be undismissable
            // until the user force-stops the app.
            //
            // A call leg may have survived in :callkeep_core (Telecom keeps that process alive
            // via its own binding), and this restart is the last signal the main process gets
            // about it: tear the connection services down so the device is not left stuck in a
            // zombie Telecom call with no UI to end it. Must run before stopForeground - while
            // this service is still foreground the startService toward the connection services
            // is exempt from background-start restrictions.
            Log.w(TAG, "onStartCommand: no calls metadata (null-intent restart), tearing down and stopping self")
            tearDownAndStop(startId)
            return START_NOT_STICKY
        }

        reportMicrophoneStatus(microphoneStatus)

        // The call now has a notification of its own, so the one that announced it as incoming
        // has nothing left to say. Until this point it had to stay: it is what keeps the
        // incoming-call service in the foreground, and there was nothing else describing the
        // call. Letting go of it here is what stops the user seeing the call twice while the
        // app finishes starting.
        IncomingCallService.notifyActiveCallVisible(this)

        return START_STICKY
    }

    private fun promoteToForeground(): PCallkeepMicrophoneServiceStatus =
        startCallForeground(
            ActiveCallNotificationBuilder.NOTIFICATION_ID,
            activeCallNotificationBuilder.build(),
            getForegroundServiceTypes(callsMetadata),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL,
        )

    private fun reportMicrophoneStatus(status: PCallkeepMicrophoneServiceStatus) {
        callsMetadata.forEach { MicrophoneServiceStatusEvent.report(it.callId, status) }
    }

    private fun retryMicrophoneService(callId: String): PCallkeepMicrophoneServiceStatus? {
        if (callsMetadata.none { it.callId == callId }) {
            return null
        }

        val status = promoteToForeground()
        reportMicrophoneStatus(status)

        return status
    }

    private fun hungUpCall(
        intentMetadata: CallMetadata?,
        startId: Int,
    ) {
        // The Decline PendingIntent carries the tapped call's bundle in its extras. When the tap
        // creates a fresh service instance (process death cleared callsMetadata), that is the
        // only way left to hang up the specific call instead of tearing everything down.
        val call = callsMetadata.firstOrNull() ?: intentMetadata
        if (call != null) {
            CallkeepCore.instance.startHungUpCall(call)
        } else {
            // Hang up tapped on a notification with no known calls (re-posted by a null-intent
            // restart).
            Log.w(TAG, "hungUpCall: no calls metadata, tearing down and stopping self")
            tearDownAndStop(startId)
        }
    }

    // Tears down the connection services (a call leg may have survived in :callkeep_core),
    // removes the notification and stops this instance. tearDownService only tears down the
    // connection services and does not stop this one, so the notification has to be removed
    // here. stopSelf(startId), not stopSelf(): a newer start with real metadata may already
    // be queued behind the current command (the recovering app re-posting its call list), and
    // an unconditional stop would cancel it together with its foreground notification.
    private fun tearDownAndStop(startId: Int) {
        CallkeepCore.instance.tearDownService()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun getForegroundServiceTypes(callsMetadata: List<CallMetadata>): Int? =
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                val hasVideo = callsMetadata.any { it.hasVideo ?: false }
                val hasCameraPermission = PermissionsHelper(this).hasCameraPermission()
                // CRITICAL: Always request the MICROPHONE type (startCallForeground drops it when
                // the permission is missing). Do NOT condition this on 'audioDevice' or output
                // state. Strict OS implementations (e.g., Samsung OneUI) will block microphone
                // access when the screen is off if this type is missing, even for active calls.
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE

                if (hasVideo && hasCameraPermission) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                }

                types
            }

            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
            }

            else -> {
                null
            }
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (running === this) {
            running = null
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        // Intent extra carrying the ArrayList<Bundle> of active calls; the writing side is
        // NotificationManager.upsertActiveCallsService.
        const val EXTRA_CALLS_METADATA = "metadata"

        private const val TAG = "ActiveCallService"

        @Volatile
        private var running: ActiveCallService? = null

        /**
         * Promotes the running service to the foreground again, for example once the app is back
         * in the foreground after Android rejected the microphone type. Reports the outcome for
         * every call of the service and returns it, or returns null when no running service
         * holds [callId]. Must run on the main thread.
         */
        fun retryMicrophoneService(callId: String): PCallkeepMicrophoneServiceStatus? = running?.retryMicrophoneService(callId)
    }
}
