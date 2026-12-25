package org.owntracks.android.ui.streetview

import android.location.Location
import java.io.File
import kotlin.math.cos
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class Pano(
    val id: String,
    val lat: Double,
    val lon: Double,
    val imageUrl: String?,
    val author: String?,
    val license: String?,
    val azimuth: Double,
    val is360: Boolean,
)

object PanoramaxClient {
  private const val BASE = "https://panoramax.openstreetmap.fr/api"

  @Volatile var http: OkHttpClient = OkHttpClient()

  /** Call once with cacheDir so preloaded pictures are reused from disk. */
  fun init(cacheDir: File) {
    http =
        OkHttpClient.Builder().cache(Cache(File(cacheDir, "pano"), 150L * 1024 * 1024)).build()
  }

  fun distance(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Float {
    val r = FloatArray(1)
    Location.distanceBetween(aLat, aLon, bLat, bLon, r)
    return r[0]
  }

  fun search(lat: Double, lon: Double, meters: Double = 40.0): List<Pano> {
    val dLat = meters / 111_000.0
    val dLon = dLat / cos(Math.toRadians(lat))
    val bbox = "${lon - dLon},${lat - dLat},${lon + dLon},${lat + dLat}"
    val req =
        Request.Builder()
            .url("$BASE/search?limit=50&bbox=$bbox")
            .header("User-Agent", "OwnMap")
            .build()
    val body = http.newCall(req).execute().use { it.body?.string() } ?: return emptyList()
    val feats = JSONObject(body).optJSONArray("features") ?: return emptyList()
    val out = ArrayList<Pano>()
    for (i in 0 until feats.length()) {
      val f = feats.getJSONObject(i)
      val xy = f.getJSONObject("geometry").getJSONArray("coordinates")
      val a = f.optJSONObject("assets")
      val p = f.optJSONObject("properties")
      out +=
          Pano(
              id = f.getString("id"),
              lat = xy.getDouble(1),
              lon = xy.getDouble(0),
              imageUrl =
                  a?.optJSONObject("sd")?.optString("href")
                      ?: a?.optJSONObject("thumb")?.optString("href"),
              author = p?.optString("geovisio:producer"),
              license = p?.optString("license"),
              azimuth = p?.optDouble("view:azimuth", 0.0) ?: 0.0,
              is360 =
                  p?.optJSONObject("pers:interior_orientation")?.optInt("field_of_view") == 360,
          )
    }
    return out
  }

  fun nearest(lat: Double, lon: Double, meters: Double = 40.0): Pano? =
      search(lat, lon, meters).minByOrNull { distance(lat, lon, it.lat, it.lon) }
}
