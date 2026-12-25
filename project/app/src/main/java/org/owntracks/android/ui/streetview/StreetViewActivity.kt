package org.owntracks.android.ui.streetview

import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

class StreetViewActivity : AppCompatActivity() {
  private val http = OkHttpClient()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val lat = intent.getDoubleExtra(EXTRA_LAT, 0.0)
    val lon = intent.getDoubleExtra(EXTRA_LON, 0.0)

    val image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
    val caption = TextView(this).apply {
      gravity = Gravity.CENTER
      setPadding(24, 16, 24, 16)
      text = "Loading…"
    }
    setContentView(
        LinearLayout(this).apply {
          orientation = LinearLayout.VERTICAL
          addView(image, LinearLayout.LayoutParams(-1, 0, 1f))
          addView(caption, LinearLayout.LayoutParams(-1, -2))
        })

    lifecycleScope.launch {
      val result =
          withContext(Dispatchers.IO) {
            runCatching {
              val pano = PanoramaxClient.nearest(lat, lon) ?: return@runCatching null
              val url = pano.imageUrl ?: return@runCatching null
              val bytes =
                  http.newCall(Request.Builder().url(url).header("User-Agent", "OwnMap").build())
                      .execute()
                      .use { it.body?.bytes() }
              pano to bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
          }
      val (pano, bmp) = result.getOrNull() ?: (null to null)
      if (pano != null && bmp != null) {
        image.setImageBitmap(bmp)
        caption.text = "Panoramax · ${pano.author ?: "unknown"} · ${pano.license ?: "CC-BY-SA"}"
      } else {
        caption.text = "No street-level pictures nearby (Panoramax)."
      }
    }
  }

  companion object {
    const val EXTRA_LAT = "lat"
    const val EXTRA_LON = "lon"
  }
}
