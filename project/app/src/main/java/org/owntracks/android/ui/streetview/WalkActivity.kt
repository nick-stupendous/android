package org.owntracks.android.ui.streetview

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.view.Gravity
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response

class WalkActivity : AppCompatActivity(), SensorEventListener, LocationListener {
  private lateinit var web: WebView
  private lateinit var caption: TextView
  private val urls = ConcurrentHashMap<String, String>()
  private var current: Pano? = null
  private var lastSearch: Location? = null
  private var lastLoc: Location? = null
  private var searching = false
  private var pageReady = false
  private var heading = 0f
  private var lastPush = 0L

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    PanoramaxClient.init(cacheDir)

    web = WebView(this)
    web.settings.javaScriptEnabled = true
    web.webViewClient =
        object : WebViewClient() {
          override fun onPageFinished(view: WebView, url: String) {
            pageReady = true
          }

          override fun shouldInterceptRequest(
              view: WebView,
              req: WebResourceRequest,
          ): WebResourceResponse? {
            if (req.url.host != "pano.local") return null
            val real = urls[req.url.lastPathSegment] ?: return null
            return try {
              val resp =
                  PanoramaxClient.http
                      .newCall(Request.Builder().url(real).header("User-Agent", "OwnMap").build())
                      .execute()
              val body = resp.body ?: return null
              WebResourceResponse(
                  "image/jpeg",
                  null,
                  resp.code,
                  "OK",
                  mapOf("Access-Control-Allow-Origin" to "*"),
                  body.byteStream(),
              )
            } catch (e: Exception) {
              null
            }
          }
        }
    web.loadUrl("file:///android_asset/walk.html")

    caption =
        TextView(this).apply {
          setBackgroundColor(0x99000000.toInt())
          setTextColor(0xFFFFFFFF.toInt())
          setPadding(24, 12, 24, 12)
          gravity = Gravity.CENTER
          text = "Waiting for GPS…"
        }
    setContentView(
        FrameLayout(this).apply {
          addView(web, FrameLayout.LayoutParams(-1, -1))
          addView(caption, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
  }

  override fun onResume() {
    super.onResume()
    val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
    sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
      sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
    }
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED) {
      val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
      lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 3f, this)
    } else {
      caption.text = "Location permission needed (grant it in OpenTrack settings)."
    }
  }

  override fun onPause() {
    super.onPause()
    (getSystemService(Context.SENSOR_SERVICE) as SensorManager).unregisterListener(this)
    (getSystemService(Context.LOCATION_SERVICE) as LocationManager).removeUpdates(this)
  }

  override fun onDestroy() {
    web.destroy()
    super.onDestroy()
  }

  // ---- location ----
  override fun onLocationChanged(loc: Location) {
    lastLoc = loc
    val last = lastSearch
    if (searching || (last != null && current != null && last.distanceTo(loc) < 15f)) return
    searching = true
    lifecycleScope.launch {
      val list =
          withContext(Dispatchers.IO) {
            runCatching { PanoramaxClient.search(loc.latitude, loc.longitude, 40.0) }
                .getOrDefault(emptyList())
          }
      searching = false
      lastSearch = loc
      choose(list, loc)
    }
  }

  private fun choose(list: List<Pano>, loc: Location) {
    val ok = list.filter { it.is360 && it.imageUrl != null }
    val best =
        ok.minByOrNull { PanoramaxClient.distance(loc.latitude, loc.longitude, it.lat, it.lon) }
    if (best == null) {
      caption.text = "No 360° pictures within 40 m."
      return
    }
    val bestD = PanoramaxClient.distance(loc.latitude, loc.longitude, best.lat, best.lon)
    val cur = current
    if (cur != null) {
      val curD = PanoramaxClient.distance(loc.latitude, loc.longitude, cur.lat, cur.lon)
      if (curD <= bestD + 8f && curD <= 40f) return // hysteresis: don't flicker
    }
    show(best)
    // preload the two nearest pictures roughly ahead of us
    ok.filter { it.id != best.id }
        .filter {
          val t = Location("").apply { latitude = it.lat; longitude = it.lon }
          val diff = Math.abs(((loc.bearingTo(t) - heading + 540f) % 360f) - 180f)
          diff < 60f
        }
        .sortedBy { PanoramaxClient.distance(loc.latitude, loc.longitude, it.lat, it.lon) }
        .take(2)
        .forEach { p ->
          urls["${p.id}.jpg"] = p.imageUrl!!
          PanoramaxClient.http
              .newCall(Request.Builder().url(p.imageUrl).header("User-Agent", "OwnMap").build())
              .enqueue(
                  object : Callback {
                    override fun onFailure(call: Call, e: java.io.IOException) {}

                    override fun onResponse(call: Call, response: Response) {
                      response.close()
                    }
                  })
        }
  }

  private fun show(p: Pano) {
    current = p
    urls["${p.id}.jpg"] = p.imageUrl!!
    caption.text = "Panoramax · ${p.author ?: "unknown"} · ${p.license ?: ""}"
    if (pageReady) {
      web.evaluateJavascript("setPano('https://pano.local/${p.id}.jpg', ${yawFor(p)})", null)
    }
  }

  private fun yawFor(p: Pano): Float {
    var y = (heading - p.azimuth.toFloat()) % 360f
    if (y > 180f) y -= 360f
    if (y < -180f) y += 360f
    return y
  }

  // ---- compass ----
  private val rot = FloatArray(9)
  private val rotRemapped = FloatArray(9)
  private val ori = FloatArray(3)

  override fun onSensorChanged(e: SensorEvent) {
    SensorManager.getRotationMatrixFromVector(rot, e.values)
    // phone held upright, camera pointing where you look
    SensorManager.remapCoordinateSystem(
        rot, SensorManager.AXIS_X, SensorManager.AXIS_Z, rotRemapped)
    SensorManager.getOrientation(rotRemapped, ori)
    var az = Math.toDegrees(ori[0].toDouble()).toFloat()
    lastLoc?.let {
      az += GeomagneticField(
              it.latitude.toFloat(), it.longitude.toFloat(), it.altitude.toFloat(), it.time)
          .declination
    }
    az = (az + 360f) % 360f
    var d = az - heading
    if (d > 180f) d -= 360f
    if (d < -180f) d += 360f
    heading = (heading + 0.2f * d + 360f) % 360f // smoothing

    val now = System.currentTimeMillis()
    val cur = current
    if (pageReady && cur != null && now - lastPush > 80) {
      lastPush = now
      web.evaluateJavascript("setHeading(${yawFor(cur)})", null)
    }
  }

  override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}
