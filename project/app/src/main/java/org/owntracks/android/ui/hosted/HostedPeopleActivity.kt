package org.owntracks.android.ui.hosted

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.owntracks.android.net.hosted.HostedContact
import org.owntracks.android.net.hosted.HostedContactsStore
import org.owntracks.android.net.hosted.HostedCrypto
import org.owntracks.android.net.hosted.HostedIdentityStore
import org.owntracks.android.net.hosted.HostedRelay

/** The people you share with in Host mode: add, invite, verify their key, rename, remove. */
class HostedPeopleActivity : AppCompatActivity() {
  private lateinit var list: LinearLayout
  private lateinit var relayView: TextView
  private var myId = ""

  private fun px(v: Int) = (v * resources.displayMetrics.density).toInt()

  private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    title = "People"
    myId =
        runCatching { HostedCrypto.encodeBase26(HostedIdentityStore.load(this).userId) }
            .getOrDefault("")

    val idView =
        TextView(this).apply {
          text = if (myId.isNotEmpty()) "Your ID: $myId" else "Could not create your ID"
          textSize = 16f
          setTextIsSelectable(true)
          setPadding(px(16), px(12), px(16), px(0))
        }
    relayView =
        TextView(this).apply {
          textSize = 13f
          alpha = 0.7f
          setPadding(px(16), px(0), px(16), px(4))
        }
    val actions =
        LinearLayout(this).apply {
          orientation = LinearLayout.HORIZONTAL
          setPadding(px(12), px(4), px(12), px(8))
        }
    fun action(label: String, onClick: () -> Unit) =
        Button(this).apply {
          text = label
          setOnClickListener { onClick() }
        }
    val weight = { LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) }
    actions.addView(action("Share invite") { shareInvite() }, weight())
    actions.addView(action("Add by ID") { addDialog(null) }, weight())

    list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val scroll = ScrollView(this).apply { addView(list) }
    val root =
        LinearLayout(this).apply {
          orientation = LinearLayout.VERTICAL
          addView(idView)
          addView(relayView)
          addView(actions)
          addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    setContentView(root)
    ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
      val b =
          insets.getInsets(
              WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
      v.setPadding(b.left, if (supportActionBar != null) 0 else b.top, b.right, b.bottom)
      insets
    }
    supportActionBar?.setDisplayHomeAsUpEnabled(true)
    handle(intent)
  }

  override fun onStart() {
    super.onStart()
    HostedRelay.onState = { runOnUiThread { showRelay() } }
    runCatching { HostedRelay.start(HostedIdentityStore.load(this)) }
    showRelay()
  }

  override fun onStop() {
    HostedRelay.onState = null
    HostedRelay.stop()
    super.onStop()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handle(intent)
  }

  override fun onResume() {
    super.onResume()
    refresh()
  }

  override fun onSupportNavigateUp(): Boolean {
    finish()
    return true
  }

  private fun showRelay() {
    relayView.text =
        when (HostedRelay.state) {
          HostedRelay.State.CONNECTED -> "Relay: connected"
          HostedRelay.State.CONNECTING -> "Relay: connecting…"
          HostedRelay.State.OFF -> "Relay: not connected"
        }
  }

  /** ownmap://add/<ID> opens the add dialog with the ID filled in. */
  private fun handle(i: Intent?) {
    val uri = i?.data ?: return
    if (uri.scheme != "ownmap" || uri.host != "add") return
    val id = uri.lastPathSegment?.uppercase() ?: return
    i.data = null
    addDialog(id)
  }

  private fun refresh() {
    list.removeAllViews()
    val people = HostedContactsStore.load(this)
    if (people.isEmpty()) {
      list.addView(
          TextView(this).apply {
            text = "No one yet. Share an invite, or add someone by their ID."
            setPadding(px(16), px(16), px(16), px(16))
          })
      return
    }
    people.forEach { list.addView(row(it)) }
  }

  private fun row(p: HostedContact): View =
      LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(16), px(12), px(16), px(12))
        isClickable = true
        addView(
            TextView(context).apply {
              text = p.name
              textSize = 18f
            })
        addView(
            TextView(context).apply {
              val state = if (p.verified) "key verified" else "key not checked yet"
              text = "ID ${HostedCrypto.encodeBase26(p.id)} · $state"
              textSize = 13f
              alpha = 0.7f
            })
        setOnClickListener { options(p) }
      }

  private fun options(p: HostedContact) {
    AlertDialog.Builder(this)
        .setTitle(p.name)
        .setItems(arrayOf("Verify key", "Rename", "Copy ID", "Remove")) { _, which ->
          when (which) {
            0 -> verify(p)
            1 -> renameDialog(p)
            2 -> {
              getSystemService(ClipboardManager::class.java)
                  .setPrimaryClip(
                      ClipData.newPlainText("OwnMap ID", HostedCrypto.encodeBase26(p.id)))
              toast("ID copied")
            }
            else -> confirmRemove(p)
          }
        }
        .show()
  }

  /** Fetches their key from the relay and shows a security code to compare. */
  private fun verify(p: HostedContact) {
    if (HostedRelay.state != HostedRelay.State.CONNECTED) {
      toast("Not connected to the relay yet. Try again in a moment.")
      return
    }
    toast("Checking…")
    HostedRelay.lookupKey(p.id) { r ->
      val bundle = r?.bundle
      when {
        r == null -> toast("No answer from the relay.")
        r.status == 2 && bundle != null -> showCode(p, bundle)
        r.status == 1 -> toast("${p.name}'s app is too old. They need to update it.")
        else -> toast("${p.name} isn't on the relay yet. They need to open their app once.")
      }
    }
  }

  private fun showCode(p: HostedContact, theirs: ByteArray) {
    val mine = HostedIdentityStore.load(this).publicBundle
    val code = HostedCrypto.securityCode(mine, theirs)
    val fp = HostedCrypto.sha256Hex(theirs)
    val changed = p.keyFp != null && p.keyFp != fp
    val warning =
        if (changed) {
          "WARNING: ${p.name}'s key has changed since you last checked it. " +
              "Do not trust it unless you compare codes again.\n\n"
        } else {
          ""
        }
    AlertDialog.Builder(this)
        .setTitle("Security code")
        .setMessage(
            warning +
                code +
                "\n\nAsk ${p.name} to open the same screen. If their code is identical, " +
                "tap \"Codes match\".")
        .setPositiveButton("Codes match") { _, _ ->
          HostedContactsStore.setKey(this, p.id, fp, true)
          refresh()
        }
        .setNegativeButton("Different") { _, _ ->
          HostedContactsStore.setKey(this, p.id, fp, false)
          refresh()
          toast("Don't share with this person until you have sorted this out.")
        }
        .setNeutralButton("Later", null)
        .show()
  }

  private fun renameDialog(p: HostedContact) {
    val name = EditText(this).apply { setText(p.name) }
    AlertDialog.Builder(this)
        .setTitle("Rename")
        .setView(
            LinearLayout(this).apply {
              setPadding(px(24), px(8), px(24), 0)
              addView(name, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, -2))
            })
        .setPositiveButton("Save") { _, _ ->
          val n = name.text.toString().trim()
          if (n.isNotEmpty()) {
            HostedContactsStore.rename(this, p.id, n)
            refresh()
          }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun confirmRemove(p: HostedContact) {
    AlertDialog.Builder(this)
        .setTitle("Remove ${p.name}?")
        .setMessage("You will stop sharing with this person. They stay able to add you again.")
        .setPositiveButton("Remove") { _, _ ->
          HostedContactsStore.remove(this, p.id)
          refresh()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun addDialog(prefill: String?) {
    val id =
        EditText(this).apply {
          hint = "Their ID (letters A to Z)"
          inputType =
              InputType.TYPE_CLASS_TEXT or
                  InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                  InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
          setText(prefill ?: "")
        }
    val name =
        EditText(this).apply {
          hint = "Name"
          inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
    val box =
        LinearLayout(this).apply {
          orientation = LinearLayout.VERTICAL
          setPadding(px(24), px(8), px(24), 0)
          addView(id)
          addView(name)
        }
    AlertDialog.Builder(this)
        .setTitle("Add person")
        .setView(box)
        .setPositiveButton("Add") { _, _ ->
          val parsed = HostedContactsStore.decodeBase26(id.text.toString().trim().uppercase())
          val nm = name.text.toString().trim()
          val mine = runCatching { HostedIdentityStore.load(this).userId }.getOrNull()
          when {
            parsed == null -> toast("That ID isn't valid. It is letters A to Z only.")
            parsed == mine -> toast("That is your own ID.")
            nm.isEmpty() -> toast("Enter a name.")
            !HostedContactsStore.add(this, parsed, nm) -> toast("Already added.")
            else -> {
              toast("Added $nm")
              refresh()
            }
          }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun shareInvite() {
    if (myId.isEmpty()) {
      toast("Your ID isn't ready.")
      return
    }
    val send =
        Intent(Intent.ACTION_SEND).apply {
          type = "text/plain"
          putExtra(
              Intent.EXTRA_TEXT,
              "Join me on OwnMap: $INVITE_BASE#id=$myId\n\nOr add my ID in OwnMap: $myId")
        }
    startActivity(Intent.createChooser(send, "Share invite"))
  }

  companion object {
    const val INVITE_BASE = "https://nick-stupendous.github.io/ownmap/join/"
  }
}
