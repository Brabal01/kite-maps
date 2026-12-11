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
            assertTrue(old.signals.isEmpty(),
                "a signal record without direction/parent-way context cannot prove its approach")

            cache.add(
                emptyList(),
                listOf(RoadCamera(10, RoadCamera.Kind.SPEED, ll(50.902, -1.4001), maxspeedKmh = 50.0)),
                listOf(
                    Overpass.SignalNode(
                        11, ll(50.903, -1.400), RoadSignalKind.STOP_SIGN,
                        directionTag = "forward", stopAll = false,
                    ),
                    Overpass.SignalNode(
                        12, ll(50.903, -1.400), RoadSignalKind.STOP_SIGN,
                        directionTag = "backward", stopAll = false,
                    ),
                ),
                wayBearings = mapOf(11L to listOf(0.0), 12L to listOf(0.0)),
                wayLines = mapOf(
                    11L to listOf(listOf(ll(50.902, -1.400), ll(50.904, -1.400))),
                    12L to listOf(listOf(ll(50.902, -1.400), ll(50.904, -1.400))),
                ),
            )
            // A viewport refresh has no parent-way topology. It must not erase the exact-route
            // direction/parent evidence that makes signal 11 valid and 12 invalid for this line.
            cache.add(
                emptyList(),
                emptyList(),
                listOf(Overpass.SignalNode(11, ll(50.903, -1.400), RoadSignalKind.STOP_SIGN)),
            )
            cache.flush()
            val saved = assertNotNull(Json.obj(file.readBytes()))
            assertEquals(RoadCache.cameraSchema, saved["cameraSchema"].int())
            assertEquals(RoadCache.signalSchema, saved["signalSchema"].int())
            val cams = saved["cameras"].asMaps().orEmpty()
            assertEquals(listOf(10L), cams.mapNotNull { it["id"].long() })
            assertEquals(1, saved["ways"].asList()?.size)
            assertEquals(2, saved["signals"].asList()?.size)
            val warm = RoadCache(file.path).along(line)
            assertEquals(listOf("osm:node:11"), warm.signals.map { it.id },
                "a saved signal keeps the context its direction check needs")
            assertEquals(listOf(10L), cache.along(line).cameras.map { it.id })
        } finally {
            file.delete()
        }
    }

    @Test
    fun anExpiredSignalRecordIsDroppedAFreshOneIsKept() {
        val file = File.createTempFile("kite-road-cache-expiry-", ".json")
        try {
            val now = nowMillis()
            val expired = now - RoadCache.signalTtlMs - 1
            file.writeText(
                """
                {"signalSchema":2,"ways":[],"cameras":[],
                 "signals":[
                  {"id":11,"kind":"stop","lat":50.903,"lng":-1.400,"direction":"forward","bearings":[0.0],
                   "ways":[[[50.902,-1.400],[50.904,-1.400]]],"fetchedAt":$expired},
                  {"id":12,"kind":"stop","lat":50.903,"lng":-1.400,"direction":"forward","bearings":[0.0],
                   "ways":[[[50.902,-1.400],[50.904,-1.400]]],"fetchedAt":$now},
                  {"id":13,"kind":"stop","lat":50.903,"lng":-1.400,"direction":"forward","bearings":[0.0],
                   "ways":[[[50.902,-1.400],[50.904,-1.400]]]}
                 ]}
                """.trimIndent(),
            )
            val line = listOf(ll(50.899, -1.400), ll(50.906, -1.400))
            val warm = RoadCache(file.path).along(line)
            assertEquals(listOf("osm:node:12"), warm.signals.map { it.id },
                "expired and undated signal evidence is not served; fresh evidence with its topology is")
        } finally {
            file.delete()
        }
    }
}
