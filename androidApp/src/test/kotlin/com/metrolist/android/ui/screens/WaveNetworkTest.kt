package com.metrolist.android.ui.screens

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class WaveNetworkTest {
    @After fun reset() {
        WaveNetwork.network(true,true)
        WaveNetwork.bridge(false,false)
    }

    @Test fun noNetworkBeatsCachedSuccess() {
        WaveNetwork.bridge(true,false)
        WaveNetwork.network(false,false)
        assertTrue(WaveNetwork.offline.value)
        WaveNetwork.network(true,false)
        assertTrue(WaveNetwork.offline.value)
    }

    @Test fun bridgeCanReachMusicWhenAndroidProbeIsBlocked() {
        WaveNetwork.network(true,false)
        assertTrue(WaveNetwork.offline.value)
        WaveNetwork.bridge(true,false)
        assertFalse(WaveNetwork.offline.value)
    }

    @Test fun failedBridgeOverridesWifiAndRecovers() {
        WaveNetwork.network(true,true)
        WaveNetwork.bridge(false,true)
        assertTrue(WaveNetwork.offline.value)
        WaveNetwork.bridge(true,false)
        assertFalse(WaveNetwork.offline.value)
        WaveNetwork.bridge(false,false)
        assertFalse(WaveNetwork.offline.value)
    }
}
