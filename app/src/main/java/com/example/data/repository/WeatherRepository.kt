package com.example.data.repository

import com.example.model.DailyForecastItem
import com.example.model.WeatherInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class WeatherRepository(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    suspend fun fetchWeatherByCity(city: String): WeatherInfo = withContext(Dispatchers.IO) {
        val cleanCity = city.trim().ifBlank { "Tashkent" }
        val geoUrl = "https://geocoding-api.open-meteo.com/v1/search"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("name", cleanCity)
            .addQueryParameter("count", "1")
            .addQueryParameter("language", "en")
            .addQueryParameter("format", "json")
            .build()
            .toString()

        val geoResponse = executeGet(geoUrl)
        val geoJson = JSONObject(geoResponse)
        val results = geoJson.optJSONArray("results")
        if (results == null || results.length() == 0) {
            throw IOException("'$cleanCity' shahri topilmadi.")
        }
        val first = results.getJSONObject(0)
        val lat = first.getDouble("latitude")
        val lon = first.getDouble("longitude")
        val resolvedCity = first.optString("name", cleanCity)
        val country = first.optString("country").takeIf { it.isNotBlank() }

        fetchWeatherByCoordinates(lat, lon, resolvedCity, country)
    }

    suspend fun fetchWeatherByCoordinates(
        latitude: Double,
        longitude: Double,
        cityLabel: String = "Joriy joylashuv",
        country: String? = null,
    ): WeatherInfo = withContext(Dispatchers.IO) {
        val forecastUrl = "https://api.open-meteo.com/v1/forecast"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("latitude", latitude.toString())
            .addQueryParameter("longitude", longitude.toString())
            .addQueryParameter(
                "current",
                "temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m"
            )
            .addQueryParameter(
                "daily",
                "weather_code,temperature_2m_max,temperature_2m_min"
            )
            .addQueryParameter("timezone", "auto")
            .addQueryParameter("forecast_days", "4")
            .build()
            .toString()

        val json = JSONObject(executeGet(forecastUrl))
        val current = json.getJSONObject("current")
        val weatherCode = current.optInt("weather_code", 0)

        val dailyObj = json.optJSONObject("daily")
        val forecast = mutableListOf<DailyForecastItem>()
        if (dailyObj != null) {
            val dates = dailyObj.optJSONArray("time")
            val codes = dailyObj.optJSONArray("weather_code")
            val maxTemps = dailyObj.optJSONArray("temperature_2m_max")
            val minTemps = dailyObj.optJSONArray("temperature_2m_min")
            val count = dates?.length() ?: 0
            for (i in 0 until count) {
                val code = codes?.optInt(i, 0) ?: 0
                forecast.add(
                    DailyForecastItem(
                        date = dates?.optString(i).orEmpty(),
                        minTempC = minTemps?.optDouble(i, 0.0) ?: 0.0,
                        maxTempC = maxTemps?.optDouble(i, 0.0) ?: 0.0,
                        weatherCode = code,
                        conditionText = describeWmoCode(code),
                    )
                )
            }
        }

        WeatherInfo(
            cityName = cityLabel,
            country = country,
            temperatureC = current.optDouble("temperature_2m", 0.0),
            feelsLikeC = current.optDouble("apparent_temperature", 0.0),
            humidityPercent = current.optInt("relative_humidity_2m", 0),
            windKmh = current.optDouble("wind_speed_10m", 0.0),
            weatherCode = weatherCode,
            conditionText = describeWmoCode(weatherCode),
            dailyForecast = forecast,
        )
    }

    private fun executeGet(url: String): String {
        val request = Request.Builder().url(url).get().build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IOException("Ob-havo xizmati xatoligi: HTTP ${response.code}")
            }
            return body
        }
    }

    fun describeWmoCode(code: Int): String = when (code) {
        0 -> "Ochiq osmon"
        1 -> "Asosan ochiq"
        2 -> "Qisman bulutli"
        3 -> "Bulutli"
        45, 48 -> "Tuman"
        51, 53, 55 -> "Mayda yomg'ir"
        61, 63, 65 -> "Yomg'ir"
        66, 67 -> "Muzli yomg'ir"
        71, 73, 75, 77 -> "Qor"
        80, 81, 82 -> "Jala yomg'ir"
        85, 86 -> "Qor bo'roni"
        95, 96, 99 -> "Momaqaldiroq"
        else -> "O'zgaruvchan ob-havo"
    }
}
