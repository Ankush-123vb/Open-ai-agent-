// ============================================================
// OpenClaw Android App — MainActivity.kt
// Architecture: Kotlin + NodeJS via libnode JNI + WebView
// Target: Android 8+ (API 26+), ARM64 + x86_64
// ============================================================
package com.openclaw.agent

import android.Manifest
import android.content.*
import android.net.Uri
import android.os.*
import android.webkit.*
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.*

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var statusText: TextView
    private lateinit var startStopBtn: Button
    private lateinit var installBtn: Button
    private var agentRunning = false

    // ── Service binding ──────────────────────────────────
    private var agentService: AgentService? = null
    private var serviceBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            agentService = (binder as AgentService.LocalBinder).getService()
            serviceBound = true
            updateUI()
        }
        override fun onServiceDisconnected(name: ComponentName) {
            serviceBound = false
        }
    }

    // ── Permission launcher ──────────────────────────────
    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.all { it }) startAgent()
        else showToast("Permissions denied — agent may have limited functionality")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        initWebView()
        bindAgentService()
        checkAndRequestPermissions()
    }

    private fun initViews() {
        webView     = findViewById(R.id.webview_dashboard)
        statusText  = findViewById(R.id.tv_status)
        startStopBtn = findViewById(R.id.btn_start_stop)
        installBtn  = findViewById(R.id.btn_install)

        installBtn.setOnClickListener { runInstall() }
        startStopBtn.setOnClickListener {
            if (agentRunning) stopAgent() else startAgent()
        }
    }

    // ── WebView setup (localhost dashboard) ──────────────
    private fun initWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        webView.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView, req: WebResourceRequest, err: WebResourceError
            ) {
                // Show placeholder until agent starts
                view.loadData(OFFLINE_HTML, "text/html", "UTF-8")
            }
        }
        // Bridge: JS → Kotlin
        webView.addJavascriptInterface(WebBridge(), "OpenClawBridge")
        webView.loadData(OFFLINE_HTML, "text/html", "UTF-8")
    }

    // ── Agent Install ─────────────────────────────────────
    private fun runInstall() {
        installBtn.isEnabled = false
        installBtn.text = "Installing..."

        // Copy bundled Node binary + agent assets to internal storage
        Thread {
            try {
                NodeInstaller(this).install { progress ->
                    runOnUiThread { statusText.text = "Install: $progress" }
                }
                runOnUiThread {
                    statusText.text = "✓ Installed — ready to start"
                    installBtn.text = "Reinstall"
                    installBtn.isEnabled = true
                    startStopBtn.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    statusText.text = "Install failed: ${e.message}"
                    installBtn.isEnabled = true
                    installBtn.text = "Retry Install"
                }
            }
        }.start()
    }

    // ── Agent Start / Stop ────────────────────────────────
    private fun startAgent() {
        val serviceIntent = Intent(this, AgentService::class.java)
            .putExtra("action", "start")
        ContextCompat.startForegroundService(this, serviceIntent)
        bindAgentService()

        agentRunning = true
        updateUI()

        // Wait for port to open, then load dashboard
        Handler(Looper.getMainLooper()).postDelayed({
            webView.loadUrl("http://127.0.0.1:3000")
        }, 3000)
    }

    private fun stopAgent() {
        agentService?.stop()
        unbindAgentService()
        agentRunning = false
        updateUI()
        webView.loadData(OFFLINE_HTML, "text/html", "UTF-8")
    }

    private fun updateUI() {
        val running = agentService?.isRunning() ?: false
        agentRunning = running
        startStopBtn.text = if (running) "⏹ Stop Agent" else "▶ Start Agent"
        statusText.text   = if (running) "● Agent Running" else "○ Agent Stopped"
    }

    // ── Service Binding ───────────────────────────────────
    private fun bindAgentService() {
        Intent(this, AgentService::class.java).also { intent ->
            bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        }
    }

    private fun unbindAgentService() {
        if (serviceBound) {
            unbindService(serviceConnection)
            serviceBound = false
        }
    }

    // ── Permissions ───────────────────────────────────────
    private fun checkAndRequestPermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Storage only needed if agent reads local files
        if (needed.isNotEmpty()) permLauncher.launch(needed.toTypedArray())
    }

    // ── JS Bridge ─────────────────────────────────────────
    inner class WebBridge {
        @JavascriptInterface
        fun stopAgent() = this@MainActivity.stopAgent()

        @JavascriptInterface
        fun getStatus(): String = if (agentRunning) "running" else "stopped"

        @JavascriptInterface
        fun getVersion(): String = BuildConfig.VERSION_NAME
    }

    private fun showToast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        super.onDestroy()
        unbindAgentService()
    }

    companion object {
        private val OFFLINE_HTML = """
            <!DOCTYPE html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1">
              <style>
                body { background:#0a0a0a; color:#888; font-family:monospace;
                       display:flex; align-items:center; justify-content:center;
                       height:100vh; margin:0; flex-direction:column; gap:12px; }
                .dot { width:10px; height:10px; border-radius:50%; background:#333;
                       animation:pulse 1.5s infinite; }
                @keyframes pulse { 0%,100%{opacity:.2} 50%{opacity:1} }
                p { font-size:13px; }
              </style>
            </head>
            <body>
              <div class="dot"></div>
              <p>Agent not running</p>
            </body>
            </html>
        """.trimIndent()
    }
}
