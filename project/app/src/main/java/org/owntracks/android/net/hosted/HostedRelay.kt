package org.owntracks.android.net.hosted

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.owntracks.android.BuildConfig

/**
 * Client for the relay at wss://api.maproj.org/api/ws, following the operator's usage policy for
 * third-party apps: that one socket only, a User-Agent that names OwnMap and a real contact
 * address, the connection made directly from the phone, and only ciphertext and public keys ever
 * sent. The connection is open only while the People screen is.
 *
 * Frames (binary): SUB  = [0x01][u64 id][public bundle]   (subscribes and registers you)
 *                  GETKEY = [0x04][u64 id]
 *                  KEYRESP = [0x05][status][u64 id][bundle]   (status 0 none, 1 classic, 2 PQC)
 */
object HostedRelay {
  const val URL = "wss://api.maproj.org/api/ws"
  val USER_AGENT =
      "OwnMap/${BuildConfig.VERSION_NAME} (Android; +https://github.com/nick-stupendous/android; " +
          "contact: stupendous-nick@protonmail.com)"

  private const val OP_SUB: Byte = 0x01
  private const val OP_GETKEY: Byte = 0x04
  private const val OP_KEYRESP: Byte = 0x05

  enum class State {
    OFF,
    CONNECTING,
    CONNECTED
  }

  class KeyResult(val status: Int, val bundle: ByteArray?)

  @Volatile
  var state: State = State.OFF
    private set

  @Volatile var onState: (() -> Unit)? = null

  private val main = Handler(Looper.getMainLooper())
  private val client = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()
  private val pending = ConcurrentHashMap<Long, (KeyResult?) -> Unit>()
  private var socket: WebSocket? = null
  private var wanted = false
  private var backoff = 1000L
  private var bundle = ByteArray(0)
  private var userId = 0L

  @Synchronized
  fun start(identity: HostedCrypto.Identity) {
    userId = identity.userId
    bundle = identity.publicBundle
    if (wanted) return
    wanted = true
    backoff = 1000L
    connect()
  }

  @Synchronized
  fun stop() {
    wanted = false
    main.removeCallbacksAndMessages(null)
    socket?.close(1000, null)
    socket = null
    setState(State.OFF)
    failPending()
  }

  @Synchronized
  private fun connect() {
    if (!wanted || socket != null) return
    setState(State.CONNECTING)
    val req = Request.Builder().url(URL).header("User-Agent", USER_AGENT).build()
    socket =
        client.newWebSocket(
            req,
            object : WebSocketListener() {
              override fun onOpen(webSocket: WebSocket, response: Response) {
                val frame = ByteArray(9 + bundle.size)
                frame[0] = OP_SUB
                putU64(frame, 1, userId)
                bundle.copyInto(frame, 9)
                webSocket.send(frame.toByteString())
                backoff = 1000L
                setState(State.CONNECTED)
              }

              override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                handle(bytes)
              }

              override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                dropped(webSocket)
              }

              override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                dropped(webSocket)
              }
            })
  }

  private fun dropped(ws: WebSocket) {
    synchronized(this) {
      if (socket === ws) socket = null
    }
    setState(State.OFF)
    failPending()
    if (wanted) {
      main.postDelayed({ connect() }, backoff)
      backoff = minOf(backoff * 2, 15_000L)
    }
  }

  /** Asks the relay for [target]'s public key. [onResult] runs on the main thread; null = no answer. */
  fun lookupKey(target: Long, onResult: (KeyResult?) -> Unit) {
    val ws = socket
    if (ws == null || state != State.CONNECTED) {
      main.post { onResult(null) }
      return
    }
    pending[target] = { r -> main.post { onResult(r) } }
    val req = ByteArray(9)
    req[0] = OP_GETKEY
    putU64(req, 1, target)
    ws.send(req.toByteString())
    main.postDelayed({ pending.remove(target)?.invoke(null) }, 5_000L)
  }

  private fun handle(bytes: ByteString) {
    if (bytes.size < 10 || bytes[0] != OP_KEYRESP) return
    val status = bytes[1].toInt()
    var target = 0L
    for (i in 0 until 8) target = (target shl 8) or (bytes[2 + i].toLong() and 0xFF)
    val b = if (bytes.size > 10) bytes.substring(10).toByteArray() else null
    pending.remove(target)?.invoke(KeyResult(status, b))
  }

  private fun failPending() {
    val all = pending.keys.toList()
    all.forEach { pending.remove(it)?.invoke(null) }
  }

  private fun setState(s: State) {
    state = s
    main.post { onState?.invoke() }
  }

  private fun putU64(dst: ByteArray, off: Int, v: Long) {
    for (i in 0 until 8) dst[off + i] = (v ushr (56 - 8 * i)).toByte()
  }
}
