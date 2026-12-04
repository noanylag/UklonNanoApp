package com.example.uklonnano

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.LinkProperties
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
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var spinnerDevices: Spinner

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val devices = mutableListOf<Pair<String, String>>()
    private lateinit var spinnerAdapter: ArrayAdapter<String>

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val results: Array<Uri>? = if (result.resultCode == RESULT_OK && data != null) {
            when {
                data.clipData != null -> {
                    Array(data.clipData!!.itemCount) { i -> data.clipData!!.getItemAt(i).uri }
                }
                data.data != null -> arrayOf(data.data!!)
                else -> null
            }
        } else {
            null
        }
        try {
            filePathCallback?.onReceiveValue(results)
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            filePathCallback = null
        }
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
            "🔍 Найти UklonNano в сети Wi-Fi",
            "➕ Добавить новое ЗУ вручную",
            "🗑️ Удалить текущее ЗУ из списка"
        )
        AlertDialog.Builder(this)
            .setTitle("Управление списком ЗУ")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> scanNetworkForDevices()
                    1 -> showAddDeviceDialog()
                    2 -> deleteCurrentDevice()
                }
            }
            .show()
    }

    private fun getLocalSubnetPrefix(): String? {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return null
        val linkProps: LinkProperties = cm.getLinkProperties(network) ?: return null
        for (linkAddress in linkProps.linkAddresses) {
            val address = linkAddress.address
            if (address is Inet4Address && !address.isLoopbackAddress) {
                val ip = address.hostAddress ?: continue
                val parts = ip.split(".")
                if (parts.size == 4) {
                    return "${parts[0]}.${parts[1]}.${parts[2]}."
                }
            }
        }
        return null
    }

    private fun scanNetworkForDevices() {
        val prefix = getLocalSubnetPrefix()
        if (prefix == null) {
            Toast.makeText(this, "Подключитесь к Wi-Fi сети", Toast.LENGTH_LONG).show()
            return
        }

        val scanDialog = AlertDialog.Builder(this)
            .setTitle("Поиск UklonNano...")
            .setMessage("Сканирование подсети ${prefix}1 — ${prefix}254...\nЭто займёт 2–3 секунды.")
            .setCancelable(false)
            .create()
        scanDialog.show()

        Thread {
            val foundIps = ConcurrentLinkedQueue<String>()
            val executor = Executors.newFixedThreadPool(40)

            for (i in 1..254) {
                val targetIp = "$prefix$i"
                executor.execute {
                    if (isUklonDevice(targetIp)) {
                        foundIps.add(targetIp)
                    }
                }
            }

            executor.shutdown()
            executor.awaitTermination(5, TimeUnit.SECONDS)

            val results = foundIps.toList().sorted()
            runOnUiThread {
                scanDialog.dismiss()
                handleScanResults(results)
            }
        }.start()
    }

    private fun isUklonDevice(ip: String): Boolean {
        return try {
            val url = URL("http://$ip/")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 450
            conn.readTimeout = 450
            conn.requestMethod = "GET"
            val code = conn.responseCode
            if (code == 200) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                body.contains("Uklon", ignoreCase = true) || 
                body.contains("Ubat", ignoreCase = true) || 
                body.contains("Loger", ignoreCase = true)
            } else {
                conn.disconnect()
                false
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun handleScanResults(foundIps: List<String>) {
        if (foundIps.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Ничего не найдено")
                .setMessage("Устройства UklonNano в текущей Wi-Fi сети не обнаружены.\n\nУбедитесь, что ЗУ включены и подключены к этому же роутеру.")
                .setPositiveButton("ОК", null)
                .show()
            return
        }
val displayItems = Array(foundIps.size) { i ->
val ip = foundIps[i]
val alreadySaved = devices.any { it.second == ip }
if (alreadySaved) "UklonNano ($ip) — уже в списке" else "UklonNano ($ip)"
}
val checkedItems = BooleanArray(foundIps.size) { i ->
devices.none { it.second == foundIps[i] }
}
AlertDialog.Builder(this)
.setTitle("Найдено устройств: ${foundIps.size}")
.setMultiChoiceItems(displayItems, checkedItems) { _, which, isChecked ->
checkedItems[which] = isChecked
}
.setPositiveButton("Добавить выбранные") { _, _ ->
val selectedIps = foundIps.filterIndexed { index, _ -> checkedItems[index] }
addIpsToDevices(selectedIps)
}
.setNeutralButton("Добавить все") { _, _ ->
addIpsToDevices(foundIps)
}
.setNegativeButton("Отмена", null)
.show()
}
private fun addIpsToDevices(ipsToAdd: List<String>) {
if (ipsToAdd.isEmpty()) {
Toast.makeText(this, "Не выбрано ни одного устройства", Toast.LENGTH_SHORT).show()
return
}
var addedCount = 0
var targetIndex = -1
for (ip in ipsToAdd) {
val existingIdx = devices.indexOfFirst { it.second == ip }
if (existingIdx == -1) {
devices.add("UklonNano (${ip.substringAfterLast('.')})" to ip)
addedCount++
if (targetIndex == -1) targetIndex = devices.lastIndex
} else if (targetIndex == -1) {
targetIndex = existingIdx
}
}
if (addedCount > 0) {
saveDevicesList()
Toast.makeText(this, "Добавлено новых ЗУ: $addedCount", Toast.LENGTH_SHORT).show()
} else {
Toast.makeText(this, "Выбранные устройства уже были в списке", Toast.LENGTH_SHORT).show()
}
if (targetIndex != -1) {
refreshSpinner(targetIndex)
loadCurrentDevice()
}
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
val removedName = devices[idx].first
devices.removeAt(idx)
saveDevicesList()
val nextIndex = if (idx > 0) idx - 1 else 0
getSharedPreferences("uklon_prefs", Context.MODE_PRIVATE)
.edit()
.putInt("selected_index", nextIndex)
.apply()
refreshSpinner(nextIndex)
webView.stopLoading()
webView.loadUrl("about:blank")
loadCurrentDevice()
Toast.makeText(this, "Удалено: $removedName. Переход к ${devices[nextIndex].first}", Toast.LENGTH_SHORT).show()
}
}
    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

        webView.settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = true
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = false // Не сжимаем страницу, чтобы 100vh не превращалось в 0px
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            userAgentString = userAgentString.replace("; wv", "")
        }



        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun saveBase64File(base64Data: String, fileName: String) {
                try {
                    val pureBase64 = base64Data.substringAfter(",")
                    val bytes = android.util.Base64.decode(pureBase64, android.util.Base64.DEFAULT)
                    val downloadsDir = android.os.Environment.getExternalStoragePublicDirectory(
                        android.os.Environment.DIRECTORY_DOWNLOADS
                    )
                    if (!downloadsDir.exists()) downloadsDir.mkdirs()
                    val file = java.io.File(downloadsDir, fileName)
                    file.writeBytes(bytes)
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Настройки сохранены в Загрузки: $fileName", Toast.LENGTH_LONG).show()
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Ошибка записи файла: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }, "AndroidDownloader")

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            val guessedName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                .ifBlank { "UklonNano_settings.ini" }

            if (url.startsWith("blob:") || url.startsWith("data:")) {
                val js = """
                    (function() {
                        var xhr = new XMLHttpRequest();
                        xhr.open('GET', '$url', true);
                        xhr.responseType = 'blob';
                        xhr.onload = function() {
                            if (this.status === 200) {
                                var reader = new FileReader();
                                reader.readAsDataURL(this.response);
                                reader.onloadend = function() {
                                    AndroidDownloader.saveBase64File(reader.result, '$guessedName');
                                };
                            }
                        };
                        xhr.send();
                    })();
                """.trimIndent()
                webView.evaluateJavascript(js, null)
            } else {
                try {
                    val request = android.app.DownloadManager.Request(Uri.parse(url)).apply {
                        setMimeType(mimeType)
                        addRequestHeader("User-Agent", userAgent)
                        setTitle(guessedName)
                        setDescription("Резервная копия настроек UklonNano")
                        setNotificationVisibility(
                            android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                        setDestinationInExternalPublicDir(
                            android.os.Environment.DIRECTORY_DOWNLOADS,
                            guessedName
                        )
                    }
                    val dm = getSystemService(Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
                    dm.enqueue(request)
                    Toast.makeText(this@MainActivity, "Сохранение $guessedName в Загрузки...", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Ошибка скачивания: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.visibility = if (newProgress < 100) View.VISIBLE else View.GONE
                progressBar.progress = newProgress
            }

            // Выводим ошибки JS на экран, чтобы сразу видеть, если скрипт графика ругается
            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    Toast.makeText(
                        this@MainActivity,
                        "JS Error: ${consoleMessage.message()} (строка ${consoleMessage.lineNumber()})",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return super.onConsoleMessage(consoleMessage)
            }

            @SuppressLint("SetJavaScriptEnabled")
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val popupWebView = WebView(this@MainActivity).apply {
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        allowFileAccess = true
                        allowContentAccess = true
                        @Suppress("DEPRECATION")
                        allowFileAccessFromFileURLs = true
                        @Suppress("DEPRECATION")
                        allowUniversalAccessFromFileURLs = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        builtInZoomControls = true
                        displayZoomControls = false
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        userAgentString = userAgentString.replace("; wv", "")
                    }
                }

                val dialog = AlertDialog.Builder(
                    this@MainActivity,
                    android.R.style.Theme_Black_NoTitleBar_Fullscreen
                )
                    .setView(popupWebView)
                    .setNegativeButton("Закрыть график") { d, _ ->
                        popupWebView.destroy()
                        d.dismiss()
                    }
                    .create()

                popupWebView.webChromeClient = object : WebChromeClient() {
                    override fun onCloseWindow(window: WebView?) {
                        dialog.dismiss()
                    }

                    override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                        if (cm?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                            Toast.makeText(
                                this@MainActivity,
                                "График JS: ${cm.message()}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        return super.onConsoleMessage(cm)
                    }

                    override fun onShowFileChooser(
                        w: WebView?,
                        cb: ValueCallback<Array<Uri>>?,
                        params: FileChooserParams?
                    ): Boolean {
                        return this@MainActivity.webView.webChromeClient?.onShowFileChooser(w, cb, params) ?: false
                    }
                }

                popupWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        return false
                    }
                }

                dialog.show()

                val transport = resultMsg?.obj as? WebView.WebViewTransport
                transport?.webView = popupWebView
                resultMsg?.sendToTarget()
                return true
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                try {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                } catch (_: Exception) {}
                this@MainActivity.filePathCallback = filePathCallback

                val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }

                return try {
                    fileChooserLauncher.launch(Intent.createChooser(getContentIntent, "Выберите файл"))
                    true
                } catch (e: Exception) {
                    try {
                        val fallbackIntent = Intent(Intent.ACTION_PICK)
                        fileChooserLauncher.launch(fallbackIntent)
                        true
                    } catch (e2: Exception) {
                        this@MainActivity.filePathCallback = null
                        Toast.makeText(this@MainActivity, "Установите любой файловый менеджер", Toast.LENGTH_LONG).show()
                        false
                    }
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val fixGraphJs = """
                    (function() {
                        // Задаём гарантированную высоту для контейнеров графиков Dygraphs на мобильном экране
                        var style = document.createElement('style');
                        style.innerHTML = '#graphdiv, #chart, [id*="graph"], [id*="chart"] { min-height: 380px !important; min-width: 600px !important; }';
                        document.head.appendChild(style);
                        
                        setTimeout(function() {
                            window.dispatchEvent(new Event('resize'));
                        }, 500);
                    })();
                """.trimIndent()
                view?.evaluateJavascript(fixGraphJs, null)
            }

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
                        <p style="color:#aaa;font-size:14px;">Нажмите <b>«+ / −»</b> сверху → <b>«Найти UklonNano в сети Wi-Fi»</b></p>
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

