package io.theficos.ereader.di

import android.app.Application
import android.net.NetworkCapabilities
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class NetworkConnectionsTest {
    private fun network(internet: Boolean, mbps: Int = 0, id: Int = 1) =
        ShadowNetwork.newInstance(id) to ShadowNetworkCapabilities.newInstance().also {
            if (internet) shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            shadowOf(it).setLinkDownstreamBandwidthKbps(mbps * 1000)
        }

    @Test fun `a changing signal is one connection and a reconnect is another`() = runTest {
        val seen = flowOf(null, network(true, 10), network(true, 20), network(true, 30), null, network(true, 10))
        assertThat(seen.connections().count()).isEqualTo(2)
    }

    @Test fun `moving straight to another network is a new connection`() = runTest {
        assertThat(flowOf(network(true, id = 1), network(true, id = 2)).connections().count()).isEqualTo(2)
    }

    @Test fun `a network counts on arrival and again once it reaches the internet`() = runTest {
        assertThat(flowOf(null, network(false), network(false, 5)).connections().count()).isEqualTo(1)
        assertThat(flowOf(null, network(false), network(true)).connections().count()).isEqualTo(2)
    }
}
