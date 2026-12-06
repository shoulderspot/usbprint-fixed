package com.usbprint.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private val hub get() = (application as UsbPrintApp).hub

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            hub.refreshDevices() // also drops the session when the cable is pulled
            if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) hub.autoConnect()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val filter = IntentFilter().apply { addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED) else registerReceiver(usbReceiver, filter)
        if (savedInstanceState == null) handleIntent(intent) // a rotation re-delivers the same intent; only handle it once

        setContent {
            val dark = when (vm.themeMode) { "dark" -> true; "light" -> false; else -> isSystemInDarkTheme() }
            val colors = if (dark) darkColorScheme(primary = Color(0xFF9FA8DA), secondary = Color(0xFF80CBC4))
            else lightColorScheme(primary = Color(0xFF3949AB), secondary = Color(0xFF00897B))
            MaterialTheme(colorScheme = colors) {
                val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.addUris(uris) }
                val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris -> vm.addUris(uris) }
                var scanToSave by remember { mutableStateOf<ByteArray?>(null) }
                val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
                    val data = scanToSave
                    if (uri != null && data != null) contentResolver.openOutputStream(uri)?.use { it.write(data) }
                    scanToSave = null
                }
                AppScreen(
                    vm = vm, dark = dark,
                    onPickPhotos = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onPickFiles = { filePicker.launch(arrayOf("application/pdf", "image/*")) },
                    onSaveScan = { bytes -> scanToSave = bytes; saver.launch("scan-${System.currentTimeMillis()}.jpg") }
                )
            }
        }
    }

    override fun onStart() { super.onStart(); hub.autoConnect() } // reconnect to the remembered printer whenever the app opens

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent) }

    /** "Share → Print" from Gallery / WhatsApp / Files: any number of photos or PDFs. */
    private fun handleIntent(i: Intent?) {
        if (i == null) return
        if (i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_SEND_MULTIPLE) {
            val uris = sharedUris(i)
            if (uris.isNotEmpty()) { vm.addUris(uris); vm.tab = 1 } else vm.toast("Nothing to print was shared")
        }
    }

    private fun sharedUris(i: Intent): List<Uri> {
        val out = LinkedHashSet<Uri>()
        i.clipData?.let { c -> for (k in 0 until c.itemCount) c.getItemAt(k).uri?.let { out.add(it) } }
        if (Build.VERSION.SDK_INT >= 33) {
            i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { out.add(it) }
            i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.let { out.addAll(it) }
        } else {
            @Suppress("DEPRECATION") (i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { out.add(it) }
            @Suppress("DEPRECATION") (i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))?.let { out.addAll(it) }
        }
        return out.toList()
    }

    override fun onDestroy() { unregisterReceiver(usbReceiver); super.onDestroy() } // the printer connection is NOT closed here
}
