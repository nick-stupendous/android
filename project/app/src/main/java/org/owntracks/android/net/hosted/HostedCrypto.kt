package org.owntracks.android.net.hosted

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.generators.MLDSAKeyPairGenerator
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLDSAKeyGenerationParameters
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.util.PrivateKeyFactory
import org.bouncycastle.crypto.util.PrivateKeyInfoFactory
import org.bouncycastle.crypto.util.PublicKeyFactory
import org.bouncycastle.crypto.util.SubjectPublicKeyInfoFactory

/**
 * Post-quantum primitives for Host mode (ML-KEM-768 + ML-DSA-65 + AES-256-GCM), written from the
 * published wire format description, using the BouncyCastle lightweight API.
 *
 * Public bundle: [4-byte big-endian kemLen][kem public key, X.509 DER][dsa public key, X.509 DER].
 * Sealed message: [4-byte big-endian encapLen][encapsulation][12-byte IV][AES-GCM ciphertext+tag],
 * with AES key = SHA-256(00 00 00 01 || ML-KEM shared secret).
 */
object HostedCrypto {
  private val random = SecureRandom()
  private const val IV_LEN = 12
  private const val TAG_BITS = 128

  class Identity(
      val userId: Long,
      val kemPublicDer: ByteArray,
      val kemPrivateDer: ByteArray,
      val dsaPublicDer: ByteArray,
      val dsaPrivateDer: ByteArray,
  ) {
    val publicBundle: ByteArray
      get() = lenPrefix(kemPublicDer, dsaPublicDer)
  }

  fun generateIdentity(userId: Long): Identity {
    val kemGen = MLKEMKeyPairGenerator()
    kemGen.init(MLKEMKeyGenerationParameters(random, MLKEMParameters.ml_kem_768))
    val kem = kemGen.generateKeyPair()
    val dsaGen = MLDSAKeyPairGenerator()
    dsaGen.init(MLDSAKeyGenerationParameters(random, MLDSAParameters.ml_dsa_65))
    val dsa = dsaGen.generateKeyPair()
    return Identity(
        userId,
        SubjectPublicKeyInfoFactory.createSubjectPublicKeyInfo(kem.public).encoded,
        PrivateKeyInfoFactory.createPrivateKeyInfo(kem.private).encoded,
        SubjectPublicKeyInfoFactory.createSubjectPublicKeyInfo(dsa.public).encoded,
        PrivateKeyInfoFactory.createPrivateKeyInfo(dsa.private).encoded,
    )
  }

  fun encryptTo(recipientBundle: ByteArray, plaintext: ByteArray): ByteArray {
    val (kemDer, _) = unLenPrefix(recipientBundle)
    val pub = PublicKeyFactory.createKey(kemDer) as MLKEMPublicKeyParameters
    val sw = MLKEMGenerator(random).generateEncapsulated(pub)
    val z = sw.secret
    try {
      return lenPrefix(sw.encapsulation, aesEncrypt(kdf(z), plaintext))
    } finally {
      z.fill(0)
    }
  }

  fun decrypt(kemPrivateDer: ByteArray, data: ByteArray): ByteArray {
    val (encap, sealed) = unLenPrefix(data)
    val priv = PrivateKeyFactory.createKey(kemPrivateDer) as MLKEMPrivateKeyParameters
    val z = MLKEMExtractor(priv).extractSecret(encap)
    try {
      return aesDecrypt(kdf(z), sealed)
    } finally {
      z.fill(0)
    }
  }

  /** Encrypts a probe to our own bundle and decrypts it again. True means the crypto works here. */
  fun selfTest(id: Identity): Boolean =
      runCatching {
            val probe = "ownmap-selftest".toByteArray()
            decrypt(id.kemPrivateDer, encryptTo(id.publicBundle, probe)).contentEquals(probe)
          }
          .getOrDefault(false)

  private fun kdf(z: ByteArray): ByteArray =
      MessageDigest.getInstance("SHA-256").digest(byteArrayOf(0, 0, 0, 1) + z)

  private fun aesEncrypt(key: ByteArray, plaintext: ByteArray): ByteArray {
    val iv = ByteArray(IV_LEN).also { random.nextBytes(it) }
    val c = Cipher.getInstance("AES/GCM/NoPadding")
    c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
    return iv + c.doFinal(plaintext)
  }

  private fun aesDecrypt(key: ByteArray, data: ByteArray): ByteArray {
    require(data.size >= IV_LEN + TAG_BITS / 8) { "ciphertext too short" }
    val c = Cipher.getInstance("AES/GCM/NoPadding")
    c.init(
        Cipher.DECRYPT_MODE,
        SecretKeySpec(key, "AES"),
        GCMParameterSpec(TAG_BITS, data.copyOfRange(0, IV_LEN)))
    return c.doFinal(data.copyOfRange(IV_LEN, data.size))
  }

  fun lenPrefix(a: ByteArray, b: ByteArray): ByteArray {
    val out = ByteArray(4 + a.size + b.size)
    out[0] = (a.size ushr 24).toByte()
    out[1] = (a.size ushr 16).toByte()
    out[2] = (a.size ushr 8).toByte()
    out[3] = a.size.toByte()
    a.copyInto(out, 4)
    b.copyInto(out, 4 + a.size)
    return out
  }

  fun unLenPrefix(x: ByteArray): Pair<ByteArray, ByteArray> {
    require(x.size >= 4) { "length-prefixed data too short" }
    val len =
        ((x[0].toInt() and 0xFF) shl 24) or
            ((x[1].toInt() and 0xFF) shl 16) or
            ((x[2].toInt() and 0xFF) shl 8) or
            (x[3].toInt() and 0xFF)
    require(len >= 0 && len <= x.size - 4) { "bad length prefix" }
    return x.copyOfRange(4, 4 + len) to x.copyOfRange(4 + len, x.size)
  }

  private fun sha256(x: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(x)

  fun sha256Hex(x: ByteArray): String = sha256(x).joinToString("") { "%02x".format(it) }

  private fun compareBytes(a: ByteArray, b: ByteArray): Int {
    for (i in 0 until minOf(a.size, b.size)) {
      val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
      if (d != 0) return d
    }
    return a.size - b.size
  }

  /**
   * A 30-digit code both phones compute identically from the two public bundles: SHA-256 of each,
   * the two digests joined in sorted order, hashed 4000 more times, then six groups of five digits.
   */
  fun securityCode(mine: ByteArray, theirs: ByteArray): String {
    val a = sha256(mine)
    val b = sha256(theirs)
    var h = if (compareBytes(a, b) <= 0) a + b else b + a
    repeat(4000) { h = sha256(h) }
    val sb = StringBuilder()
    for (g in 0 until 6) {
      var v = 0L
      for (j in 0 until 5) v = (v shl 8) or (h[g * 5 + j].toLong() and 0xFF)
      if (g > 0) sb.append(' ')
      sb.append((v % 100000L).toString().padStart(5, '0'))
    }
    return sb.toString()
  }

  /** IDs are shown as uppercase base 26 (A=0 ... Z=25), most significant digit first. */
  fun encodeBase26(id: Long): String {
    var rest = id.toULong()
    val sb = StringBuilder()
    while (rest > 0uL) {
      sb.insert(0, ((rest % 26uL) + 65uL).toInt().toChar())
      rest /= 26uL
    }
    return sb.toString()
  }
}
