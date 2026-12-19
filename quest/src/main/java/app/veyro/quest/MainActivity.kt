package app.veyro.quest

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.graphics.Color
import android.widget.*

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(48, 32, 48, 32)
            setBackgroundColor(Color.rgb(10, 14, 24))
        }
        val title = TextView(this).apply { text = "VEYRO"; textSize = 34f; setTextColor(Color.WHITE); gravity = android.view.Gravity.CENTER }
        val subtitle = TextView(this).apply { text = "Connect your PC to your headset"; textSize = 16f; setTextColor(Color.LTGRAY); gravity = android.view.Gravity.CENTER }
        val code = EditText(this).apply { hint = "6-digit pairing code"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); gravity = android.view.Gravity.CENTER; filters = arrayOf(android.text.InputFilter.LengthFilter(6)) }
        val connect = Button(this).apply { text = "CONNECT TO PC" }
        val status = TextView(this).apply { text = "Enter the code shown in the Veyro Windows app."; setTextColor(Color.LTGRAY); gravity = android.view.Gravity.CENTER }
        connect.setOnClickListener {
            val value = code.text.toString()
            status.text = if (value.length == 6) "Pairing transport is not connected yet. This build is the client UI foundation." else "Enter all 6 digits."
        }
        root.addView(title); root.addView(subtitle)
        root.addView(code, LinearLayout.LayoutParams(560, 110).apply { topMargin = 36 })
        root.addView(connect, LinearLayout.LayoutParams(420, 90).apply { topMargin = 18 })
        root.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 28 })
        setContentView(root)
    }
}
