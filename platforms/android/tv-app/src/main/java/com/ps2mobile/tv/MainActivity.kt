package com.ps2mobile.tv

import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.view.SurfaceHolder
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer

data class TvHost(val name: String, val address: String, val port: Int)

class MainActivity : ComponentActivity() {
    companion object {
        private const val TAG = "Ps2MobileTv"
    }

    private val hosts = mutableStateListOf<TvHost>()
    private val status = mutableStateOf("Recherche des téléphones...")
    private val lobbyCode = mutableStateOf("")
    private val videoDisplayed = mutableStateOf(false)
    private val egl = EglBase.create()
    private var session: TvReceiverSession? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var renderer: SurfaceViewRenderer? = null

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lobbyCode.value = intent?.data?.getQueryParameter("code")?.uppercase().orEmpty()

        setContent {
            MaterialTheme {
                TvScreen()
            }
        }
        startDiscovery()
    }

    override fun onDestroy() {
        stopDiscovery()
        session?.end()
        renderer?.release()
        egl.release()
        super.onDestroy()
    }

    @Composable
    private fun TvScreen() {
        val code = remember { lobbyCode }
        Box(modifier = Modifier.fillMaxSize().background(Color(0xFF0B0D18))) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    SurfaceViewRenderer(context).also {
                        renderer = it
                        it.init(egl.eglBaseContext, object : RendererCommon.RendererEvents {
                            override fun onFirstFrameRendered() {
                                android.util.Log.i(TAG, "First video frame rendered on TV")
                                runOnUiThread { session?.onFirstFrameRendered() }
                            }

                            override fun onFrameResolutionChanged(width: Int, height: Int, rotation: Int) {
                                android.util.Log.d(TAG, "TV video resolution: ${width}x$height, rotation=$rotation")
                            }
                        })
                        it.setEnableHardwareScaler(true)
                        it.setMirror(false)
                    }
                },
                update = { it.visibility = android.view.View.VISIBLE },
            )

            if (!videoDisplayed.value) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        modifier = Modifier
                            .size(width = 720.dp, height = 480.dp)
                            .background(Color(0xFF171A35), RoundedCornerShape(24.dp))
                            .padding(32.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text("PS2 MOBILE TV", style = MaterialTheme.typography.headlineMedium, color = Color.White)
                        Text(status.value, color = Color(0xFFB9BDE2))

                        if (hosts.isNotEmpty()) {
                            Text("Téléphones trouvés", color = Color.White)
                            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                                items(hosts.toList()) { host ->
                                    Button(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                        onClick = {
                                            videoDisplayed.value = false
                                            session = TvReceiverSession(
                                                this@MainActivity,
                                                renderer!!,
                                                egl.eglBaseContext,
                                                onStatus = { status.value = it },
                                                onVideoDisplayed = { videoDisplayed.value = true },
                                                onVideoUnavailable = { videoDisplayed.value = false },
                                            )
                                            session!!.connectWifi(host.address, host.port)
                                        },
                                    ) {
                                        Text("${host.name} — ${host.address}")
                                    }
                                }
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(
                                value = code.value,
                                onValueChange = { code.value = it.uppercase().take(6) },
                                label = { Text("Code numérique") },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                            )
                            Button(
                                enabled = LobbyClient.normalize(code.value) != null,
                                onClick = {
                                    val normalized = LobbyClient.normalize(code.value) ?: return@Button
                                    videoDisplayed.value = false
                                    session = TvReceiverSession(
                                        this@MainActivity,
                                        renderer!!,
                                        egl.eglBaseContext,
                                        onStatus = { status.value = it },
                                        onVideoDisplayed = { videoDisplayed.value = true },
                                        onVideoUnavailable = { videoDisplayed.value = false },
                                    )
                                    session!!.connectLobby(normalized)
                                },
                            ) { Text("Connecter") }
                        }
                        Text("Le téléphone doit partager son jeu sur cette même Wi-Fi.", color = Color(0xFF8F94C7))
                    }
                }
            }
        }
    }

    private fun startDiscovery() {
        val manager = getSystemService(NsdManager::class.java)
        discovery = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                manager.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val address = serviceInfo.hostAddresses.firstOrNull()?.hostAddress ?: return
                        val host = TvHost(serviceInfo.serviceName, address, serviceInfo.port)
                        runOnUiThread { if (hosts.none { it.address == address && it.port == host.port }) hosts.add(host) }
                    }
                })
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                runOnUiThread { hosts.removeAll { it.name == info.serviceName } }
            }
        }
        runCatching { manager.discoverServices("_armsx2rp._tcp", NsdManager.PROTOCOL_DNS_SD, discovery) }
    }

    private fun stopDiscovery() {
        discovery?.let {
            runCatching { getSystemService(NsdManager::class.java).stopServiceDiscovery(it) }
        }
        discovery = null
    }
}
