package com.localagent.research

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** Free, keyless public APIs. Each returns a short factual answer or null. */
interface Source { suspend fun answer(q: String): String? }

class WikipediaSource(private val http: PrivateHttp, private val lang: String = "en") : Source {
    override suspend fun answer(q: String): String? {
        val search = JSONObject(http.getText("https://$lang.wikipedia.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "query").addQueryParameter("list", "search")
            .addQueryParameter("srsearch", q).addQueryParameter("srlimit", "1")
            .addQueryParameter("format", "json").build()))
        val title = search.getJSONObject("query").getJSONArray("search").optJSONObject(0)?.getString("title") ?: return null
        val summary = JSONObject(http.getText("https://$lang.wikipedia.org/api/rest_v1/page/summary/".toHttpUrl().newBuilder()
            .addPathSegment(title.replace(' ', '_')).build()))
        return summary.optString("extract").takeIf { it.isNotBlank() }
    }
}

class DuckDuckGoSource(private val http: PrivateHttp) : Source {
    override suspend fun answer(q: String): String? {
        val o = JSONObject(http.getText("https://api.duckduckgo.com/".toHttpUrl().newBuilder()
            .addQueryParameter("q", q).addQueryParameter("format", "json")
            .addQueryParameter("no_html", "1").addQueryParameter("skip_disambig", "1").build()))
        return listOf(o.optString("Answer"), o.optString("AbstractText"), o.optString("Definition"))
            .firstOrNull { it.isNotBlank() }
    }
}

/** Weather by city name. The city is resolved on Open-Meteo's geocoder: no GPS coordinates leave the device. */
class WeatherSource(private val http: PrivateHttp, private val defaultCity: () -> String?) : Source {
    override suspend fun answer(q: String): String? {
        val city = Regex("(?i)\\b(?:in|at|for)\\s+([a-z .'-]{2,40})").find(q)?.groupValues?.get(1)?.trim()
            ?.removeSuffix(" today")?.removeSuffix(" tomorrow") ?: defaultCity() ?: return null
        val geo = JSONObject(http.getText("https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
            .addQueryParameter("name", city).addQueryParameter("count", "1").build()))
            .optJSONArray("results")?.optJSONObject(0) ?: return null
        val tomorrow = q.contains("tomorrow", true) || q.contains("kal", true)
        val url: HttpUrl = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
            .addQueryParameter("latitude", String.format(java.util.Locale.US, "%.2f", geo.getDouble("latitude")))       // city-level precision
            .addQueryParameter("longitude", String.format(java.util.Locale.US, "%.2f", geo.getDouble("longitude")))
            .addQueryParameter("current", "temperature_2m,weather_code")
            .addQueryParameter("daily", "temperature_2m_max,temperature_2m_min,precipitation_probability_max")
            .addQueryParameter("timezone", "auto").addQueryParameter("forecast_days", "2").build()
        val w = JSONObject(http.getText(url))
        val d = w.getJSONObject("daily"); val i = if (tomorrow) 1 else 0
        val hi = d.getJSONArray("temperature_2m_max").getDouble(i).toInt()
        val lo = d.getJSONArray("temperature_2m_min").getDouble(i).toInt()
        val rain = d.getJSONArray("precipitation_probability_max").optInt(i, 0)
        val name = geo.getString("name")
        return if (tomorrow) "Tomorrow in $name: $lo to $hi degrees, $rain% chance of rain."
        else "In $name it's ${w.getJSONObject("current").getDouble("temperature_2m").toInt()} degrees now, high $hi, $rain% chance of rain."
    }
}

class CurrencySource(private val http: PrivateHttp) : Source {
    private val re = Regex("(?i)(\\d+(?:\\.\\d+)?)?\\s*([a-z]{3})\\s+(?:to|in|into)\\s+([a-z]{3})")
    override suspend fun answer(q: String): String? {
        val m = re.find(q) ?: return null
        val amount = m.groupValues[1].ifEmpty { "1" }.toDouble()
        val from = m.groupValues[2].uppercase(); val to = m.groupValues[3].uppercase()
        val o = JSONObject(http.getText("https://api.frankfurter.app/latest".toHttpUrl().newBuilder()
            .addQueryParameter("amount", amount.toString()).addQueryParameter("from", from).addQueryParameter("to", to).build()))
        val v = o.getJSONObject("rates").optDouble(to, Double.NaN).takeIf { !it.isNaN() } ?: return null
        return "%s %s is %.2f %s (rate from %s).".format(amount.toString().removeSuffix(".0"), from, v, to, o.optString("date"))
    }
}
