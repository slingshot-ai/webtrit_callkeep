package com.webtrit.callkeep.services.services.connection

import android.Manifest
import android.app.Application
import android.content.Context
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
import com.webtrit.callkeep.services.services.active_call.MicrophoneRejectingShadowService
import com.webtrit.callkeep.services.services.active_call.MicrophoneServiceStatusEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config

/**
 * Tests that [StandaloneCallService] reports the microphone outcome of the active-call promotion
 * of an answered call, keeps the phone-call fallback when the type is rejected, and can be
 * promoted again on request.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], shadows = [MicrophoneRejectingShadowService::class])
class StandaloneCallServiceMicrophoneTest {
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

    private lateinit var controller: ServiceController<StandaloneCallService>

    @Before
    fun setUp() {
        MicrophoneRejectingShadowService.rejectMicrophone = false
        shadowOf(context as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        controller = Robolectric.buildService(StandaloneCallService::class.java).create()
        CallkeepCore.instance.addConnectionEventListener(listener)
    }

    @After
    fun tearDown() {
        CallkeepCore.instance.removeConnectionEventListener(listener)
        MicrophoneRejectingShadowService.rejectMicrophone = false
        StandaloneCallService.callMetadataMap.clear()
        StandaloneCallService.answeredCallIds.clear()
        controller.destroy()
    }

    private fun answer(callId: String) {
        StandaloneCallService.callMetadataMap[callId] = CallMetadata(callId = callId)
        StandaloneCallService.answeredCallIds.add(callId)
    }

    @Test
    fun `rejected microphone type falls back to the phone-call type and reports rejected`() {
        MicrophoneRejectingShadowService.rejectMicrophone = true
        answer("call-1")

        val status = StandaloneCallService.retryMicrophoneService("call-1")

        assertEquals(PCallkeepMicrophoneServiceStatus.REJECTED, status)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL, controller.get().foregroundServiceType)
        assertEquals(listOf("call-1" to PCallkeepMicrophoneServiceStatus.REJECTED), events)
    }

    @Test
    fun `accepted microphone type reports granted`() {
        answer("call-1")

        val status = StandaloneCallService.retryMicrophoneService("call-1")

        assertEquals(PCallkeepMicrophoneServiceStatus.GRANTED, status)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            controller.get().foregroundServiceType,
        )
        assertEquals(listOf("call-1" to PCallkeepMicrophoneServiceStatus.GRANTED), events)
    }

    @Test
    fun `missing microphone permission reports missing permission`() {
        shadowOf(context as Application).denyPermissions(Manifest.permission.RECORD_AUDIO)
        answer("call-1")

        val status = StandaloneCallService.retryMicrophoneService("call-1")

        assertEquals(PCallkeepMicrophoneServiceStatus.MISSING_PERMISSION, status)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL, controller.get().foregroundServiceType)
    }

    @Test
    fun `retry for a call that is not answered returns null`() {
        StandaloneCallService.callMetadataMap["call-1"] = CallMetadata(callId = "call-1")

        assertNull(StandaloneCallService.retryMicrophoneService("call-1"))
        assertEquals(emptyList<Pair<String, PCallkeepMicrophoneServiceStatus>>(), events)
    }
}
