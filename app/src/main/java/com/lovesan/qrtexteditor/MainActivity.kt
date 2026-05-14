package com.lovesan.qrtexteditor

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var editText: com.google.android.material.textfield.TextInputEditText
    private lateinit var previewView: PreviewView
    private lateinit var cameraExecutor: ExecutorService

    private var cameraProvider: ProcessCameraProvider? = null
    private var isCameraActive = false
    private var lastScanTime = 0L
    private val debounceMs = 1000L

    // Разрешение камеры
    private val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            if (isGranted) {
                startCamera()
            } else {
                Toast.makeText(this, "Для сканирования нужно разрешение камеры", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Отступы под системные панели
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val rootLayout = findViewById<androidx.constraintlayout.widget.ConstraintLayout>(R.id.rootLayout)
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { view, insets ->
            val statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navigationBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            view.setPadding(
                statusBars.left + 16.dpToPx(),
                statusBars.top + 16.dpToPx(),
                statusBars.right + 16.dpToPx(),
                navigationBars.bottom + 16.dpToPx()
            )
            insets
        }

        editText = findViewById(R.id.editText)
        previewView = findViewById(R.id.previewView)
        cameraExecutor = Executors.newSingleThreadExecutor()

        // Кнопка сканирования – переключает камеру
        findViewById<android.widget.Button>(R.id.btnScan).setOnClickListener {
            toggleCamera()
        }

        // Сохранить в файл
        findViewById<android.widget.Button>(R.id.btnSave).setOnClickListener {
            saveTextToFile()
        }

        // Поделиться текстом
        findViewById<android.widget.Button>(R.id.btnShare).setOnClickListener {
            shareText()
        }
    }

    private fun toggleCamera() {
        if (isCameraActive) {
            stopCamera()
        } else {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startCamera()
            } else {
                requestPermissionLauncher.launch(android.Manifest.permission.CAMERA)
            }
        }
    }

    private fun startCamera() {
        previewView.visibility = View.VISIBLE
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val provider = cameraProviderFuture.get()
            cameraProvider = provider

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val imageAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { analysis ->
                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                        scanQRCode(imageProxy) { qrText ->
                            runOnUiThread { onQrCodeScanned(qrText) }
                        }
                    }
                }

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    cameraSelector,
                    preview,
                    imageAnalysis
                )
                isCameraActive = true
            } catch (exc: Exception) {
                Toast.makeText(this, "Ошибка запуска камеры", Toast.LENGTH_SHORT).show()
                stopCamera()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun stopCamera() {
        cameraProvider?.unbindAll()
        cameraProvider = null
        previewView.visibility = View.GONE
        isCameraActive = false
    }

    private fun scanQRCode(imageProxy: ImageProxy, onResult: (String) -> Unit) {
        val mediaImage = imageProxy.image
        if (mediaImage != null) {
            val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
            val scanner = BarcodeScanning.getClient()

            scanner.process(image)
                .addOnSuccessListener { barcodes ->
                    for (barcode in barcodes) {
                        barcode.rawValue?.let { qrText ->
                            onResult(qrText)
                            // Не закрываем imageProxy до выхода из цикла
                        }
                    }
                    imageProxy.close()
                }
                .addOnFailureListener {
                    imageProxy.close()
                }
        } else {
            imageProxy.close()
        }
    }

    private fun onQrCodeScanned(qrText: String) {
        // Дебаунс: не чаще раза в секунду
        val now = System.currentTimeMillis()
        if (now - lastScanTime < debounceMs) return

        // Проверка на дубликат: ищем точно такую же строку в тексте
        val currentLines = editText.text?.lines() ?: emptyList()
        if (currentLines.contains(qrText)) {
            // Уже есть – игнорируем, но сбрасываем таймер, чтобы не заспамить
            lastScanTime = now
            return
        }

        // Добавляем строку
        editText.append("\n" + qrText)
        lastScanTime = now
    }

    private fun saveTextToFile() {
        val text = editText.text?.toString() ?: ""
        if (text.isEmpty()) {
            Toast.makeText(this, "Нет текста для сохранения", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val fileName = "text_editor.txt"
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val file = File(dir, fileName)
            FileOutputStream(file).use { fos ->
                fos.write(text.toByteArray())
            }
            Toast.makeText(this, "Файл сохранён: ${file.absolutePath}", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Ошибка сохранения: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareText() {
        val text = editText.text?.toString() ?: ""
        if (text.isEmpty()) {
            Toast.makeText(this, "Нет текста для отправки", Toast.LENGTH_SHORT).show()
            return
        }

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(sendIntent, "Поделиться текстом"))
    }

    private fun Int.dpToPx(): Int = (this * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        stopCamera()
        cameraExecutor.shutdown()
    }
}