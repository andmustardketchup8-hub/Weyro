package app.veyro.quest

import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.UUID

class MainActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var codeInput: EditText
    private lateinit var statusText: TextView
    private lateinit var connectButton: Button
    private lateinit var acceptButton: Button
    private lateinit var declineButton: Button
    private lateinit var videoView: ImageView
    private lateinit var mainPanel: LinearLayout
    @Volatile private var worker: Thread? = null
    @Volatile private var serverBase: String? = null
    @Volatile private var clientId: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
             View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
             View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)

        val root = FrameLayout(this).apply { setBackgroundColor(0xFF080D18.toInt()) }
        videoView = ImageView(this).apply {
            visibility = View.GONE
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFF000000.toInt())
        }
        root.addView(videoView, FrameLayout.LayoutParams(-1, -1))

        mainPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(34), dp(24), dp(34), dp(24))
        }
        val title = TextView(this).apply {
            text = "VEYRO VR"
            textSize = 32f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "Connect to your Windows PC"
            textSize = 16f
            setTextColor(0xFFB8C3D8.toInt())
            gravity = Gravity.CENTER
        }
        codeInput = EditText(this).apply {
            hint = "6-digit pairing code"
            inputType = InputType.TYPE_CLASS_NUMBER
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8B96AA.toInt())
            gravity = Gravity.CENTER
            textSize = 23f
            filters = arrayOf(InputFilter.LengthFilter(6))
            setSingleLine(true)
        }
        connectButton = Button(this).apply {
            text = "CONNECT TO PC"
            setOnClickListener { beginConnection() }
        }
        statusText = TextView(this).apply {
            text = "Start Pairing in the Windows app, then enter its code here."
            textSize = 15f
            setTextColor(0xFFD0D9E8.toInt())
            gravity = Gravity.CENTER
        }
        acceptButton = Button(this).apply {
            text = "ACCEPT & VIEW"
            visibility = View.GONE
            setOnClickListener { submitConsent(true) }
        }
        declineButton = Button(this).apply {
            text = "DECLINE"
            visibility = View.GONE
            setOnClickListener { submitConsent(false) }
        }

        mainPanel.addView(title, LinearLayout.LayoutParams(-1, -2))
        mainPanel.addView(subtitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        mainPanel.addView(codeInput, LinearLayout.LayoutParams(dp(430), dp(72)).apply { topMargin = dp(30) })
        mainPanel.addView(connectButton, LinearLayout.LayoutParams(dp(330), dp(64)).apply { topMargin = dp(14) })
        mainPanel.addView(statusText, LinearLayout.LayoutParams(dp(600), -2).apply { topMargin = dp(20) })
        mainPanel.addView(acceptButton, LinearLayout.LayoutParams(dp(330), dp(62)).apply { topMargin = dp(18) })
        mainPanel.addView(declineButton, LinearLayout.LayoutParams(dp(330), dp(56)).apply { topMargin = dp(8) })
        root.addView(mainPanel, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        setContentView(root)
    }

    private fun beginConnection() {
        val code = codeInput.text.toString().trim()
        if (code.length != 6) {
            statusText.text = "Enter the complete six-digit code."
            return
        }
        worker?.interrupt()
        clientId = UUID.randomUUID().toString()
        connectButton.isEnabled = false
        acceptButton.visibility = View.GONE
        declineButton.visibility = View.GONE
        statusText.text = "Finding your PC on the Wi-Fi network..."
        worker = Thread {
            try {
                val base = discoverPc(code)
                serverBase = base
                val pairResult = JSONObject(httpGet(base + "/pair?code=" + code + "&client=" + clientId))
                if (!pairResult.optBoolean("ok", false)) throw IOException("The PC rejected the pairing code.")
                updateStatus("Pairing request sent. Approve this headset on the Windows PC.")
                while (!Thread.currentThread().isInterrupted) {
                    val state = JSONObject(httpGet(base + "/state?client=" + clientId)).optString("state", "disconnected")
                    when (state) {
                        "pending" -> updateStatus("Waiting for you to approve this headset on the PC.")
                        "paired" -> updateStatus("PC approved. Waiting for Start Sharing on the PC.")
                        "offer" -> showViewingPrompt()
                        "streaming" -> {
                            mainHandler.post {
                                mainPanel.visibility = View.GONE
                                videoView.visibility = View.VISIBLE
                            }
                            streamMjpeg(base + "/stream?client=" + clientId)
                            mainHandler.post {
                                videoView.visibility = View.GONE
                                mainPanel.visibility = View.VISIBLE
                                codeInput.visibility = View.VISIBLE
                                connectButton.visibility = View.VISIBLE
                                statusText.visibility = View.VISIBLE
                            }
                            updateStatus("The stream ended. Connect again to restart.")
                            break
                        }
                        "declined" -> {
                            updateStatus("The viewing request was declined.")
                            break
                        }
                        else -> {
                            updateStatus("The PC connection was lost. Check both devices and try again.")
                            break
                        }
                    }
                    Thread.sleep(850)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                updateStatus("Could not connect: " + (e.message ?: "Check Wi-Fi and the pairing code."))
            } finally {
                mainHandler.post {
                    connectButton.isEnabled = true
                    acceptButton.visibility = View.GONE
                    declineButton.visibility = View.GONE
                }
            }
        }.apply { name = "VeyroConnection"; start() }
    }

    private fun showViewingPrompt() {
        mainHandler.post {
            statusText.text = "Your PC is ready to share its screen. Accept to view it in the headset."
            acceptButton.isEnabled = true
            declineButton.isEnabled = true
            acceptButton.visibility = View.VISIBLE
            declineButton.visibility = View.VISIBLE
        }
    }

    private fun submitConsent(accept: Boolean) {
        val base = serverBase ?: return
        val id = clientId
        acceptButton.isEnabled = false
        declineButton.isEnabled = false
        Thread {
            try {
                httpGet(base + "/consent?client=" + id + "&accept=" + if (accept) "1" else "0")
                updateStatus(if (accept) "Accepted. Opening the PC screen..." else "You declined the screen-sharing request.")
            } catch (e: Exception) {
                updateStatus("Could not send your choice. Please reconnect.")
            }
        }.start()
    }

    private fun discoverPc(code: String): String {
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lock = wifi.createMulticastLock("veyro-discovery")
        lock.setReferenceCounted(false)
        lock.acquire()
        try {
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.broadcast = true
                socket.soTimeout = 3000
                socket.bind(InetSocketAddress(0))
                val payload = ("VEYRO_DISCOVER|" + code).toByteArray(Charsets.UTF_8)
                val packet = DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), 47832)
                socket.send(packet)
                val buffer = ByteArray(512)
                val reply = DatagramPacket(buffer, buffer.size)
                socket.receive(reply)
                val response = String(reply.data, 0, reply.length, Charsets.UTF_8)
                val parts = response.split("|")
                if (parts.size < 3 || parts[0] != "VEYRO_HOST") throw IOException("Invalid response from the PC.")
                return "http://" + parts[1] + ":" + parts[2]
            }
        } finally {
            lock.release()
        }
    }

    private fun httpGet(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 4000
        connection.readTimeout = 5000
        connection.setRequestProperty("Connection", "close")
        try {
            val status = connection.responseCode
            val input = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = input?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (status !in 200..299) throw IOException("PC returned HTTP " + status + ".")
            return response
        } finally {
            connection.disconnect()
        }
    }

    private fun streamMjpeg(address: String) {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 5000
        connection.readTimeout = 10000
        try {
            connection.connect()
            if (connection.responseCode != 200) throw IOException("The PC did not start the video stream.")
            BufferedInputStream(connection.inputStream).use { input ->
                while (!Thread.currentThread().isInterrupted) {
                    val boundary = readAsciiLine(input) ?: break
                    if (!boundary.startsWith("--veyroframe")) continue
                    var contentLength = -1
                    while (true) {
                        val line = readAsciiLine(input) ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", true)) {
                            contentLength = line.substringAfter(":").trim().toIntOrNull() ?: -1
                        }
                    }
                    if (contentLength <= 0 || contentLength > 20_000_000) continue
                    val jpeg = ByteArray(contentLength)
                    readFully(input, jpeg)
                    input.read()
                    input.read()
                    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: continue
                    mainHandler.post { videoView.setImageBitmap(bitmap) }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) return if (bytes.size() == 0) null else bytes.toString("US-ASCII")
            if (value == 10) break
            if (value != 13) bytes.write(value)
            if (bytes.size() > 8192) throw IOException("Video header was too long.")
        }
        return bytes.toString("US-ASCII")
    }

    private fun readFully(input: BufferedInputStream, target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val count = input.read(target, offset, target.size - offset)
            if (count < 0) throw IOException("The video connection ended.")
            offset += count
        }
    }

    private fun updateStatus(message: String) {
        mainHandler.post { statusText.text = message }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        worker?.interrupt()
        super.onDestroy()
    }
}