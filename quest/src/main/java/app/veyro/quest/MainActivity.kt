package app.veyro.quest

import androidx.activity.ComponentActivity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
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
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var codeInput: EditText
    private lateinit var statusText: TextView
    private lateinit var connectButton: Button
    private lateinit var castButton: Button
    private lateinit var stopButton: Button
    @Volatile private var worker: Thread? = null
    @Volatile private var serverBase: String? = null
    @Volatile private var clientId: String = ""
    @Volatile private var isCasting: Boolean = false

    private val captureLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, CaptureStreamService::class.java).apply {
                action = CaptureStreamService.ACTION_START
                putExtra(CaptureStreamService.EXTRA_HOST, serverBase)
                putExtra(CaptureStreamService.EXTRA_CLIENT, clientId)
                putExtra(CaptureStreamService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(CaptureStreamService.EXTRA_RESULT_DATA, result.data)
            }
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
            isCasting = true
            statusText.text = "Casting started. Return to your VR app; Veyro will keep sending the headset view in the background."
            castButton.visibility = View.GONE
            stopButton.visibility = View.VISIBLE
        } else {
            statusText.text = "Screen capture permission was declined. No headset video is being sent."
            castButton.isEnabled = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
             View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
             View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(38), dp(28), dp(38), dp(28))
            setBackgroundColor(0xFF080D18.toInt())
        }
        val title = TextView(this).apply {
            text = "VEYRO VR"
            textSize = 34f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "Cast your headset view to your PC"
            textSize = 17f
            setTextColor(0xFFB8C3D8.toInt())
            gravity = Gravity.CENTER
        }
        codeInput = EditText(this).apply {
            hint = "6-digit PC pairing code"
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
            text = "Start Pairing in Veyro for Windows, then enter its code."
            textSize = 15f
            setTextColor(0xFFD0D9E8.toInt())
            gravity = Gravity.CENTER
        }
        castButton = Button(this).apply {
            text = "START CASTING HEADSET VIEW"
            visibility = View.GONE
            setOnClickListener { requestCapturePermission() }
        }
        stopButton = Button(this).apply {
            text = "STOP CASTING"
            visibility = View.GONE
            setOnClickListener {
                stopService(Intent(this@MainActivity, CaptureStreamService::class.java))
                isCasting = false
                stopButton.visibility = View.GONE
                castButton.visibility = View.VISIBLE
                statusText.text = "Casting stopped."
            }
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        root.addView(subtitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        root.addView(codeInput, LinearLayout.LayoutParams(dp(440), dp(72)).apply { topMargin = dp(30) })
        root.addView(connectButton, LinearLayout.LayoutParams(dp(360), dp(64)).apply { topMargin = dp(14) })
        root.addView(statusText, LinearLayout.LayoutParams(dp(620), -2).apply { topMargin = dp(22) })
        root.addView(castButton, LinearLayout.LayoutParams(dp(390), dp(64)).apply { topMargin = dp(18) })
        root.addView(stopButton, LinearLayout.LayoutParams(dp(330), dp(60)).apply { topMargin = dp(18) })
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
        castButton.visibility = View.GONE
        statusText.text = "Finding your PC on Wi-Fi..."
        worker = Thread {
            try {
                val base = discoverPc(code)
                serverBase = base
                val pair = JSONObject(httpGet(base + "/pair?code=" + code + "&client=" + clientId))
                if (!pair.optBoolean("ok", false)) throw IOException("The PC rejected the pairing code.")
                updateStatus("Pairing request sent. Approve the headset on the Windows PC.")
                while (!Thread.currentThread().isInterrupted) {
                    val state = JSONObject(httpGet(base + "/state?client=" + clientId)).optString("state", "disconnected")
                    when (state) {
                        "pending" -> updateStatus("Waiting for approval on the Windows PC...")
                        "paired" -> if (!isCasting) updateStatus("Quest approved. Press Start Receiving on the PC.")
                        "ready" -> if (isCasting) updateStatus("Casting is active. Return to your VR app to continue.") else showCastReady()
                        "disconnected" -> {
                            updateStatus("The PC connection was lost. Check Wi-Fi and pair again.")
                            break
                        }
                    }
                    Thread.sleep(900)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                updateStatus("Could not connect: " + (e.message ?: "Check the Wi-Fi connection and code."))
            } finally {
                mainHandler.post { connectButton.isEnabled = true }
            }
        }.apply { name = "VeyroPairing"; start() }
    }

    private fun showCastReady() {
        if (isCasting) return
        mainHandler.post {
            if (isCasting) return@post
            statusText.text = "PC is ready. Start casting to share what appears in your Quest headset. Android will ask for screen-capture permission."
            castButton.visibility = View.VISIBLE
            castButton.isEnabled = true
        }
    }

    private fun requestCapturePermission() {
        val base = serverBase
        if (base.isNullOrBlank()) {
            statusText.text = "Connect to the PC first."
            return
        }
        castButton.isEnabled = false
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(manager.createScreenCaptureIntent())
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
                socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), 47832))
                val buffer = ByteArray(512)
                val reply = DatagramPacket(buffer, buffer.size)
                socket.receive(reply)
                val parts = String(reply.data, 0, reply.length, Charsets.UTF_8).split("|")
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
            val body = input?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (status !in 200..299) throw IOException("PC returned HTTP " + status + ".")
            return body
        } finally {
            connection.disconnect()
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