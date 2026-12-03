package com.example.uklonnano

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.*
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var spinnerDevices: Spinner

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val devices = mutableListOf<Pair<String, String>>() // Имя -> IP
    private lateinit var spinnerAdapter: ArrayAdapter<String>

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
        spinnerDevices = findViewById(R.id.spinnerDevices)

        loadDevicesList()
        setupSpinner()

        findViewById<Button>(R.id.btnManageIp).setOnClickListener { showManageDialog() }
        findViewById<Button>(R.id.btnReload).setOnClickListener { loadCurrentDevice() }

        setupWebView()
        setupBackNavigation()
        loadCurrentDevice()
    }

    private fun loadDevicesList() {
        devices.clear()
        val prefs = getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
        val savedJson = prefs.getString("devices_list", null)

        if (savedJson != null) {
            val array = JSONArray(savedJson)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                devices.add(obj.getString("name") to obj.getString("ip"))
            }
        }

        if (devices.isEmpty()) {
            devices.add("UklonNANO (Точка доступа)" to "192.168.4.1")
            devices.add("Резервный IP (Роутер)" to "192.168.0.50")
            saveDevicesList()
        }
    }

    private fun saveDevicesList() {
        val array = JSONArray()
        for ((name, ip) in devices) {
            val obj = JSONObject()
            obj.put("name", name)
            obj.put("ip", ip)
            array.put(obj)
        }
        getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
            .edit()
            .putString("devices_list", array.toString())
            .apply()
    }

    private fun setupSpinner() {
        val labels = devices.map { "${it.first} (${it.second})" }.toMutableList()
        spinnerAdapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_spinner_item,
            labels
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getView(position, convertView, parent) as TextView
                view.setTextColor(Color.parseColor("#00E5FF"))
                view.textSize = 14f
                return view
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val view = super.getDropDownView(position, convertView, parent) as TextView
                view.setBackgroundColor(Color.parseColor("#1E1E1E"))
                view.setTextColor(Color.WHITE)
                view.setPadding(24, 24, 24, 24)
                return view
            }
        }
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerDevices.adapter = spinnerAdapter

        val prefs = getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
        val savedIndex = prefs.getInt("selected_index", 0)
        if (savedIndex in devices.indices) {
            spinnerDevices.setSelection(savedIndex)
        }

        spinnerDevices.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putInt("selected_index", position).apply()
                loadCurrentDevice()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun refreshSpinner(selectIndex: Int) {
        spinnerAdapter.clear()
        spinnerAdapter.addAll(devices.map { "${it.first} (${it.second})" })
        spinnerAdapter.notifyDataSetChanged()
        if (selectIndex in devices.indices) {
            spinnerDevices.setSelection(selectIndex)
        }
    }

    private fun getCurrentIp(): String {
        val idx = spinnerDevices.selectedItemPosition
        return if (idx in devices.indices) devices[idx].second else "192.168.4.1"
    }

    private fun loadCurrentDevice() {
        val ip = getCurrentIp()
        webView.loadUrl("http://$ip")
    }

    private fun showManageDialog() {
        val options = arrayOf(
            "Добавить новое ЗУ в список",
            "Удалить текущее ЗУ из списка"
        )
        AlertDialog.Builder(this)
            .setTitle("Управление списком ЗУ")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showAddDeviceDialog()
                    1 -> deleteCurrentDevice()
                }
            }
            .show()
    }

    private fun showAddDeviceDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }

        val inputName = EditText(this).apply {
            hint = "Название (например: ЗУ №2 или Гараж)"
        }
        val inputIp = EditText(this).apply {
            hint = "IP-адрес (например: 192.168.1.102)"
        }

        layout.addView(inputName)
        layout.addView(inputIp)

        AlertDialog.Builder(this)
            .setTitle("Добавить зарядное устройство")
            .setView(layout)
            .setPositiveButton("Сохранить") { _, _ ->
                val ip = inputIp.text.toString().trim()
                val name = inputName.text.toString().trim().ifEmpty { "ЗУ #${devices.size + 1}" }
                if (ip.isNotEmpty()) {
                    devices.add(name to ip)
                    saveDevicesList()
                    refreshSpinner(devices.lastIndex)
                    loadCurrentDevice()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun deleteCurrentDevice() {
        if (devices.size <= 1) {
            Toast.makeText(this, "Нельзя удалить последний адрес", Toast.LENGTH_SHORT).show()
            return
        }
        val idx = spinnerDevices.selectedItemPosition
        if (idx in devices.indices) {
            devices.removeAt(idx)
            saveDevicesList()
            refreshSpinner(0)
            loadCurrentDevice()
        }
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
                    val ip = getCurrentIp()
                    val errorHtml = """
                        <html><body style="background:#121212;color:#fff;font-family:sans-serif;text-align:center;padding-top:60px;">
                        <h2 style="color:#FF5252;">Нет связи с UklonNano</h2>
                        <p>Не удалось подключиться к <b>http://$ip</b></p>
                        <p style="color:#aaa;font-size:14px;">Проверьте Wi-Fi подключение или выберите другое ЗУ в выпадающем списке сверху</p>
                        </body></html>
                    """.trimIndent()
                    webView.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
                }
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
}
}
