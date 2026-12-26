package org.owntracks.android.ui.map

import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import org.owntracks.android.net.hosted.HostedCrypto
import org.owntracks.android.net.hosted.HostedIdentityStore
import android.location.Location
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

/** Person / Location / Link menu. */
object HostSpeedDial {
  fun show(activity: AppCompatActivity, viewModel: MapViewModel) {
    AlertDialog.Builder(activity)
        .setItems(arrayOf("Person", "Location", "Link")) { _, which ->
          when (which) {
            0 -> person(activity, viewModel)
            1 -> withLocation(activity, viewModel) { place(activity, viewModel, it) }
            else -> withLocation(activity, viewModel) { link(activity, it) }
          }
        }
        .show()
  }

  private fun toast(activity: AppCompatActivity, text: String) =
      Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()

  private fun withLocation(
      activity: AppCompatActivity,
      viewModel: MapViewModel,
      then: (Location) -> Unit,
  ) {
    val here = viewModel.currentLocation.value
    if (here == null) toast(activity, "Waiting for your location. Try again shortly.")
    else then(here)
  }

  private fun person(activity: AppCompatActivity, viewModel: MapViewModel) {
    val identity = runCatching { HostedIdentityStore.load(activity) }
    val idText = identity.getOrNull()?.let { HostedCrypto.encodeBase26(it.userId) }
    val works = identity.getOrNull()?.let { HostedCrypto.selfTest(it) } ?: false
    val hasContact = viewModel.currentContact.value != null
    val message =
        if (idText != null) {
          "Your ID:\n$idText\n\nEncryption self-test: ${if (works) "passed" else "FAILED"}"
        } else {
          "Could not create your keys: ${identity.exceptionOrNull()}"
        }
    AlertDialog.Builder(activity)
        .setTitle("Person")
        .setMessage(message)
        .setPositiveButton("Copy ID") { _, _ ->
          if (idText != null) {
            val clip = activity.getSystemService(ClipboardManager::class.java)
            clip.setPrimaryClip(ClipData.newPlainText("OwnMap ID", idText))
            toast(activity, "ID copied")
          }
        }
        .apply {
          if (hasContact) {
            setNeutralButton("Request location") { _, _ ->
              viewModel.sendLocationRequestToCurrentContact()
            }
          }
        }
        .setNegativeButton("People") { _, _ ->
          activity.startActivity(
              Intent(activity, org.owntracks.android.ui.hosted.HostedPeopleActivity::class.java))
        }
        .show()
  }

  private fun place(activity: AppCompatActivity, viewModel: MapViewModel, here: Location) {
    val name = EditText(activity).apply { hint = "Name" }
    val radius =
        EditText(activity).apply {
          hint = "Radius (metres)"
          inputType = InputType.TYPE_CLASS_NUMBER
          setText("100")
        }
    val box =
        LinearLayout(activity).apply {
          orientation = LinearLayout.VERTICAL
          setPadding(48, 16, 48, 0)
          addView(name)
          addView(radius)
        }
    AlertDialog.Builder(activity)
        .setTitle("Location")
        .setView(box)
        .setPositiveButton("Save") { _, _ ->
          val title = name.text.toString().trim()
          val metres = radius.text.toString().toIntOrNull() ?: 0
          if (title.isEmpty() || metres <= 0) {
            toast(activity, "Not saved: enter a name and a radius.")
          } else {
            viewModel.saveRegion(title, metres, here)
            toast(activity, "Saved $title")
          }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun link(activity: AppCompatActivity, here: Location) {
    val lat = here.latitude
    val lon = here.longitude
    val send =
        Intent(Intent.ACTION_SEND).apply {
          type = "text/plain"
          putExtra(
              Intent.EXTRA_TEXT,
              "My location: https://www.openstreetmap.org/?mlat=$lat&mlon=$lon#map=17/$lat/$lon")
        }
    activity.startActivity(Intent.createChooser(send, "Share location"))
  }
}
