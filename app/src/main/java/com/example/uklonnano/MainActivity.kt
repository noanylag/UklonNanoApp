package com.example.uklonnano

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView

    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        filePathCallback?.onReceiveValue(uris.toTypedArray())
        filePathCallback = null
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvStatus)

        findViewById<Button>(R.id.btnChangeIp).setOnClickListener { showIpDialog() }
        findViewById<Button>(R.id.btnReload).setOnClickListener { loadDevice() }

        setupWebView()
        setupBackNavigation()
        loadDevice()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback
                fileChooserLauncher.launch("*/*")
                return true
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val ip = getSavedIp()
                    val errorHtml = """
                        <html><body style="background:#121212;color:#fff;font-family:sans-serif;text-align:center;padding-top:60px;">
                        <h2 style="color:#FF5252;">Нет связи с UklonNano</h2>
                        <p>Не удалось подключиться к <b>http://$ip</b></p>
                        <p style="color:#aaa;font-size:14px;">1. Подключите телефон к Wi-Fi сети <b>UklonNANO</b> (пароль: <b>12345678</b>)<br>
                        2. Отключите мобильный интернет, если телефон не пускает в локальную сеть<br>
                        3. Либо нажмите «IP Адрес» сверху, если ЗУ подключено к роутеру</p>
                        </body></html>
                    """.trimIndent()
                    webView.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
                }
            }
        }
    }

    private fun loadDevice() {
        val ip = getSavedIp()
        tvStatus.text = "UklonNano ($ip)"
        webView.loadUrl("http://$ip")
    }

    private fun getSavedIp(): String {
        val prefs = getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
        return prefs.getString("device_ip", "192.168.4.1") ?: "192.168.4.1"
    }

    private fun saveIp(ip: String) {
        getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("device_ip", ip.trim())
            .apply()
    }

    private fun showIpDialog() {
        val options = arrayOf(
            "192.168.4.1 (Прямой Wi-Fi UklonNANO)",
            "192.168.0.50 (Резервный IP в сети)",
            "Ввести свой IP вручную..."
        )

        AlertDialog.Builder(this)
            .setTitle("Выберите адрес устройства")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> { saveIp("192.168.4.1"); loadDevice() }
                    1 -> { saveIp("192.168.0.50"); loadDevice() }
                    2 -> showCustomIpInput()
                }
            }
            .show()
    }

    private fun showCustomIpInput() {
        val input = EditText(this).apply {
            setText(getSavedIp())
            hint = "Например: 192.168.1.105"
        }
        AlertDialog.Builder(this)
            .setTitle("IP-адрес зарядного устройства")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                if (input.text.isNotBlank()) {
                    saveIp(input.text.toString())
                    loadDevice()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
    }
}
