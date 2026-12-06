package com.example.uklonnano

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Uri
import android.os.Build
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

    private fun copyUriToCacheWithRealName(uri: Uri): Uri {
        return try {
            var fileName = "upload_file.bin"
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex != -1 && cursor.moveToFirst()) {
                    fileName = cursor.getString(nameIndex) ?: fileName
                }
            }

            val tempFile = java.io.File(cacheDir, fileName)
            contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            androidx.core.content.FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                tempFile
            )
        } catch (_: Exception) {
            uri
        }

    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        val uri = if (result.resultCode == RESULT_OK && data != null) {
            data.data ?: data.clipData?.getItemAt(0)?.uri
        } else {
            null
        }

        if (uri != null) {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                    webView.evaluateJavascript("window._injectedFileBase64 = '$b64';", null)
                }
            } catch (_: Exception) {}
        }

        val results: Array<Uri>? = if (uri != null) arrayOf(uri) else null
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
        findViewById<Button>(R.id.btnResetZoom).setOnClickListener { resetPageZoom() }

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

    private fun resetPageZoom() {
        webView.setInitialScale(100)
        while (webView.zoomOut()) {
        }
        webView.scrollTo(0, webView.scrollY)
        webView.evaluateJavascript(
            "if (window._lastDygraph) { window._lastDygraph.resetZoom(); }",
            null
        )
        Toast.makeText(this, "Масштаб 100%", Toast.LENGTH_SHORT).show()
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

    private fun extractNameFromWifiSettings(jsonText: String): String? {
        return try {
            val obj = JSONObject(jsonText)
            val p = obj.optString("P", "")
            val firstParam = p.substringBefore("|").trim()
            if (firstParam.isNotEmpty() && firstParam.length <= 32) firstParam else null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchUrlText(urlStr: String): String? {
        return try {
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.connectTimeout = 450
            conn.readTimeout = 450
            conn.requestMethod = "GET"
            if (conn.responseCode == 200) {
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                text
            } else {
                conn.disconnect()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun scanNetworkForDevices() {
        val prefix = getLocalSubnetPrefix()
        if (prefix == null) {
            Toast.makeText(this, "Подключитесь к Wi-Fi сети", Toast.LENGTH_LONG).show()
            return
        }

        val scanDialog = AlertDialog.Builder(this)
            .setTitle("Поиск устройств...")
            .setMessage("Сканирование подсети ${prefix}1 — ${prefix}254...\nЭто займёт 2–3 секунды.")
            .setCancelable(false)
            .create()
        scanDialog.show()

        Thread {
            val foundDevices = ConcurrentLinkedQueue<Triple<String, String, String?>>()
            val executor = Executors.newFixedThreadPool(40)

            for (i in 1..254) {
                val targetIp = "$prefix$i"
                executor.execute {
                    val info = detectDeviceInfo(targetIp)
                    if (info != null) {
                        foundDevices.add(Triple(targetIp, info.first, info.second))
                    }
                }
            }
            executor.shutdown()
            executor.awaitTermination(5, TimeUnit.SECONDS)
            val results = foundDevices.toList().sortedBy { it.first }
            runOnUiThread {
                scanDialog.dismiss()
                handleScanResults(results)
            }
        }.start()
    }
    private fun detectDeviceInfo(ip: String): Pair<String, String?>? {
        val body = fetchUrlText("http://$ip/") ?: return null
        val type = when {
            body.contains("Loger", ignoreCase = true) ||
                    body.contains("Unloger", ignoreCase = true) -> "Loger"
            body.contains("Uklon", ignoreCase = true) ||
                    body.contains("Ubat", ignoreCase = true) -> "UklonNano"
            else -> null
        } ?: return null
        val wifiJson = fetchUrlText("http://$ip/settings?GetSettings=WiFi")
        val mdns = if (wifiJson != null) extractNameFromWifiSettings(wifiJson) else null
        return type to mdns
    }
    private fun handleScanResults(foundList: List<Triple<String, String, String?>>) {
        if (foundList.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Ничего не найдено")
                .setMessage("Устройства UklonNano и Loger в текущей Wi-Fi сети не обнаружены.\n\nУбедитесь, что приборы включены и подключены к этому же роутеру.")
                .setPositiveButton("ОК", null)
                .show()
            return
        }
        val displayItems = Array(foundList.size) { i ->
            val (ip, typeName, mdnsName) = foundList[i]
            val titlePart = if (!mdnsName.isNullOrBlank()) "$typeName • $mdnsName" else typeName
            val alreadySaved = devices.any { it.second == ip }
            if (alreadySaved) "$titlePart ($ip) — в списке" else "$titlePart ($ip)"
        }
        val checkedItems = BooleanArray(foundList.size) { i ->
            devices.none { it.second == foundList[i].first }
        }
        AlertDialog.Builder(this)
            .setTitle("Найдено устройств: ${foundList.size}")
            .setMultiChoiceItems(displayItems, checkedItems) { _, which, isChecked ->
                checkedItems[which] = isChecked
            }
            .setPositiveButton("Добавить выбранные") { _, _ ->
                val selected = foundList.filterIndexed { index, _ -> checkedItems[index] }
                addDevicesToList(selected)
            }
            .setNeutralButton("Добавить все") { _, _ ->
                addDevicesToList(foundList)
            }
            .setNegativeButton("Отмена", null)
            .show()
    }
    private fun addDevicesToList(itemsToAdd: List<Triple<String, String, String?>>) {
        if (itemsToAdd.isEmpty()) {
            Toast.makeText(this, "Не выбрано ни одного устройства", Toast.LENGTH_SHORT).show()
            return
        }
        var addedCount = 0
        var targetIndex = -1
        for ((ip, typeName, mdnsName) in itemsToAdd) {
            val label = if (!mdnsName.isNullOrBlank()) "$typeName • $mdnsName" else "$typeName (${ip.substringAfterLast('.')})"
            val existingIdx = devices.indexOfFirst { it.second == ip }
            if (existingIdx == -1) {
                devices.add(label to ip)
                addedCount++
                if (targetIndex == -1) targetIndex = devices.lastIndex
            } else {
                if (!mdnsName.isNullOrBlank() && devices[existingIdx].first != label) {
                    devices[existingIdx] = label to ip
                    saveDevicesList()
                }
                if (targetIndex == -1) targetIndex = existingIdx
            }
        }
        if (addedCount > 0) {
            saveDevicesList()
            Toast.makeText(this, "Добавлено новых устройств: $addedCount", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Список устройств обновлён", Toast.LENGTH_SHORT).show()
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
        webView.setLayerType(View.LAYER_TYPE_NONE, null)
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
            loadWithOverviewMode = true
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

                        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            this@MainActivity.webView.webChromeClient?.onShowFileChooser(w, cb, params) ?: false
                        } else {
                            false
                        }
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

                // 1. Основной способ для Android 5+ (системный проводник, игнорирует проблемный accept=".bin")
                val openDocIntent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }


                // 2. Запасной способ (если системный DocumentsUI отключён в прошивке)
                val getContentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }


                return try {
                    fileChooserLauncher.launch(openDocIntent)
                    true
                } catch (_: Exception) {
                    try {
                        fileChooserLauncher.launch(getContentIntent)
                        true
                    } catch (_: Exception) {
                        this@MainActivity.filePathCallback = null
                        Toast.makeText(this@MainActivity, "Не найден проводник для выбора файла", Toast.LENGTH_LONG).show()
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
                        // Обход бага Android WebView, когда FileReader возвращает 0 байт для выбранного файла
                        if (!window._fileReaderPatched) {
                            window._fileReaderPatched = true;
                            var origReadAsText = FileReader.prototype.readAsText;
                            FileReader.prototype.readAsText = function(blob, encoding) {
                                var self = this;
                                if (blob && blob.size === 0 && window._injectedFileBase64) {
                                    setTimeout(function() {
                                        var bin = atob(window._injectedFileBase64);
                                        var bytes = new Uint8Array(bin.length);
                                        for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                                        var text = new TextDecoder(encoding || 'utf-8').decode(bytes);
                                        Object.defineProperty(self, 'result', { value: text });
                                        if (typeof self.onload === 'function') self.onload({ target: self });
                                        self.dispatchEvent(new Event('load'));
                                        if (typeof self.onloadend === 'function') self.onloadend({ target: self });
                                        self.dispatchEvent(new Event('loadend'));
                                    }, 20);
                                    return;
                                }
                                return origReadAsText.apply(this, arguments);
                            };

                            var origReadAsArrayBuffer = FileReader.prototype.readAsArrayBuffer;
                            FileReader.prototype.readAsArrayBuffer = function(blob) {
                                var self = this;
                                if (blob && blob.size === 0 && window._injectedFileBase64) {
                                    setTimeout(function() {
                                        var bin = atob(window._injectedFileBase64);
                                        var bytes = new Uint8Array(bin.length);
                                        for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                                        Object.defineProperty(self, 'result', { value: bytes.buffer });
                                        if (typeof self.onload === 'function') self.onload({ target: self });
                                        self.dispatchEvent(new Event('load'));
                                        if (typeof self.onloadend === 'function') self.onloadend({ target: self });
                                        self.dispatchEvent(new Event('loadend'));
                                    }, 20);
                                    return;
                                }
                                return origReadAsArrayBuffer.apply(this, arguments);
                            };
                        }


(function() {
document.documentElement.style.overflowX = 'hidden';
document.body.style.overflowX = 'hidden';
function fixUklonTable() {
    if (/Loger|Unloger/i.test(document.title)) return;
var fields = document.querySelectorAll('select, input[type="text"], input:not([type])');
fields.forEach(function(el) {
var val = (el.value || el.textContent || '').trim();
var isTrigger = /Пропуск|Ожидание|Достигли|Закончили|Триггер/i.test(val);
if (!isTrigger && el.closest('#SettingsView') && el.offsetWidth > 140) {
isTrigger = true;
}
if (!isTrigger) return;
var origW = parseFloat(el.getAttribute('data-orig-w'));
if (!origW) {
origW = el.getBoundingClientRect().width;
if (origW > 60) el.setAttribute('data-orig-w', origW);
}
if (!origW || origW <= 60) return;
var targetW = Math.round(origW * 1.84);
el.removeAttribute('size');
el.style.setProperty('width', targetW + 'px', 'important');
el.style.setProperty('min-width', targetW + 'px', 'important');
el.style.setProperty('max-width', targetW + 'px', 'important');
el.style.setProperty('box-sizing', 'border-box', 'important');
el.style.setProperty('overflow', 'hidden', 'important');
el.style.setProperty('text-overflow', 'ellipsis', 'important');
var parentCell = el.closest('td, th');
if (parentCell) {
parentCell.style.setProperty('width', (targetW + 4) + 'px', 'important');
parentCell.style.setProperty('min-width', (targetW + 4) + 'px', 'important');
parentCell.style.setProperty('max-width', (targetW + 4) + 'px', 'important');
parentCell.style.setProperty('overflow', 'hidden', 'important');
}
});
var styleId = 'uklon-compact-fix';
if (!document.getElementById(styleId)) {
var st = document.createElement('style');
st.id = styleId;
st.textContent =
'#SettingsView button, #SettingsView input[type="button"], table button, table input[type="button"] { margin-left: 1px !important; margin-right: 1px !important; }' +
'#SettingsView table, table:not(#Tabel) { margin-left: auto !important; margin-right: auto !important; }';
(document.head || document.documentElement).appendChild(st);
}
var tbl = document.querySelector('#SettingsView table') || document.querySelector('table:not(#Tabel)');
if (!tbl) return;
var box = tbl.closest('#SettingsView') || tbl.parentElement;
while (box && box !== document.body && box.id !== 'SettingsView') {
var csBox = window.getComputedStyle(box);
if (csBox.borderStyle !== 'none' || (csBox.backgroundColor && csBox.backgroundColor !== 'rgba(0, 0, 0, 0)' && csBox.backgroundColor !== 'transparent')) {
break;
}
box = box.parentElement;
}
if (!box || box === document.body) box = document.body;
tbl.style.zoom = '1';
tbl.style.setProperty('margin-left', 'auto', 'important');
tbl.style.setProperty('margin-right', 'auto', 'important');
tbl.style.display = 'table';
var boxW = box.clientWidth;
var cs = window.getComputedStyle(box);
var padL = parseFloat(cs.paddingLeft) || 0;
var padR = parseFloat(cs.paddingRight) || 0;
var sideGap = 10;
var availW = boxW - padL - padR - (sideGap * 2);
var tableW = tbl.scrollWidth || tbl.offsetWidth;
if (availW > 100 && tableW > availW) {
tbl.style.zoom = (availW / tableW).toFixed(4);
}
}
fixUklonTable();
setInterval(fixUklonTable, 1000);
setTimeout(fixUklonTable, 400);
setTimeout(fixUklonTable, 1200);
setTimeout(fixUklonTable, 2500);
window.addEventListener('resize', fixUklonTable);
function fixDarkSkinLabels() {
    var rootStyle = window.getComputedStyle(document.documentElement);
    var varColor = rootStyle.getPropertyValue('--text-color').trim().toLowerCase();
    var bodyColor = window.getComputedStyle(document.body).color;

    // Если активен тёмный скин (текст белый), задаём ярко-жёлтый цвет #FFD600
    var isDark = (varColor === '#fff' || varColor === '#ffffff' || bodyColor === 'rgb(255, 255, 255)');
    var targetColor = isDark ? '#FFD600' : (varColor || bodyColor);

    var walker = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null, false);
    var nodes = [];
    var n;
    while (n = walker.nextNode()) {
        if (n.nodeValue && (n.nodeValue.indexOf('Доступ к настройкам') !== -1 || n.nodeValue.indexOf('Показать движки') !== -1)) {
            nodes.push(n);
        }
    }
    nodes.forEach(function(textNode) {
        var parent = textNode.parentElement;
        if (!parent) return;
        if (!parent.classList.contains('uklon-label-fixed')) {
            var span = document.createElement('span');
            span.className = 'uklon-label-fixed';
            parent.insertBefore(span, textNode);
            span.appendChild(textNode);
            parent = span;
        }
        if (targetColor) {
            parent.style.setProperty('color', targetColor, 'important');
        }
    });
}

fixDarkSkinLabels();
setTimeout(fixDarkSkinLabels, 600);
document.addEventListener('click', function() { setTimeout(fixDarkSkinLabels, 150); });
document.addEventListener('change', function() { setTimeout(fixDarkSkinLabels, 150); });

if (window._dygraphHooked) return;
window._dygraphHooked = true;
function forceRepaint(el) {
if (!el) return;
el.style.transform = 'translateZ(0)';
el.style.opacity = '0.999';
setTimeout(function() {
el.style.opacity = '1';
}, 50);
}
                        var checkTimer = setInterval(function() {
                            if (typeof window.Dygraph !== 'undefined' && !window.Dygraph._patched) {
                                // Проверяем, не Loger ли это (на Loger штатный Dygraph работает сам, вмешательство ломает парсинг CSV)
                                var isLoger = /Loger|Unloger/i.test(document.title + ' ' + (document.body ? document.body.innerText.slice(0, 300) : ''));
                                if (isLoger) {
                                    window.Dygraph._patched = true;
                                    clearInterval(checkTimer);
                                    return;
                                }

                                var OrigDygraph = window.Dygraph;
                                window.Dygraph = function(div, data, opts) {
                                    opts = opts || {};
                                    if (!opts.width) opts.width = Math.max(div.clientWidth || 0, 680);
                                    if (!opts.height) opts.height = Math.max(div.clientHeight || 0, 380);
                                    var instance = new OrigDygraph(div, data, opts);
                                    window._lastDygraph = instance;

                                    forceRepaint(div);
                                    setTimeout(function() {
                                        try {
                                            if (instance && typeof instance.numRows === 'function' && instance.numRows() > 0) {
                                                instance.resize(680, 380);
                                                forceRepaint(div);
                                            }
                                        } catch (e) {}
                                    }, 400);
                                    return instance;
                                };
                                window.Dygraph.prototype = OrigDygraph.prototype;
                                window.Dygraph._patched = true;
                                clearInterval(checkTimer);
                            }
                        }, 200);

})();
""".trimIndent()
                view?.evaluateJavascript(fixGraphJs, null)
                val extractMdnsJs = """
(function() {
fetch('/settings?GetSettings=WiFi')
.then(function(r) { return r.ok ? r.json() : null; })
.then(function(data) {
if (data && data.P) {
var name = String(data.P).split('|')[0].trim();
if (name) window._uklonDetectedName = name;
}
})
.catch(function() {});
})();
""".trimIndent()
                view?.evaluateJavascript(extractMdnsJs, null)
                view?.postDelayed({
                    view.evaluateJavascript("(window._uklonDetectedName || '')") { rawName ->
                        val detectedName = rawName?.trim('"')?.trim().orEmpty()
                        if (detectedName.isNotEmpty() && detectedName != "null") {
                            val currentIdx = spinnerDevices.selectedItemPosition
                            if (currentIdx in devices.indices) {
                                val (oldName, ip) = devices[currentIdx]
                                val baseName = oldName.substringBefore(" •").trim()
                                val newLabel = "$baseName • $detectedName"
                                if (oldName != newLabel) {
                                    devices[currentIdx] = newLabel to ip
                                    saveDevicesList()
                                    spinnerAdapter.clear()
                                    spinnerAdapter.addAll(devices.map { "${it.first} (${it.second})" })
                                    spinnerAdapter.notifyDataSetChanged()
                                }
                            }
                        }
                    }
                }, 800)
            }
            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val ip = getCurrentIp()
                    val errorHtml = """

Нет связи с устройством
Не удалось подключиться к http://$ip
Нажмите «+ / −» сверху → «Найти UklonNano / Loger в сети Wi-Fi»
""".trimIndent()
                    webView.loadDataWithBaseURL(null, errorHtml, "text/html", "UTF-8", null)
                }
            }
        }
    }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        val handled = super.dispatchTouchEvent(ev)
        if (ev?.action == android.view.MotionEvent.ACTION_UP) {
            val delays = longArrayOf(1500L, 4000L)
            for (delay in delays) {
                webView.postDelayed({
                    if (isFinishing || isDestroyed) return@postDelayed
                    val params = webView.layoutParams
                    val origHeight = webView.height
                    if (origHeight > 10) {
                        params.height = origHeight - 1
                        webView.layoutParams = params
                        webView.post {
                            params.height = LinearLayout.LayoutParams.MATCH_PARENT
                            webView.layoutParams = params
                            webView.invalidate()
                        }
                    }
                }, delay)
            }
        }
        return handled
    }
    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() else finish()
            }
        })
    }
}
