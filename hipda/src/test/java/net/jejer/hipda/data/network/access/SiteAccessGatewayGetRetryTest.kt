package net.jejer.hipda.data.network.access

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import net.jejer.hipda.data.network.ChallengeDetector
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Test

class SiteAccessGatewayGetRetryTest {

    private fun gateway(client: OkHttpClient): SiteAccessGateway = SiteAccessGateway(
        client = client,
        detector = ChallengeDetector(),
        solver = ChallengeSolver { SolveResult.Cancelled },
        clock = System::currentTimeMillis,
        gatewayScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        solveTimeout = 5.seconds,
    )

    @Test
    fun getTimeoutRetriesOnceAndSucceeds() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
            server.enqueue(MockResponse.Builder().code(200).body("recovered").build())
            gateway(OkHttpClient.Builder().build()).execute(
                request = Request.Builder().url(server.url("/forum/viewthread.php?tid=1")).get().build(),
                timeout = 0.4.seconds,
            ).use { response ->
                assertEquals(200, response.code)
                assertEquals("recovered", response.body.string())
            }
            assertEquals(2, server.requestCount)
        } finally {
            server.close()
        }
    }
}
