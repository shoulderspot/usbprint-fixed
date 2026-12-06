package com.usbprint.app

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.usbprint.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Owns the USB connection. It lives in the Application, not in the screen, so leaving or closing the app screen
 * does not drop the printer, and the last printer is reconnected automatically the next time the app starts.
 */
class PrinterHub(private val app: Application) {
    val usb = UsbPrinterManager(app)
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newCachedThreadPool()
    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private val prefs = app.getSharedPreferences("hub", Context.MODE_PRIVATE)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var poll: ScheduledFuture<*>? = null
    private var permissionAsked = false

    @Volatile var devices: List<UsbPrinterManager.Candidate> = emptyList(); private set
    @Volatile var session: PrinterSession? = null; private set
    @Volatile var caps: PrinterCaps? = null; private set
    @Volatile var status: PrinterStatus? = null; private set
    @Volatile var jobs: List<JobInfo> = emptyList(); private set
    @Volatile var busy: String? = null
    @Volatile var message: String? = null

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() { main.post { listeners.forEach { it() } } }
    fun post(msg: String?) { message = msg; changed() }
    fun background(block: () -> Unit) { io.execute(block) }

    private fun key(c: UsbPrinterManager.Candidate) = "%04x:%04x".format(c.device.vendorId, c.device.productId)

    fun refreshDevices() {
        devices = usb.findPrinters()
        val s = session
        if (s != null && devices.none { it.device.deviceName == s.candidate.device.deviceName }) disconnect("USB cable disconnected")
        changed()
    }

    /** Reconnects to the remembered printer (or the only one attached). Asks for USB permission at most once per app start. */
    fun autoConnect() {
        if (session != null || busy != null) return
        refreshDevices()
        val last = prefs.getString("last", null)
        val c = devices.firstOrNull { key(it) == last } ?: devices.singleOrNull() ?: return
        if (usb.hasPermission(c) || !permissionAsked) { permissionAsked = true; connect(c) }
    }

    fun connect(c: UsbPrinterManager.Candidate) {
        busy = "Connecting…"; changed()
        usb.requestPermission(c) { granted ->
            if (!granted) { busy = null; post("USB permission was denied"); return@requestPermission }
            io.execute {
                try {
                    val s = usb.open(c)
                    val cp = s.connect()
                    val st = runCatching { s.status() }.getOrNull()
                    session = s; caps = cp; status = st
                    prefs.edit().putString("last", key(c)).apply()
                    startPolling()
                    post("Connected to ${cp.makeAndModel}")
                } catch (e: Exception) { post("Connection failed: ${e.message}") }
                finally { busy = null; changed() }
            }
        }
    }

    private fun startPolling() {
        poll?.cancel(false)
        var failures = 0
        poll = scheduler.scheduleWithFixedDelay({
            val s = session ?: return@scheduleWithFixedDelay
            try { status = s.status(); jobs = s.jobs(); failures = 0; changed() }
            catch (e: Exception) { if (++failures >= 3) disconnect("Connection lost: ${e.message}") }
        }, 4, 4, TimeUnit.SECONDS)
    }

    fun disconnect(why: String? = null) {
        poll?.cancel(false); poll = null
        val s = session
        session = null; caps = null; status = null; jobs = emptyList()
        if (s != null) io.execute { runCatching { s.close() } }
        message = why
        changed()
    }

    fun refreshJobs() { val s = session ?: return; io.execute { runCatching { jobs = s.jobs(); changed() } } }
}

class UsbPrintApp : Application() {
    lateinit var hub: PrinterHub
    override fun onCreate() { super.onCreate(); hub = PrinterHub(this) }
}
