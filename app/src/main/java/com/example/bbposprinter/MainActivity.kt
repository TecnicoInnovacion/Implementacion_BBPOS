package com.example.bbposprinter

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.*
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import com.bbpos.simplyprint.SimplyPrintController
import com.bbpos.simplyprint.SimplyPrintController.Error
import com.bbpos.simplyprint.SimplyPrintController.PrinterResult
import com.bbpos.simplyprint.SimplyPrintController.SimplyPrintControllerListener
import java.util.Hashtable

/**
 * MainActivity completo — corregido para:
 *  - Manejo de permisos modernos (BLUETOOTH_SCAN, BLUETOOTH_CONNECT, ACCESS_FINE_LOCATION cuando aplica)

 */
class MainActivity : ComponentActivity(), SimplyPrintControllerListener {

    private lateinit var simplyPrintController: SimplyPrintController

    // UI
    private lateinit var editTextMessage: EditText
    private lateinit var btnPrintText: Button
    private lateinit var btnPrintImage: Button
    private lateinit var btnConnect: Button
    private lateinit var btnPrintTest: Button

    // Bluetooth adapter (confirmado por usuario)
    private var bluetoothAdapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()

    // Guarda (device -> rssi) durante discovery clásico
    private val discoveredDevicesRssi: MutableMap<BluetoothDevice, Int> = mutableMapOf()

    // ----------------- ActivityResult para permisos y selección de imagen -----------------
    // Lanzador para solicitar múltiples permisos (BLUETOOTH_SCAN, BLUETOOTH_CONNECT, ACCESS_FINE_LOCATION si aplica)
    private val requestPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            // result: Map<String, Boolean>
            val granted = result.filterValues { it }.keys
            Log.d("BBPOS", "Permisos concedidos: $granted")
            Toast.makeText(this, "Permisos actualizados", Toast.LENGTH_SHORT).show()
        }

    // Lanzador para seleccionar imagen desde galería
    private val pickImageLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                val data: Intent? = result.data
                val imageUri = data?.data
                if (imageUri != null) {
                    val bitmap = MediaStore.Images.Media.getBitmap(contentResolver, imageUri)
                    printImage(bitmap)
                }
            }
        }

    // ----------------- BroadcastReceiver para discovery clásico -----------------
    private val btFoundReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission") // controlamos permisos antes de iniciar discovery
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device: BluetoothDevice? = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    val rssi: Short = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                    if (device != null) {
                        val name = device.name ?: device.address ?: "Desconocido"
                        Log.d("BBPOS", "Dispositivo encontrado: $name RSSI=$rssi")
                        // Filtrar nombres probables de impresora BBPOS — ajusta según tus dispositivos reales
                        val lname = name.toLowerCase()
                        if (lname.contains("bbpos") || lname.contains("simply") || lname.contains("printer")) {
                            discoveredDevicesRssi[device] = rssi.toInt()
                            Log.d("BBPOS", "→ Registrado para evaluación: $name (rssi=$rssi)")
                        } else {
                            Log.v("BBPOS", "→ Ignorado (no coincide filtro): $name")
                        }
                    }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    Log.d("BBPOS", "Discovery finalizado (broadcast)")
                    // Al terminar discovery, elegir el mejor por RSSI y conectar
                    connectToBestDevice()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Inicializar SDK SimplyPrint
        simplyPrintController = SimplyPrintController.getInstance(this, this)

        // UI bindings
        editTextMessage = findViewById(R.id.editTextMessage)
        btnConnect = findViewById(R.id.btnConnect)
        btnPrintTest = findViewById(R.id.btnPrintTest)
        btnPrintText = findViewById(R.id.btnPrintText)
        btnPrintImage = findViewById(R.id.btnPrintImage)

        // Listeners UI
        btnConnect.setOnClickListener { startScanAndConnect() }
        btnPrintTest.setOnClickListener { printTest() }
        btnPrintText.setOnClickListener { printCustomText() }
        btnPrintImage.setOnClickListener { selectImageFromGallery() }

        // Registrar receiver para discovery clásico (ACTION_FOUND, ACTION_DISCOVERY_FINISHED)
        registerBtReceivers()

        // Pedir permisos relevantes al inicio (opcional) — útil para que la UI no falle al pulsar botones
        requestRelevantPermissionsIfNeeded()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(btFoundReceiver)
        } catch (e: Exception) {
            // ignore si ya fue desregistrado
        }
        // Siempre cancelar discovery si sigue activo (con chequeo de permisos)
        safeCancelDiscovery()
    }

    // ----------------- Permisos y utilidades -----------------

    private fun hasRequiredBluetoothPermissions(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                    ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            // Para Android 11 y anteriores, many devices require location permission for discovery
            ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    /**
     * Solicita permisos relevantes (BLUETOOTH_SCAN, BLUETOOTH_CONNECT, ACCESS_FINE_LOCATION si aplica).
     * Usa Activity Result API registrado en requestPermissionsLauncher.
     */
    private fun requestRelevantPermissionsIfNeeded() {
        val permissionsToRequest = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)
            }
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            // Location a veces todavía es requerido en algunas ROMs para discovery clásico
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        } else {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }

        if (permissionsToRequest.isNotEmpty()) {
            requestPermissionsLauncher.launch(permissionsToRequest.toTypedArray())
        } else {
            Log.d("BBPOS", "Todos los permisos necesarios ya están concedidos")
        }
    }

    // ----------------- Registro / desregistro de BroadcastReceiver -----------------
    private fun registerBtReceivers() {
        val filterFound = IntentFilter(BluetoothDevice.ACTION_FOUND)
        val filterFinished = IntentFilter(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        registerReceiver(btFoundReceiver, filterFound)
        registerReceiver(btFoundReceiver, filterFinished)
    }

    // ----------------- Funciones seguras para discovery -----------------
    /**
     * Cancela discovery de forma segura (comprueba permisos antes de llamar).
     */
    @SuppressLint("MissingPermission")
    private fun safeCancelDiscovery() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                    Log.w("BBPOS", "safeCancelDiscovery: falta BLUETOOTH_CONNECT")
                    return
                }
            } else {
                // Para Android < S no se necesita BLUETOOTH_CONNECT, pero puede requerirse LOCATION para discovery
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                    && ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                ) {
                    Log.w("BBPOS", "safeCancelDiscovery: falta ACCESS_FINE_LOCATION")
                    return
                }
            }

            if (bluetoothAdapter?.isDiscovering == true) {
                bluetoothAdapter?.cancelDiscovery()
                Log.d("BBPOS", "Discovery cancelado (safeCancelDiscovery)")
            }
        } catch (e: Exception) {
            Log.e("BBPOS", "Error en safeCancelDiscovery: ${e.message}")
        }
    }

    /**
     * Inicia discovery clásico de forma segura (comprueba permisos antes de iniciar).
     */
    @SuppressLint("MissingPermission")
    private fun safeStartDiscovery(): Boolean {
        // Verificaciones de permisos
        if (!hasRequiredBluetoothPermissions()) {
            Toast.makeText(this, "Se requieren permisos Bluetooth para escanear", Toast.LENGTH_SHORT).show()
            requestRelevantPermissionsIfNeeded()
            return false
        }

        // Cancelar si ya está corriendo
        if (bluetoothAdapter?.isDiscovering == true) {
            bluetoothAdapter?.cancelDiscovery()
        }

        val started = bluetoothAdapter?.startDiscovery() ?: false
        Log.d("BBPOS", "startDiscovery result: $started")
        return started
    }

    // ----------------- Escanear y conectar (flujo principal) -----------------
    /**
     * Inicia el escaneo clásico y conexión automática a la impresora BBPOS con mayor RSSI.
     */
    private fun startScanAndConnect() {
        // Validaciones básicas
        if (bluetoothAdapter == null) {
            Toast.makeText(this, "Bluetooth no disponible en este dispositivo", Toast.LENGTH_SHORT).show()
            return
        }
        if (bluetoothAdapter?.isEnabled == false) {
            Toast.makeText(this, "Por favor activa Bluetooth", Toast.LENGTH_SHORT).show()
            return
        }

        // Comprobar permisos y lanzar discovery de forma segura
        if (!safeStartDiscovery()) {
            return
        }

        Toast.makeText(this, "🔍 Iniciando búsqueda de impresoras BBPOS...", Toast.LENGTH_SHORT).show()
        discoveredDevicesRssi.clear()

        // Timeout manual (10 segundos) por si ACTION_DISCOVERY_FINISHED no se dispara rápidamente
        val scanTimeoutMs = 10_000L
        android.os.Handler(mainLooper).postDelayed({
            // Cuando el timeout ocurre, intentamos cancelar y procesar resultados
            safeCancelDiscovery()
            connectToBestDevice()
        }, scanTimeoutMs)
    }

    // ----------------- Selección por RSSI y conexión con SDK -----------------
    /**
     * Escoge el dispositivo con mayor RSSI (valor más alto; por ej -40 > -80) y usa SimplyPrintController.connectBT(device)
     */
    @SuppressLint("MissingPermission")
    private fun connectToBestDevice() {
        if (discoveredDevicesRssi.isEmpty()) {
            Toast.makeText(this, "❌ No se encontraron impresoras BBPOS cercanas", Toast.LENGTH_SHORT).show()
            Log.e("BBPOS", "Lista de dispositivos compatibles vacía")
            return
        }

        // Elegir entry con valor RSSI más alto (max)
        val bestEntry = discoveredDevicesRssi.maxByOrNull { it.value }
        if (bestEntry == null) {
            Toast.makeText(this, "❌ No se pudo determinar la mejor impresora", Toast.LENGTH_SHORT).show()
            return
        }

        val bestDevice = bestEntry.key
        val bestRssi = bestEntry.value
        val name = bestDevice.name ?: bestDevice.address ?: "Desconocido"

        Log.d("BBPOS", "Conectando a mejor impresora: $name (RSSI=$bestRssi)")
        Toast.makeText(this, "Conectando a: $name (RSSI=$bestRssi)", Toast.LENGTH_SHORT).show()

        // Cancelar discovery antes de conectar (mejor práctica)
        safeCancelDiscovery()

        // Verificar permisos de conexión
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Se requiere BLUETOOTH_CONNECT para conectar", Toast.LENGTH_SHORT).show()
                requestRelevantPermissionsIfNeeded()
                return
            }
        }

        // Conectar usando el SDK SimplyPrintController — asumimos que acepta BluetoothDevice
        try {
            simplyPrintController.connectBT(bestDevice)
        } catch (e: Exception) {
            Log.e("BBPOS", "Error al conectar con SDK: ${e.message}")
            Toast.makeText(this, "Error al conectar: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ==================== IMPRESIONES (mismo comportamiento que antes) ====================
    private fun printTest() {
        val data = "=== IMPRESIÓN DE PRUEBA ===\nHola desde Android 🚀\n\n".toByteArray()
        simplyPrintController.sendPrintData(data)
    }

    private fun printCustomText() {
        val message = editTextMessage.text.toString()
        if (message.isBlank()) {
            Toast.makeText(this, "⚠ Escribe un mensaje", Toast.LENGTH_SHORT).show()
            return
        }
        simplyPrintController.sendPrintData((message + "\n\n").toByteArray())
    }

    //Imprimir imagen
    private fun scaleBitmap(bitmap: Bitmap, width: Int): Bitmap {
        val aspectRatio = bitmap.height.toDouble() / bitmap.width.toDouble()
        val height = (width * aspectRatio).toInt()
        return Bitmap.createScaledBitmap(bitmap, width, height, false)
    }

    private fun toGrayscale(original: Bitmap): Bitmap {
        val width = original.width
        val height = original.height
        val grayscale = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

        val canvas = Canvas(grayscale)
        val paint = Paint()
        val matrix = ColorMatrix()
        matrix.setSaturation(0f) // quita color → escala de grises
        val filter = ColorMatrixColorFilter(matrix)
        paint.colorFilter = filter
        canvas.drawBitmap(original, 0f, 0f, paint)

        return grayscale
    }

    private fun printImage(bitmap: Bitmap) {
        try {
            val scaledBitmap = Bitmap.createScaledBitmap(bitmap, 384, (bitmap.height * 384 / bitmap.width), true)
            val imageTable = Hashtable<String, Any>()
            imageTable["bitmap"] = scaledBitmap
            imageTable["alignment"] = "center"
            imageTable["width"] = 384

            val imageCommand = simplyPrintController.getBWImageCommand(imageTable)
            simplyPrintController.sendPrintData(imageCommand)
            Toast.makeText(this, "🖼 Imagen enviada a impresión", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Log.e("BBPOS", "❌ Error al imprimir imagen: ${e.message}")
            Toast.makeText(this, "Error al imprimir imagen", Toast.LENGTH_SHORT).show()
        }
    }

    private fun selectImageFromGallery() {
        val intent = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        pickImageLauncher.launch(intent)
    }

    // Helper robusto para obtener nombre sin asumir la existencia de .name
    @SuppressLint("MissingPermission")
    private fun getDeviceName(device: Any?): String {
        if (device == null) return "Desconocido"
        Log.d("BBPOS", "Device runtime class: ${device.javaClass.name}")
        if (device is android.bluetooth.BluetoothDevice) {
            val bt = device as android.bluetooth.BluetoothDevice
            return bt.name ?: bt.address ?: "Desconocido"
        }
        val methodCandidates = listOf("getName", "getDeviceName", "name", "getAddress", "getMacAddress")
        for (mName in methodCandidates) {
            try {
                val m = device.javaClass.getMethod(mName)
                val v = m.invoke(device) as? String
                if (!v.isNullOrBlank()) return v
            } catch (_: Exception) { }
        }
        val fieldCandidates = listOf("name", "deviceName", "address", "mac")
        for (fName in fieldCandidates) {
            try {
                val f = device.javaClass.getDeclaredField(fName)
                f.isAccessible = true
                val v = f.get(device) as? String
                if (!v.isNullOrBlank()) return v
            } catch (_: Exception) { }
        }
        try {
            val getDevice = device.javaClass.getMethod("getDevice")
            val inner = getDevice.invoke(device)
            if (inner != null && inner !== device) {
                val innerName = getDeviceName(inner)
                if (innerName != "Desconocido") return innerName
            }
        } catch (_: Exception) { }
        return device.toString()
    }

    // ==================== CALLBACKS DEL SDK ====================
    override fun onBTConnected(device: BluetoothDevice?) {
        val devName = getDeviceName(device as Any?)
        Log.d("BBPOS", "✅ Conectado a $devName")
        Toast.makeText(this, "✅ Conectado a $devName", Toast.LENGTH_SHORT).show()
    }

    override fun onBTDisconnected() {
        Log.w("BBPOS", "⚠ Desconectado")
        Toast.makeText(this, "⚠ Impresora desconectada", Toast.LENGTH_SHORT).show()
    }

    override fun onBTReturnScanResults(devices: MutableList<BluetoothDevice>?) {
        // El SDK puede devolver resultados propios; aquí los registramos pero preferimos RSSI del discovery clásico
        devices?.forEach {
            try {
                val name = if (ActivityCompat.checkSelfPermission(
                        this,
                        Manifest.permission.BLUETOOTH_CONNECT
                    ) == PackageManager.PERMISSION_GRANTED
                ) {
                    it.name ?: it.address ?: "Desconocido"
                } else {
                    "Desconocido (sin permiso)"
                }

                Log.d("BBPOS", "SDK scan result: $name")

            } catch (e: SecurityException) {
                Log.w("BBPOS", "Permiso insuficiente para leer nombre/dirección del dispositivo")
            } catch (e: Exception) {
                Log.w("BBPOS", "Error procesando resultado SDK: ${e.message}")
            }
        }
    }

    override fun onBTScanStopped() {
        Log.d("BBPOS", "🔍 Escaneo detenido (SDK)")
    }

    override fun onBTScanTimeout() {
        Toast.makeText(this, "⏱ Escaneo BT agotado (SDK)", Toast.LENGTH_SHORT).show()
    }

    override fun onUsbConnected() {
        Log.d("BBPOS", "USB conectado")
    }

    override fun onUsbDisconnected() {
        Log.d("BBPOS", "USB desconectado")
    }

    override fun onReturnDeviceInfo(p0: Hashtable<String, String>?) {
        Log.d("BBPOS", "ℹ Info dispositivo: $p0")
    }

    override fun onReturnGetDarknessResult(p0: Int) {
        Log.d("BBPOS", "Nivel de oscuridad: $p0")
    }

    override fun onReturnSetDarknessResult(p0: Boolean) {
        Log.d("BBPOS", "Resultado setDarkness: $p0")
    }

    override fun onBatteryLow(p0: SimplyPrintController.BatteryStatus?) {
        Log.w("BBPOS", "⚡ Batería baja: $p0")
    }

    override fun onError(error: Error?, errorMessage: String?) {
        Log.e("BBPOS", "❌ Error: $error - $errorMessage")
    }

    override fun onReturnPrintResult(result: PrinterResult?) {
        Toast.makeText(this, "📄 Resultado impresión: $result", Toast.LENGTH_SHORT).show()
    }
}
