package org.owntracks.android.ui.map.globe

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Base64
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.graphics.Insets
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.owntracks.android.R
import org.owntracks.android.data.waypoints.WaypointModel
import org.owntracks.android.databinding.GlobeMapFragmentBinding
import org.owntracks.android.location.LatLng
import org.owntracks.android.preferences.Preferences
import org.owntracks.android.support.ContactImageBindingAdapter
import org.owntracks.android.ui.map.MapFragment
import org.owntracks.android.ui.map.MapLayerStyle

/** 3D globe map (MapLibre GL JS in a WebView). Implements the same contract as OSMMapFragment. */
class GlobeMapFragment
internal constructor(
    preferences: Preferences,
    contactImageBindingAdapter: ContactImageBindingAdapter,
) : MapFragment<GlobeMapFragmentBinding>(contactImageBindingAdapter, preferences) {
  override val layout: Int
    get() = R.layout.globe_map_fragment

  private var webView: WebView? = null
  private var ready = false
  private val pending = ArrayList<String>()
  private val markerIds = mutableSetOf<String>()
  private val regionMap = linkedMapOf<Long, WaypointModel>()
  private var lastPadding: Insets? = null

  private fun run(js: String) {
    val web = webView
    if (ready && web != null) web.evaluateJavascript(js, null) else pending.add(js)
  }

  override fun onCreateView(
      inflater: LayoutInflater,
      container: ViewGroup?,
      savedInstanceState: Bundle?,
  ): View {
    val root = super.onCreateView(inflater, container, savedInstanceState)
    initMap()
    return root
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.currentLocation.collect { loc ->
          if (loc != null) {
            onLocationObserved.invoke(loc) { run("setMe(${loc.latitude},${loc.longitude})") }
          }
        }
      }
    }
  }

  override fun onDestroyView() {
    webView?.destroy()
    webView = null
    ready = false
    pending.clear()
    markerIds.clear()
    regionMap.clear()
    super.onDestroyView()
  }

  @SuppressLint("SetJavaScriptEnabled")
  override fun initMap() {
    val web = binding.globeWebView
    webView = web
    web.setBackgroundColor(0xFF0B1020.toInt())
    web.settings.javaScriptEnabled = true
    android.webkit.WebView.setWebContentsDebuggingEnabled(true)
    web.webChromeClient = object : android.webkit.WebChromeClient() {
      override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
        android.util.Log.e("OwnMapGlobe", "${m.message()} (${m.sourceId()}:${m.lineNumber()})")
        return true
      }
    }
    web.settings.domStorageEnabled = true
    web.addJavascriptInterface(Bridge(), "Android")
    web.webViewClient =
        object : WebViewClient() {
          override fun shouldInterceptRequest(
              view: WebView,
              request: WebResourceRequest,
          ): WebResourceResponse? {
            if (request.url.host != "globe.local") return null
            val path = request.url.path.orEmpty().trimStart('/')
            return try {
              val bytes = requireContext().assets.open("globe/$path").use { it.readBytes() }
              val mime =
                  when (path.substringAfterLast('.', "")) {
                    "html" -> "text/html"
                    "js", "mjs" -> "text/javascript"
                    "css" -> "text/css"
                    else -> "application/octet-stream"
                  }
              WebResourceResponse(
                  mime,
                  "utf-8",
                  200,
                  "OK",
                  mapOf("Access-Control-Allow-Origin" to "*"),
                  ByteArrayInputStream(bytes),
              )
            } catch (e: Exception) {
              WebResourceResponse(
                  "text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
          }
        }
    web.loadUrl("https://globe.local/globe.html")
  }

  private inner class Bridge {
    @JavascriptInterface
    fun onReady() {
      webView?.post {
        ready = true
        pending.forEach { webView?.evaluateJavascript(it, null) }
        pending.clear()
        lastPadding?.let(::applyPadding)
      }
    }

    @JavascriptInterface
    fun onMarkerClick(id: String) {
      webView?.post { this@GlobeMapFragment.onMarkerClicked(id) }
    }

    @JavascriptInterface
    fun onMapClick() {
      webView?.post { this@GlobeMapFragment.onMapClick() }
    }
  }

  override fun updateCamera(latLng: LatLng) {
    run("flyTo(${latLng.latitude.value},${latLng.longitude.value})")
  }

  override fun updateMarkerOnMap(id: String, latLng: LatLng, image: Bitmap) {
    markerIds.add(id)
    val small = Bitmap.createScaledBitmap(image, 96, 96, true)
    val out = ByteArrayOutputStream()
    small.compress(Bitmap.CompressFormat.PNG, 100, out)
    val data = "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    run(
        "setMarker(${JSONObject.quote(id)},${latLng.latitude.value},${latLng.longitude.value}," +
            "${JSONObject.quote(data)})")
  }

  override fun removeMarkerFromMap(id: String) {
    markerIds.remove(id)
    run("removeMarker(${JSONObject.quote(id)})")
  }

  override fun currentMarkersOnMap(): Set<String> = markerIds.toSet()

  override fun setMapViewportPadding(insets: Insets) {
    lastPadding = insets
    if (ready) applyPadding(insets)
  }

  private fun applyPadding(i: Insets) {
    val d = resources.displayMetrics.density
    run("setPadding(${i.top / d},${i.left / d},${i.right / d},${i.bottom / d})")
  }

  override fun reDrawRegions(regions: Set<WaypointModel>) {
    regionMap.clear()
    regions.forEach { regionMap[it.id] = it }
    pushRegions()
  }

  override fun addRegion(waypoint: WaypointModel) {
    regionMap[waypoint.id] = waypoint
    pushRegions()
  }

  override fun deleteRegion(waypoint: WaypointModel) {
    regionMap.remove(waypoint.id)
    pushRegions()
  }

  override fun updateRegion(waypoint: WaypointModel) {
    regionMap[waypoint.id] = waypoint
    pushRegions()
  }

  private fun pushRegions() {
    val features = JSONArray()
    regionMap.values.forEach { w ->
      val lat = w.geofenceLatitude.value
      val lon = w.geofenceLongitude.value
      val dLat = w.geofenceRadius.coerceAtLeast(1) / 111_320.0
      val dLon = dLat / cos(Math.toRadians(lat)).coerceAtLeast(0.01)
      val ring = JSONArray()
      for (i in 0..64) {
        val a = 2 * PI * i / 64
        ring.put(JSONArray().put(lon + dLon * cos(a)).put(lat + dLat * sin(a)))
      }
      features.put(
          JSONObject()
              .put("type", "Feature")
              .put(
                  "geometry",
                  JSONObject().put("type", "Polygon").put("coordinates", JSONArray().put(ring)))
              .put("properties", JSONObject().put("name", w.description)))
    }
    val fc = JSONObject().put("type", "FeatureCollection").put("features", features)
    val color = String.format("#%06X", 0xFFFFFF and getRegionColor())
    run("setRegions($fc,${JSONObject.quote(color)})")
  }

  override fun setMapLayerType(mapLayerStyle: MapLayerStyle) {
    val mode = if (mapLayerStyle == MapLayerStyle.OpenStreetMapWikimedia) "streets" else "hybrid"
    run("setStyleMode('$mode')")
  }
}
