package com.example.bbposprinter

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.bbpos.simplyprint.SimplyPrintController
import com.bbpos.simplyprint.SimplyPrintController.Error
import com.bbpos.simplyprint.SimplyPrintController.PrinterResult
import com.bbpos.simplyprint.SimplyPrintController.SimplyPrintControllerListener
import java.util.Hashtable
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter



class MainActivity : ComponentActivity(), SimplyPrintControllerListener {

    private lateinit var simplyPrintController: SimplyPrintController
    private val printerName = "SIMPLYP17341393"

    private lateinit var editTextMessage: EditText
    private lateinit var btnPrintText: Button
    private lateinit var btnPrintImage: Button
    private lateinit var btnConnect: Button
    private lateinit var btnPrintTest: Button

    // Permiso Android 12+
    private val requestBluetoothPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        if (isGranted) {
            Log.d("BBPOS", "✅ Permiso BLUETOOTH concedido")
            Toast.makeText(this, "Permiso concedido ✅", Toast.LENGTH_SHORT).show()
        } else {
            Log.e("BBPOS", "❌ Permiso BLUETOOTH denegado")
            Toast.makeText(this, "Permiso denegado ❌", Toast.LENGTH_SHORT).show()
        }
    }

    // Selector de imágenes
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Inicializar SDK
        simplyPrintController = SimplyPrintController.getInstance(this, this)

        // Permisos Android 12+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestBluetoothPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
            requestBluetoothPermission.launch(Manifest.permission.BLUETOOTH_SCAN)
        }

        // UI
        editTextMessage = findViewById(R.id.editTextMessage)
        btnConnect = findViewById(R.id.btnConnect)
        btnPrintTest = findViewById(R.id.btnPrintTest)
        btnPrintText = findViewById(R.id.btnPrintText)
        btnPrintImage = findViewById(R.id.btnPrintImage)

        btnConnect.setOnClickListener { startScanAndConnect() }
        btnPrintTest.setOnClickListener { printTest() }
        btnPrintText.setOnClickListener { printCustomText() }
        btnPrintImage.setOnClickListener { selectImageFromGallery() }
    }

    // Escanear y conectar
    private fun startScanAndConnect() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "⚠ Se requiere permiso BLUETOOTH_SCAN", Toast.LENGTH_SHORT).show()
                return
            }
        }
        Toast.makeText(this, "🔍 Buscando impresora...", Toast.LENGTH_SHORT).show()
        simplyPrintController.startBTScan(arrayOf(printerName), 10)
    }


    // === IMPRESIONES ===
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

    // 🔹 Escalar imagen al ancho de la impresora
    private fun scaleBitmap(bitmap: Bitmap, width: Int): Bitmap {
        val aspectRatio = bitmap.height.toDouble() / bitmap.width.toDouble()
        val height = (width * aspectRatio).toInt()
        return Bitmap.createScaledBitmap(bitmap, width, height, false)
    }

    // 🔹 Convertir imagen a escala de grises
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
            // Escalar imagen al ancho soportado por la impresora
            val scaledBitmap = Bitmap.createScaledBitmap(bitmap, 384, (bitmap.height * 384 / bitmap.width), true)

            // Crear Hashtable con parámetros (la clave correcta es "bitmap")
            val imageTable = Hashtable<String, Any>()
            imageTable["bitmap"] = scaledBitmap   // 👈 esta es la clave que el SDK espera
            imageTable["alignment"] = "center"    // opcional: left, center, right
            imageTable["width"] = 384             // opcional

            // Generar comando para imprimir imagen
            val imageCommand = simplyPrintController.getBWImageCommand(imageTable)

            // Enviar a la impresora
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

    // Helper mínimo para obtener nombre sin asumir la existencia de .name
    // Helper robusto para obtener nombre sin asumir la existencia de .name
    @SuppressLint("MissingPermission")
    private fun getDeviceName(device: Any?): String {
        if (device == null) return "Desconocido"

        // 1) registrar la clase real para depuración
        Log.d("BBPOS", "Device runtime class: ${device.javaClass.name}")

        // 2) si es el BluetoothDevice de Android, usar sus propiedades
        if (device is android.bluetooth.BluetoothDevice) {
            val bt = device as android.bluetooth.BluetoothDevice
            return bt.name ?: bt.address ?: "Desconocido"
        }

        // 3) intentar por reflexión distintos getters habituales
        val methodCandidates = listOf("getName", "getDeviceName", "name", "getAddress", "getMacAddress")
        for (mName in methodCandidates) {
            try {
                val m = device.javaClass.getMethod(mName)
                val v = m.invoke(device) as? String
                if (!v.isNullOrBlank()) return v
            } catch (_: Exception) {
                // ignore y probar siguiente
            }
        }

        // 4) intentar campos directos
        val fieldCandidates = listOf("name", "deviceName", "address", "mac")
        for (fName in fieldCandidates) {
            try {
                val f = device.javaClass.getDeclaredField(fName)
                f.isAccessible = true
                val v = f.get(device) as? String
                if (!v.isNullOrBlank()) return v
            } catch (_: Exception) {
                // ignore
            }
        }

        // 5) intentar obtener un "device" interno (algunas SDKs envuelven el android Device)
        try {
            val getDevice = device.javaClass.getMethod("getDevice")
            val inner = getDevice.invoke(device)
            if (inner != null && inner !== device) {
                val innerName = getDeviceName(inner)
                if (innerName != "Desconocido") return innerName
            }
        } catch (_: Exception) { /* ignore */ }

        // fallback
        return device.toString()
    }


    // === CALLBACKS DEL SDK ===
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
        devices?.firstOrNull()?.let {
            val name = getDeviceName(it as Any?)
            Log.d("BBPOS", "📲 Encontrada: $name")
            simplyPrintController.connectBT(it)
        } ?: run {
            Log.e("BBPOS", "❌ No se encontró la impresora")
        }
    }

    override fun onBTScanStopped() {
        Log.d("BBPOS", "🔍 Escaneo detenido")
    }

    override fun onBTScanTimeout() {
        Toast.makeText(this, "⏱ Escaneo BT agotado", Toast.LENGTH_SHORT).show()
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
        Toast.makeText(this, "❌ Error: $errorMessage", Toast.LENGTH_SHORT).show()
    }

    override fun onReturnPrintResult(result: PrinterResult?) {
        Toast.makeText(this, "📄 Resultado impresión: $result", Toast.LENGTH_SHORT).show()
        }
}