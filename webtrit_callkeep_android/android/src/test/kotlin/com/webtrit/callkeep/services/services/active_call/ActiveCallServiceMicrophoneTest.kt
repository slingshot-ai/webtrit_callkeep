package com.webtrit.callkeep.services.services.active_call

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.webtrit.callkeep.PCallkeepMicrophoneServiceStatus
import com.webtrit.callkeep.models.CallMetadata
import com.webtrit.callkeep.services.broadcaster.CallMediaEvent
import com.webtrit.callkeep.services.broadcaster.ConnectionEvent
import com.webtrit.callkeep.services.core.CallkeepCore
import com.webtrit.callkeep.services.core.ConnectionEventListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService

/**
 * Throws [SecurityException] for a typed promotion that includes the microphone type while
 * [rejectMicrophone] is set, as Android 14+ does for a promotion from the background.
 */
@Implements(Service::class)
class MicrophoneRejectingShadowService : ShadowService() {
    @Implementation
    override fun startForeground(
        id: Int,
        notification: Notification,
        foregroundServiceType: Int,
    ) {
        if (rejectMicrophone && foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0) {
            throw SecurityException("microphone type rejected in the background")
        }
        super.startForeground(id, notification, foregroundServiceType)
    }

    companion object {
        var rejectMicrophone = false
    }
}

/**
 * Tests that [ActiveCallService] reports to the main process what Android did with the
 * microphone type of each promotion, keeps the phone-call fallback when the type is rejected,
 * and can be promoted again on request.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], shadows = [MicrophoneRejectingShadowService::class])
class ActiveCallServiceMicrophoneTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val events = mutableListOf<Pair<String, PCallkeepMicrophoneServiceStatus>>()

    private val listener =
        object : ConnectionEventListener {
            override fun onConnectionEvent(
                event: ConnectionEvent,
                data: Bundle?,
            ) {
                if (event == CallMediaEvent.MicrophoneServiceStatusChanged) {
                    events += MicrophoneServiceStatusEvent.fromBundle(data)!!
                }
            }
        }

    private lateinit var controller: ServiceController<ActiveCallService>

    @Before
    fun setUp() {
        MicrophoneRejectingShadowService.rejectMicrophone = false
        shadowOf(context as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        controller = Robolectric.buildService(ActiveCallService::class.java).create()
        CallkeepCore.instance.addConnectionEventListener(listener)
    }

    @After
    fun tearDown() {
        CallkeepCore.instance.removeConnectionEventListener(listener)
        MicrophoneRejectingShadowService.rejectMicrophone = false
        controller.destroy()
    }

    private fun metadataIntent(vararg callIds: String): Intent =
        Intent(context, ActiveCallService::class.java).apply {
            putParcelableArrayListExtra(
                ActiveCallService.EXTRA_CALLS_METADATA,
                ArrayList<Bundle>(callIds.map { CallMetadata(callId = it).toBundle() }),
            )
        }

    private fun hasMicrophoneType(service: Service): Boolean = service.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0

    @Test
    fun `promotion with the microphone type reports granted for every call`() {
        val service = controller.get()

        service.onStartCommand(metadataIntent("call-1", "call-2"), 0, 1)

        assertTrue(hasMicrophoneType(service))
        assertEquals(
            listOf(
                "call-1" to PCallkeepMicrophoneServiceStatus.GRANTED,
                "call-2" to PCallkeepMicrophoneServiceStatus.GRANTED,
            ),
            events,
        )
    }

    @Test
    fun `rejected microphone type falls back to the phone-call type and reports rejected`() {
        MicrophoneRejectingShadowService.rejectMicrophone = true
        val service = controller.get()

        val result = service.onStartCommand(metadataIntent("call-1"), 0, 1)

        assertEquals(Service.START_STICKY, result)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL, service.foregroundServiceType)
        assertFalse("service must keep running", shadowOf(service).isStoppedBySelf)
        assertEquals(listOf("call-1" to PCallkeepMicrophoneServiceStatus.REJECTED), events)
    }

    @Test
    fun `missing microphone permission drops the type and reports missing permission`() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val service = controller.get()

        service.onStartCommand(metadataIntent("call-1"), 0, 1)

        assertFalse(hasMicrophoneType(service))
        assertEquals(listOf("call-1" to PCallkeepMicrophoneServiceStatus.MISSING_PERMISSION), events)
    }

    @Test
    fun `null-intent restart with a rejected type reports nothing and stops`() {
        MicrophoneRejectingShadowService.rejectMicrophone = true
        val service = controller.get()

        val result = service.onStartCommand(null, 0, 1)

        assertEquals(Service.START_NOT_STICKY, result)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `retry promotes again and reports the new outcome`() {
        MicrophoneRejectingShadowService.rejectMicrophone = true
        val service = controller.get()
        service.onStartCommand(metadataIntent("call-1"), 0, 1)
        MicrophoneRejectingShadowService.rejectMicrophone = false

        val status = ActiveCallService.retryMicrophoneService("call-1")

        assertEquals(PCallkeepMicrophoneServiceStatus.GRANTED, status)
        assertTrue(hasMicrophoneType(service))
        assertEquals(
            listOf(
                "call-1" to PCallkeepMicrophoneServiceStatus.REJECTED,
                "call-1" to PCallkeepMicrophoneServiceStatus.GRANTED,
            ),
            events,
        )
    }

    @Test
    fun `retry still rejected keeps the fallback`() {
        MicrophoneRejectingShadowService.rejectMicrophone = true
        val service = controller.get()
        service.onStartCommand(metadataIntent("call-1"), 0, 1)

        val status = retryCallMicrophoneService("call-1")

        assertEquals(PCallkeepMicrophoneServiceStatus.REJECTED, status)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL, service.foregroundServiceType)
    }

    @Test
    fun `retry for a call the service does not hold returns null`() {
        controller.get().onStartCommand(metadataIntent("call-1"), 0, 1)
        events.clear()

        assertNull(ActiveCallService.retryMicrophoneService("call-2"))
        assertTrue(events.isEmpty())
    }

    @Test
    fun `retry after the service is destroyed returns null`() {
        controller.get().onStartCommand(metadataIntent("call-1"), 0, 1)
        controller.destroy()

        assertNull(retryCallMicrophoneService("call-1"))
    }
}
