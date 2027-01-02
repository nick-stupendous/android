package org.owntracks.android.net.hosted

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.SecureRandom
import org.json.JSONArray
import org.json.JSONObject

/**
 * One person you share with in Host mode. [outboundPairId] is the hidden secret sent to them.
 * [keyFp] is the SHA-256 of their public key bundle as it was when you compared security codes.
 */
data class HostedContact(
    val id: Long,
    val name: String,
    val outboundPairId: String,
    val addedAt: Long,
    val keyFp: String? = null,
    val verified: Boolean = false,
)

/** Stores your Host contacts in the app's no-backup folder. */
object HostedContactsStore {
  private const val FILE = "hosted_contacts.json"

  @Synchronized
  fun load(context: Context): List<HostedContact> {
    val file = File(context.applicationContext.noBackupFilesDir, FILE)
    if (!file.exists()) return emptyList()
    return runCatching {
          val arr = JSONArray(file.readText())
          List(arr.length()) {
            val o = arr.getJSONObject(it)
            HostedContact(
                o.getLong("id"),
                o.getString("name"),
                o.getString("pair"),
                o.optLong("added", 0L),
                o.optString("fp", "").ifEmpty { null },
                o.optBoolean("verified", false))
          }
        }
        .getOrDefault(emptyList())
  }

  /** False when this ID is already in the list. */
  @Synchronized
  fun add(context: Context, id: Long, name: String): Boolean {
    val all = load(context).toMutableList()
    if (all.any { it.id == id }) return false
    all += HostedContact(id, name, newPairId(), System.currentTimeMillis())
    save(context, all)
    return true
  }

  @Synchronized
  fun remove(context: Context, id: Long) {
    save(context, load(context).filter { it.id != id })
  }

  @Synchronized
  fun rename(context: Context, id: Long, name: String) {
    save(context, load(context).map { if (it.id == id) it.copy(name = name) else it })
  }

  @Synchronized
  fun setKey(context: Context, id: Long, fp: String, verified: Boolean) {
    save(
        context,
        load(context).map { if (it.id == id) it.copy(keyFp = fp, verified = verified) else it })
  }

  private fun save(context: Context, list: List<HostedContact>) {
    val file = File(context.applicationContext.noBackupFilesDir, FILE)
    val arr = JSONArray()
    list.forEach {
      val o =
          JSONObject()
              .put("id", it.id)
              .put("name", it.name)
              .put("pair", it.outboundPairId)
              .put("added", it.addedAt)
              .put("verified", it.verified)
      it.keyFp?.let { fp -> o.put("fp", fp) }
      arr.put(o)
    }
    val tmp = File(file.parentFile, "$FILE.tmp")
    tmp.writeText(arr.toString())
    check(tmp.renameTo(file)) { "could not save contacts" }
  }

  /** 16 random bytes, base64url without padding. Created once per person and never changed. */
  private fun newPairId(): String {
    val b = ByteArray(16)
    SecureRandom().nextBytes(b)
    return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
  }

  /** Strict base-26 decode (A=0 ... Z=25). Null for anything that isn't a valid positive ID. */
  fun decodeBase26(s: String): Long? {
    if (s.isEmpty() || s.length > 14) return null
    var acc = 0uL
    for (c in s) {
      if (c !in 'A'..'Z') return null
      val digit = (c.code - 65).toULong()
      if (acc > (ULong.MAX_VALUE - digit) / 26uL) return null
      acc = acc * 26uL + digit
    }
    if (acc == 0uL || acc > 9223372036854775807uL) return null
    return acc.toLong()
  }
}
