package org.owntracks.android.net.hosted

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.SecureRandom
import org.json.JSONObject

/**
 * Keeps this device's Host identity in the app's no-backup folder, so the private keys are never
 * copied into a cloud or device backup. Created on first use.
 */
object HostedIdentityStore {
  private const val FILE = "hosted_identity.json"

  @Synchronized
  fun load(context: Context): HostedCrypto.Identity {
    val file = File(context.applicationContext.noBackupFilesDir, FILE)
    if (file.exists()) {
      runCatching { read(file) }.getOrNull()?.let { return it }
    }
    var id: Long
    val random = SecureRandom()
    do {
      id = random.nextLong() and Long.MAX_VALUE
    } while (id == 0L)
    val fresh = HostedCrypto.generateIdentity(id)
    check(HostedCrypto.selfTest(fresh)) { "encryption self-test failed" }
    write(file, fresh)
    return fresh
  }

  private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

  private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

  private fun write(file: File, id: HostedCrypto.Identity) {
    val tmp = File(file.parentFile, "$FILE.tmp")
    tmp.writeText(
        JSONObject()
            .put("user_id", id.userId)
            .put("kem_pub", b64(id.kemPublicDer))
            .put("kem_priv", b64(id.kemPrivateDer))
            .put("dsa_pub", b64(id.dsaPublicDer))
            .put("dsa_priv", b64(id.dsaPrivateDer))
            .toString())
    check(tmp.renameTo(file)) { "could not save identity" }
  }

  private fun read(file: File): HostedCrypto.Identity {
    val j = JSONObject(file.readText())
    return HostedCrypto.Identity(
        j.getLong("user_id"),
        unb64(j.getString("kem_pub")),
        unb64(j.getString("kem_priv")),
        unb64(j.getString("dsa_pub")),
        unb64(j.getString("dsa_priv")),
    )
  }
}
