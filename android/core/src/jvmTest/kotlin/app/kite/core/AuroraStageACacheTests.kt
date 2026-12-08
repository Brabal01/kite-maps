package app.kite.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The old RoadCache had no classification version: every camera-shaped record in it was trusted,
 * including the railway signals that caused the Olomouc Hodolany/Holická false cameras. The first
 * load of such a file must drop the camera list (ways and signals stay), force a fresh answer and
 * rewrite the file with positive classification.
 */
class AuroraStageACacheTests {
    private fun ll(lat: Double, lng: Double) = LatLng(lat, lng)

    @Test
    fun anOldCameraListIsDiscardedAndTheNextAnswerIsSaved() {
        val file = File.createTempFile("kite-road-cache-", ".json")
        try {
            file.writeText(
                """
                {"ways":[{"id":7,"kmh":50,"line":[[50.900,-1.400],[50.905,-1.400]]}],
                 "cameras":[{"id":3,"kind":"speed","lat":50.902,"lng":-1.4001}],
                 "signals":[{"id":9,"kind":"traffic_signals","lat":50.903,"lng":-1.400}]}
                """.trimIndent(),
            )
            val cache = RoadCache(file.path)
            val line = listOf(ll(50.899, -1.400), ll(50.906, -1.400))
            val old = cache.along(line)
            assertTrue(old.cameras.isEmpty(), "old unverifiable cameras must not be shown")
            assertEquals(listOf(7L), old.ways.map { it.id })
            assertEquals(1, old.signals.size)

            cache.add(
                emptyList(),
                listOf(RoadCamera(10, RoadCamera.Kind.SPEED, ll(50.902, -1.4001), maxspeedKmh = 50.0)),
                emptyList(),
            )
            cache.flush()
            val saved = assertNotNull(Json.obj(file.readBytes()))
            assertEquals(RoadCache.cameraSchema, saved["cameraSchema"].int())
            val cams = saved["cameras"].asMaps().orEmpty()
            assertEquals(listOf(10L), cams.mapNotNull { it["id"].long() })
            assertEquals(1, saved["ways"].asList()?.size)
            assertEquals(1, saved["signals"].asList()?.size)
            assertEquals(listOf(10L), cache.along(line).cameras.map { it.id })
        } finally {
            file.delete()
        }
    }
}
