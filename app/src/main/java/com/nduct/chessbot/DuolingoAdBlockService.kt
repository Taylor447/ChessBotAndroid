package com.nduct.chessbot

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.concurrent.thread

class DuolingoAdBlockService : VpnService() {
    enum class State(val statusText: Int) {
        OFF(R.string.ad_block_off),
        STARTING(R.string.ad_block_starting),
        ON(R.string.ad_block_on),
        FAILED(R.string.ad_block_failed),
        MISSING_APP(R.string.ad_block_missing_app)
    }

    companion object {
        const val APP_PACKAGE = "com.duolingo"
        const val STATE_CHANGED = "com.nduct.chessbot.AD_BLOCK_STATE"
        private const val START = "com.nduct.chessbot.START_AD_BLOCK"
        private const val STOP = "com.nduct.chessbot.STOP_AD_BLOCK"
        private const val CHANNEL = "duolingo_ad_block"
        private const val NOTIFICATION_ID = 102

        var state = State.OFF
            private set

        fun start(context: Context) {
            if (state != State.STARTING && state != State.ON) {
                updateState(context, State.STARTING)
                try {
                    context.startForegroundService(Intent(context, DuolingoAdBlockService::class.java).setAction(START))
                } catch (_: IllegalStateException) {
                    updateState(context, State.FAILED)
                } catch (_: SecurityException) {
                    updateState(context, State.FAILED)
                }
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, DuolingoAdBlockService::class.java))
        }

        private fun updateState(context: Context, value: State) {
            state = value
            context.sendBroadcast(Intent(STATE_CHANGED).setPackage(context.packageName))
        }
    }

    private var tunnel: ParcelFileDescriptor? = null
    private var stopResolver: (() -> Unit)? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopSelf()
        } else if (intent?.action == START && tunnel == null) {
            try {
                showNotification()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) openTunnel()
                else fail(State.FAILED)
            } catch (_: PackageManager.NameNotFoundException) {
                fail(State.MISSING_APP)
            } catch (_: IllegalStateException) {
                fail(State.FAILED)
            } catch (_: SecurityException) {
                fail(State.FAILED)
            } catch (_: IOException) {
                fail(State.FAILED)
            }
        } else if (tunnel == null) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun openTunnel() {
        val descriptor = Builder()
            .setSession(getString(R.string.ad_block_title))
            .addAllowedApplication(APP_PACKAGE)
            .addAddress(AdBlockDns.LOCAL_ADDRESS, 32)
            .addRoute(AdBlockDns.SERVER_ADDRESS, 32)
            .addDnsServer(AdBlockDns.SERVER_ADDRESS)
            .allowFamily(OsConstants.AF_INET6)
            .setMtu(AdBlockDns.MTU)
            .setBlocking(true)
            .setMetered(false)
            .establish()
        if (descriptor == null) {
            fail(State.FAILED)
            return
        }
        tunnel = descriptor
        val onTunnelError: () -> Unit = {
            mainHandler.post { if (tunnel === descriptor) fail(State.FAILED) }
        }
        val resolver = TunnelResolver(descriptor, getSystemService(ConnectivityManager::class.java), onTunnelError)
        stopResolver = resolver::close
        updateState(this, State.ON)
        thread(name = "DuolingoDnsTunnel", isDaemon = true) {
            try {
                resolver.readQueries()
            } catch (_: IOException) {
                // Closing or revoking the VPN interrupts the TUN read.
            } finally {
                onTunnelError()
            }
        }
    }

    private fun showNotification() {
        val channel = NotificationChannel(CHANNEL, getString(R.string.ad_block_title), NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val openApp = PendingIntent.getActivity(this, NOTIFICATION_ID, Intent(this, MainActivity::class.java), immutable)
        val stopFilter = PendingIntent.getService(
            this, NOTIFICATION_ID, Intent(this, DuolingoAdBlockService::class.java).setAction(STOP), immutable
        )
        startForeground(
            NOTIFICATION_ID,
            NotificationCompat.Builder(this, CHANNEL)
                .setContentTitle(getString(R.string.ad_block_title))
                .setContentText(getString(R.string.ad_block_caption))
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentIntent(openApp)
                .setOngoing(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, getString(R.string.ad_block_disable), stopFilter)
                .build()
        )
    }

    private fun fail(reason: State) {
        updateState(this, reason)
        stopSelf()
    }

    override fun onRevoke() {
        mainHandler.post { stopSelf() }
    }

    override fun onDestroy() {
        val descriptor = tunnel
        tunnel = null
        stopResolver?.invoke()
        stopResolver = null
        runCatching { descriptor?.close() }
        if (state == State.ON || state == State.STARTING) updateState(this, State.OFF)
        super.onDestroy()
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private class TunnelResolver(
        descriptor: ParcelFileDescriptor,
        private val connectivity: ConnectivityManager,
        private val onTunnelError: () -> Unit
    ) {
        private val input = FileInputStream(descriptor.fileDescriptor)
        private val output = FileOutputStream(descriptor.fileDescriptor)
        private val pending = mutableSetOf<CancellationSignal>()
        private val callbackExecutor = Executor { it.run() }

        @Volatile private var closed = false

        fun readQueries() {
            val packet = ByteArray(AdBlockDns.MTU)
            while (!closed) {
                val length = input.read(packet)
                if (length <= 0) return
                val request = AdBlockDns.read(packet, length) ?: continue
                if (request.blocked) send(request.error(AdBlockDns.NAME_ERROR))
                else forward(request)
            }
        }

        private fun forward(request: AdBlockDns.Request) {
            // ChessBot is outside its own per-app VPN and sees the device's active network.
            val network = connectivity.activeNetwork
            val capabilities = network?.let(connectivity::getNetworkCapabilities)
            if (network == null || capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) != true) {
                send(request.error(AdBlockDns.SERVER_FAILURE))
                return
            }

            val signal = CancellationSignal()
            val accepted = synchronized(pending) {
                !closed && pending.size < 32 && pending.add(signal)
            }
            if (!accepted) {
                send(request.error(AdBlockDns.SERVER_FAILURE))
                return
            }

            val callback = object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) {
                    finish(signal, request.answer(answer))
                }

                override fun onError(error: DnsResolver.DnsException) {
                    finish(signal, request.error(AdBlockDns.SERVER_FAILURE))
                }
            }
            try {
                DnsResolver.getInstance().rawQuery(
                    network, request.query, DnsResolver.FLAG_EMPTY, callbackExecutor, signal, callback
                )
            } catch (_: RuntimeException) {
                finish(signal, request.error(AdBlockDns.SERVER_FAILURE))
            }
        }

        private fun finish(signal: CancellationSignal, packet: ByteArray) {
            if (synchronized(pending) { pending.remove(signal) }) send(packet)
        }

        private fun send(packet: ByteArray) {
            synchronized(output) {
                if (closed) return
                try {
                    output.write(packet)
                } catch (_: IOException) {
                    onTunnelError()
                }
            }
        }

        fun close() {
            val cancellations = synchronized(pending) {
                closed = true
                pending.toList().also { pending.clear() }
            }
            cancellations.forEach { it.cancel() }
        }
    }
}

