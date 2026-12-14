package app.kite.core

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs
import kotlin.math.roundToInt

/** G12 freshness/completeness of a route-weather answer. */
enum class RouteWeatherStatus { COMPLETE, PARTIAL, OUT_OF_HORIZON, UNAVAILABLE }

/** Weather hazards worth surfacing along the route (never a bare colour/icon alone). */
enum class WeatherHazard { RAIN, SNOW, FOG, ICE, STORM, HIGH_WIND }

/** One sampled route point with its exact ETA and forecast values (null when unavailable). */
data class RouteWeatherCheckpoint(
    val point: LatLng,
    val etaMillis: Long,
    val temperatureC: Double? = null,
    val precipitationProbability: Int? = null,
    val weatherCode: Int? = null,
    val windSpeedKmh: Double? = null,
    val label: String = "",
    val hazards: Set<WeatherHazard> = emptySet(),
)

/** A sampled route point before the forecast lands. */
data class RouteWeatherPoint(
    val point: LatLng,
    val offsetSeconds: Double,
    val etaMillis: Long,
)

data class RouteWeather(
    val checkpoints: List<RouteWeatherCheckpoint>,
    val fetchedAtMillis: Long,
    val status: RouteWeatherStatus,
    val routeId: String = "",
) {
    fun ageMinutes(nowMillis: Long): Long = ((nowMillis - fetchedAtMillis) / 60_000L).coerceAtLeast(0L)
}

object RouteWeatherPolicy {
    const val ATTRIBUTION = "Open-Meteo · CC BY 4.0"
    const val HORIZON_MS = 7L * 24 * 60 * 60 * 1000
    const val LONG_ROUTE_KM = 40.0
    const val VERY_LONG_ROUTE_KM = 250.0

    /**
     * 2 checkpoints on short routes (start, destination); 3 on routes ≥40km (midpoint);
     * 4 on very long routes (thirds). ETAs are exact: departure + offset×1000.
     */
    fun checkpoints(
        routeLine: List<LatLng>,
        departureMillis: Long,
        routeDurationSeconds: Double,
    ): List<RouteWeatherPoint> {
        if (routeLine.size < 2) return emptyList()
        val totalMeters = Geo.length(routeLine)
        val fractions = when {
            totalMeters >= VERY_LONG_ROUTE_KM * 1000.0 -> listOf(0.0, 1.0 / 3.0, 2.0 / 3.0, 1.0)
            totalMeters >= LONG_ROUTE_KM * 1000.0 -> listOf(0.0, 0.5, 1.0)
            else -> listOf(0.0, 1.0)
        }
        val cum = Geo.cumulative(routeLine)
        return fractions.map { fraction ->
            val offset = routeDurationSeconds * fraction
            RouteWeatherPoint(
                point = Geo.point(routeLine, totalMeters * fraction, cum),
                offsetSeconds = offset,
                etaMillis = departureMillis + (offset * 1000).toLong(),
            )
        }
    }

    fun beyondHorizon(etaMillis: Long, fetchedAtMillis: Long): Boolean =
        etaMillis - fetchedAtMillis > HORIZON_MS

    /**
     * Weather cache bucket: "leave now" departures bucket to 5-minute windows so
     * repeated frameRoute() calls within the freshness window reuse one fetch.
     */
    fun cacheBucketKey(routeId: String, departureMillis: Long): String =
        "$routeId@${departureMillis / 300_000L}"

    fun hazardsFor(weatherCode: Int?, windSpeedKmh: Double?, precipitationProbability: Int?): Set<WeatherHazard> {
        val out = mutableSetOf<WeatherHazard>()
        when (weatherCode) {
            45, 48 -> out += WeatherHazard.FOG
            51, 53, 55, 61, 63, 65, 80, 81, 82 -> out += WeatherHazard.RAIN
            56, 57, 66, 67 -> {
                out += WeatherHazard.RAIN
                out += WeatherHazard.ICE
            }
            71, 73, 75, 77, 85, 86 -> out += WeatherHazard.SNOW
            95, 96, 99 -> out += WeatherHazard.STORM
        }
        if (windSpeedKmh != null && windSpeedKmh >= 50.0) out += WeatherHazard.HIGH_WIND
        return out
    }

    fun hazardLabel(hazard: WeatherHazard, czech: Boolean): String = when (hazard) {
        WeatherHazard.RAIN -> if (czech) "Déšť" else "Rain"
        WeatherHazard.SNOW -> if (czech) "Sníh" else "Snow"
        WeatherHazard.FOG -> if (czech) "Mlha" else "Fog"
        WeatherHazard.ICE -> if (czech) "Námraza" else "Ice"
        WeatherHazard.STORM -> if (czech) "Bouřka" else "Storm"
        WeatherHazard.HIGH_WIND -> if (czech) "Silný vítr" else "High wind"
    }

    /** WMO weather-code labels (EN/CZ); unknown codes stay honestly generic. */
    fun wmoLabel(code: Int?, czech: Boolean): String = when (code) {
        0 -> if (czech) "Jasno" else "Clear sky"
        1 -> if (czech) "Převážně jasno" else "Mainly clear"
        2 -> if (czech) "Polojasno" else "Partly cloudy"
        3 -> if (czech) "Zataženo" else "Overcast"
        45, 48 -> if (czech) "Mlha" else "Fog"
        51, 53, 55 -> if (czech) "Mrholení" else "Drizzle"
        56, 57 -> if (czech) "Mrznoucí mrholení" else "Freezing drizzle"
        61, 63, 65 -> if (czech) "Déšť" else "Rain"
        66, 67 -> if (czech) "Mrznoucí déšť" else "Freezing rain"
        71, 73, 75, 77 -> if (czech) "Sněžení" else "Snowfall"
        80, 81, 82 -> if (czech) "Přeháňky" else "Rain showers"
        85, 86 -> if (czech) "Sněhové přeháňky" else "Snow showers"
        95 -> if (czech) "Bouřka" else "Thunderstorm"
        96, 99 -> if (czech) "Bouřka s kroupami" else "Thunderstorm with hail"
        null -> if (czech) "Počasí nedostupné" else "Weather unavailable"
        else -> if (czech) "Počasí $code" else "Weather $code"
    }

    fun formatTemperature(celsius: Double, metric: Boolean): String =
        if (metric) {
            "${celsius.roundToInt()} °C"
        } else {
            "${(celsius * 9.0 / 5.0 + 32.0).roundToInt()} °F"
        }

    fun statusText(status: RouteWeatherStatus, czech: Boolean): String = when (status) {
        RouteWeatherStatus.COMPLETE -> if (czech) "Počasí na trase" else "Route weather"
        RouteWeatherStatus.PARTIAL -> if (czech) "Částečná předpověď" else "Partial forecast"
        RouteWeatherStatus.OUT_OF_HORIZON -> if (czech) "Cesta je za více než 7 dní" else "Trip is more than 7 days out"
        RouteWeatherStatus.UNAVAILABLE -> if (czech) "Počasí na trase nedostupné" else "Route weather unavailable"
    }
}

/** One Open-Meteo hourly forecast, aligned arrays in GMT. */
data class HourlyForecast(
    val timesMillis: List<Long>,
    val temperatureC: List<Double?> = emptyList(),
    val precipitationProbability: List<Int?> = emptyList(),
    val weatherCode: List<Int?> = emptyList(),
    val windSpeedKmh: List<Double?> = emptyList(),
) {
    fun nearestIndex(etaMillis: Long): Int? {
        if (timesMillis.isEmpty()) return null
        var best = 0
        var bestDiff = Long.MAX_VALUE
        timesMillis.forEachIndexed { index, time ->
            val diff = abs(time - etaMillis)
            if (diff < bestDiff) {
                bestDiff = diff
                best = index
            }
        }
        return best
    }

    fun at(index: Int): HourlyValues = HourlyValues(
        temperatureC = temperatureC.getOrNull(index),
        precipitationProbability = precipitationProbability.getOrNull(index),
        weatherCode = weatherCode.getOrNull(index),
        windSpeedKmh = windSpeedKmh.getOrNull(index),
    )

    data class HourlyValues(
        val temperatureC: Double?,
        val precipitationProbability: Int?,
        val weatherCode: Int?,
        val windSpeedKmh: Double?,
    )
}

/**
 * Real Open-Meteo client (CC BY 4.0, global, no key): hourly temperature, precipitation
 * probability, WMO weather code and 10m wind in GMT, matched to each checkpoint's ETA.
 */
object RouteWeatherClient {
    const val BASE = "https://api.open-meteo.com/v1/forecast"
    private val client = Http.client(20)

    suspend fun fetch(
        points: List<RouteWeatherPoint>,
        czech: Boolean,
        fetchedAtMillis: Long = nowMillis(),
        get: suspend (String) -> ByteArray? = { url ->
            Http.getOrNull(url, client = client)?.takeIf { it.code == 200 }?.body
        },
    ): RouteWeather {
        if (points.isEmpty()) return RouteWeather(emptyList(), fetchedAtMillis, RouteWeatherStatus.UNAVAILABLE)
        val withinHorizon = points.filter { !RouteWeatherPolicy.beyondHorizon(it.etaMillis, fetchedAtMillis) }
        if (withinHorizon.isEmpty()) {
            return RouteWeather(emptyList(), fetchedAtMillis, RouteWeatherStatus.OUT_OF_HORIZON)
        }
        val results = coroutineScope {
            withinHorizon.map { point ->
                async {
                    val data = runCatching { get(forecastUrl(point.point)) }.getOrNull()
                    val values = data?.let { parseHourlyForecast(it, point.etaMillis) }
                    point to values
                }
            }.map { it.await() }
        }
        val checkpoints = results.mapNotNull { (point, values) ->
            values ?: return@mapNotNull null
            RouteWeatherCheckpoint(
                point = point.point,
                etaMillis = point.etaMillis,
                temperatureC = values.temperatureC,
                precipitationProbability = values.precipitationProbability,
                weatherCode = values.weatherCode,
                windSpeedKmh = values.windSpeedKmh,
                label = RouteWeatherPolicy.wmoLabel(values.weatherCode, czech),
                hazards = RouteWeatherPolicy.hazardsFor(
                    values.weatherCode, values.windSpeedKmh, values.precipitationProbability,
                ),
            )
        }
        val status = when {
            checkpoints.isEmpty() -> RouteWeatherStatus.UNAVAILABLE
            checkpoints.size < points.size -> RouteWeatherStatus.PARTIAL
            else -> RouteWeatherStatus.COMPLETE
        }
        return RouteWeather(checkpoints, fetchedAtMillis, status)
    }

    fun forecastUrl(point: LatLng): String =
        "$BASE?latitude=${point.lat}&longitude=${point.lng}" +
            "&hourly=temperature_2m,precipitation_probability,weather_code,wind_speed_10m" +
            "&timezone=GMT&forecast_days=16"

    /** Pure parser: nearest hour to [etaMillis] wins; missing arrays stay null per field. */
    fun parseHourlyForecast(data: ByteArray, etaMillis: Long): HourlyForecast.HourlyValues? {
        val hourly = Json.obj(data)?.get("hourly").asMap() ?: return null
        val times = hourly["time"].asList()?.mapNotNull { (it as? String)?.let(::isoHourToEpochMillis) }
            ?: return null
        val forecast = HourlyForecast(
            timesMillis = times,
            temperatureC = hourly["temperature_2m"].asDoublesOrNulls(),
            precipitationProbability = hourly["precipitation_probability"].asIntsOrNulls(),
            weatherCode = hourly["weather_code"].asIntsOrNulls(),
            windSpeedKmh = hourly["wind_speed_10m"].asDoublesOrNulls(),
        )
        val index = forecast.nearestIndex(etaMillis) ?: return null
        return forecast.at(index)
    }

    /** "2026-12-14T13:00" (GMT) → epoch millis via the civil-calendar math in TripHistory. */
    internal fun isoHourToEpochMillis(text: String): Long? {
        val date = text.substringBefore('T')
        val time = text.substringAfter('T', "")
        val d = date.split('-').mapNotNull { it.toLongOrNull() }
        if (d.size != 3) return null
        val t = time.split(':').map { it.toLongOrNull() ?: 0L }
        val days = TripStatisticsCalculator.daysFromCivil(d[0], d[1], d[2])
        val hours = t.getOrElse(0) { 0L }
        val minutes = t.getOrElse(1) { 0L }
        val seconds = t.getOrElse(2) { 0L }
        return days * 86_400_000L + hours * 3_600_000L + minutes * 60_000L + seconds * 1000L
    }

    private fun Any?.asDoublesOrNulls(): List<Double?> =
        (this as? List<*>)?.map { (it as? Number)?.toDouble() }.orEmpty()

    private fun Any?.asIntsOrNulls(): List<Int?> =
        (this as? List<*>)?.map { (it as? Number)?.toInt() }.orEmpty()
}
