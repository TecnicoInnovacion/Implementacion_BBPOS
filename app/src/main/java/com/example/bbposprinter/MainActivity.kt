    package com.example.bbposprinter

    import android.Manifest
    import android.annotation.SuppressLint
    import android.bluetooth.BluetoothAdapter
    import android.bluetooth.BluetoothDevice
    import android.content.*
    import android.content.pm.PackageManager
    import android.graphics.*
    import android.os.Build
    import android.os.Bundle
    import android.provider.MediaStore
    import android.util.Log
    import android.widget.*
    import androidx.activity.ComponentActivity
    import androidx.activity.result.contract.ActivityResultContracts
    import androidx.core.app.ActivityCompat
    import com.bbpos.simplyprint.SimplyPrintController
    import com.bbpos.simplyprint.SimplyPrintController.*
    import java.util.Hashtable

    /**
     * MainActivity completo — corregido para:
     * - Manejo de permisos modernos
     * - Escaneo BT, conexión y envío a impresora BBPOS
     */
    class MainActivity : ComponentActivity(), SimplyPrintControllerListener {

        private lateinit var simplyPrintController: SimplyPrintController

        // UI
        private lateinit var editTextMessage: EditText
        private lateinit var btnPrintText: Button
        private lateinit var btnPrintImage: Button
        private lateinit var btnConnect: Button
        private lateinit var btnPrintTest: Button

        // Bluetooth
        private var bluetoothAdapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
        private val discoveredDevicesRssi: MutableMap<BluetoothDevice, Int> = mutableMapOf()

        // ----- PERMISOS -----
        private val requestPermissionsLauncher =
            registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
                val granted = result.filterValues { it }.keys
                Log.d("BBPOS", "Permisos concedidos: $granted")
                Toast.makeText(this, "Permisos actualizados", Toast.LENGTH_SHORT).show()
            }

        // Selector de imágenes
        private val pickImageLauncher =
            registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                if (result.resultCode == RESULT_OK) {
                    val data: Intent? = result.data
                    val imageUri = data?.data
                    if (imageUri != null) {
                        val bitmap =
                            MediaStore.Images.Media.getBitmap(contentResolver, imageUri)
                        printImage(bitmap)
                    }
                }
            }

        // ----- BROADCAST DISCOVERY -----
        private val btFoundReceiver = object : BroadcastReceiver() {
            @SuppressLint("MissingPermission")
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {

                    BluetoothDevice.ACTION_FOUND -> {
                        val device: BluetoothDevice? =
                            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                        val rssi: Short =
                            intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)

                        device?.let {
                            val name = it.name ?: it.address ?: "Desconocido"
                            val lname = name.lowercase()

                            if (lname.contains("bbpos")
                                || lname.contains("simply")
                                || lname.contains("printer")
                            ) {
                                discoveredDevicesRssi[it] = rssi.toInt()
                                Log.d("BBPOS", "Registrado: $name RSSI=$rssi")
                            }
                        }
                    }

                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                        Log.d("BBPOS", "Discovery finalizado")
                        connectToBestDevice()
                    }
                }
            }
        }

        // ---------- ON CREATE ----------
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(R.layout.activity_main)

            simplyPrintController = SimplyPrintController.getInstance(this, this)

            editTextMessage = findViewById(R.id.editTextMessage)
            btnConnect = findViewById(R.id.btnConnect)
            btnPrintTest = findViewById(R.id.btnPrintTest)
            btnPrintText = findViewById(R.id.btnPrintText)
            btnPrintImage = findViewById(R.id.btnPrintImage)

            btnConnect.setOnClickListener { startScanAndConnect() }
            btnPrintTest.setOnClickListener { printTest() }
            btnPrintText.setOnClickListener { printCustomText() }
            btnPrintImage.setOnClickListener { selectImageFromGallery() }

            registerBtReceivers()
            requestRelevantPermissionsIfNeeded()
        }

        override fun onDestroy() {
            super.onDestroy()
            try { unregisterReceiver(btFoundReceiver) } catch (_: Exception) {}
            safeCancelDiscovery()
        }

        // ---------- PERMISOS ----------
        private fun hasRequiredBluetoothPermissions(): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
                        PackageManager.PERMISSION_GRANTED &&
                        ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                        PackageManager.PERMISSION_GRANTED
            } else {
                ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                        PackageManager.PERMISSION_GRANTED
            }

        private fun requestRelevantPermissionsIfNeeded() {
            val permissionsToRequest = mutableListOf<String>()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (
                    ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN)
                    != PackageManager.PERMISSION_GRANTED
                ) permissionsToRequest.add(Manifest.permission.BLUETOOTH_SCAN)

                if (
                    ActivityCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED
                ) permissionsToRequest.add(Manifest.permission.BLUETOOTH_CONNECT)

                if (
                    ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED
                ) permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
            } else {
                if (
                    ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED
                ) permissionsToRequest.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }

            if (permissionsToRequest.isNotEmpty()) {
                requestPermissionsLauncher.launch(permissionsToRequest.toTypedArray())
            }
        }

        private fun registerBtReceivers() {
            registerReceiver(btFoundReceiver, IntentFilter(BluetoothDevice.ACTION_FOUND))
            registerReceiver(btFoundReceiver, IntentFilter(BluetoothAdapter.ACTION_DISCOVERY_FINISHED))
        }

        // ---------- DISCOVERY ----------
        @SuppressLint("MissingPermission")
        private fun safeCancelDiscovery() {
            try {
                if (bluetoothAdapter?.isDiscovering == true) {
                    bluetoothAdapter?.cancelDiscovery()
                }
            } catch (_: Exception) {}
        }

        @SuppressLint("MissingPermission")
        private fun safeStartDiscovery(): Boolean {
            if (!hasRequiredBluetoothPermissions()) {
                requestRelevantPermissionsIfNeeded()
                return false
            }

            if (bluetoothAdapter?.isDiscovering == true)
                bluetoothAdapter?.cancelDiscovery()

            return bluetoothAdapter?.startDiscovery() ?: false
        }

        private fun startScanAndConnect() {
            if (bluetoothAdapter == null) {
                Toast.makeText(this, "Bluetooth no disponible", Toast.LENGTH_SHORT).show()
                return
            }

            if (bluetoothAdapter?.isEnabled == false) {
                Toast.makeText(this, "Activa Bluetooth", Toast.LENGTH_SHORT).show()
                return
            }

            if (!safeStartDiscovery()) return

            discoveredDevicesRssi.clear()
            Toast.makeText(this, "Buscando impresoras...", Toast.LENGTH_SHORT).show()

            android.os.Handler(mainLooper).postDelayed({
                safeCancelDiscovery()
                connectToBestDevice()
            }, 10_000)
        }

        @SuppressLint("MissingPermission")
        private fun connectToBestDevice() {
            if (discoveredDevicesRssi.isEmpty()) {
                Toast.makeText(this, "No se encontraron impresoras", Toast.LENGTH_SHORT).show()
                return
            }

            val best = discoveredDevicesRssi.maxByOrNull { it.value }!!
            val device = best.key

            safeCancelDiscovery()

            try {
                simplyPrintController.connectBT(device)
            } catch (e: Exception) {
                Toast.makeText(this, "Error conectando: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        // ---------- IMPRESIÓN ----------
        private fun printTest() {
            simplyPrintController.sendPrintData(
                "=== TEST ===\nImpresión correcta ✅\n\n".toByteArray()
            )
        }

        private fun printCustomText() {
            val message = editTextMessage.text.toString()
            if (message.isBlank()) {
                Toast.makeText(this, "Escribe un mensaje", Toast.LENGTH_SHORT).show()
                return
            }

            simplyPrintController.sendPrintData((message + "\n\n").toByteArray())
        }

        private fun printImage(bitmap: Bitmap) {
            try {
                val scaled = Bitmap.createScaledBitmap(
                    bitmap, 384, (bitmap.height * 384 / bitmap.width), true
                )

                val table = Hashtable<String, Any>().apply {
                    put("bitmap", scaled)
                    put("alignment", "center")
                    put("width", 384)
                }

                val cmd = simplyPrintController.getBWImageCommand(table)
                simplyPrintController.sendPrintData(cmd)

                // Espacio extra debajo de la imagen
                simplyPrintController.sendPrintData("\n\n\n".toByteArray())

                Toast.makeText(this, "Imagen enviada ✅", Toast.LENGTH_SHORT).show()

            } catch (e: Exception) {
                Toast.makeText(this, "Error al imprimir imagen", Toast.LENGTH_SHORT).show()
            }
        }

        private fun selectImageFromGallery() {
            val intent = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            pickImageLauncher.launch(intent)
        }

        // ---------- CALLBACKS SDK ----------
        override fun onBTConnected(device: BluetoothDevice?) {
            Toast.makeText(this, "✅ Conectado", Toast.LENGTH_SHORT).show()
        }

        override fun onBTDisconnected() {
            Toast.makeText(this, "⚠ Impresora desconectada", Toast.LENGTH_SHORT).show()
        }

        override fun onBTReturnScanResults(devices: MutableList<BluetoothDevice>?) {}
        override fun onBTScanStopped() {}
        override fun onBTScanTimeout() {}

        override fun onUsbConnected() {}
        override fun onUsbDisconnected() {}

        override fun onReturnDeviceInfo(p0: Hashtable<String, String>?) {}
        override fun onReturnGetDarknessResult(p0: Int) {}
        override fun onReturnSetDarknessResult(p0: Boolean) {}
        override fun onBatteryLow(p0: BatteryStatus?) {}

        override fun onError(error: Error?, errorMessage: String?) {
            Log.e("BBPOS", "Error: $errorMessage")
        }

        override fun onReturnPrintResult(result: PrinterResult?) {
            Toast.makeText(this, "Impresión: $result", Toast.LENGTH_SHORT).show()
        }
    }

