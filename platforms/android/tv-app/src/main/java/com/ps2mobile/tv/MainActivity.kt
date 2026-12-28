package com.ps2mobile.tv

import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.runtime.LaunchedEffect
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

internal fun parseTvHostAddress(input: String): Pair<String, Int>? {
    val value = input.trim()
    if (value.isEmpty() || value.any { it.isWhitespace() || it.isISOControl() }) return null
    fun validPort(text: String): Int? = text.toIntOrNull()?.takeIf { it in 1..65535 }
    if (value.startsWith("[")) {
        val close = value.indexOf(']')
        if (close <= 1) return null
        val suffix = value.substring(close + 1)
        val port = when {
            suffix.isEmpty() -> TvReceiverSession.PORT
            suffix.startsWith(":") -> validPort(suffix.drop(1)) ?: return null
            else -> return null
        }
        return value.substring(1, close) to port
    }
    val colons = value.count { it == ':' }
    if (colons == 1) {
        val separator = value.lastIndexOf(':')
        if (separator == 0) return null
        val port = validPort(value.substring(separator + 1)) ?: return null
        return value.substring(0, separator) to port
    }
    return value to TvReceiverSession.PORT
}

class MainActivity : ComponentActivity() {
    companion object {
        private const val TAG = "Ps2MobileTv"
        private const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        private const val LOCAL_NETWORK_PERMISSION_SDK = 37
    }

    private val hosts = mutableStateListOf<TvHost>()
    private val status = mutableStateOf("Recherche des téléphones...")
    private val lobbyCode = mutableStateOf("")
    private val localPin = mutableStateOf("")
    private val manualAddress = mutableStateOf("")
    private val videoDisplayed = mutableStateOf(false)
    private val audioReceived = mutableStateOf(false)
    private val receiverActive = mutableStateOf(false)
    private val localNetworkAllowed = mutableStateOf(false)
    private val discoveryFailed = mutableStateOf(false)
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
    }

    override fun onDestroy() {
        stopDiscovery()
        session?.end()
        session = null
        renderer?.release()
        egl.release()
        super.onDestroy()
    }

    @Composable
    private fun TvScreen() {
        val code = remember { lobbyCode }
        val localNetworkPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                localNetworkAllowed.value = true
                startDiscovery()
            } else {
                status.value = "Autorisation du réseau local refusée"
            }
        }
        LaunchedEffect(Unit) {
            if (
                Build.VERSION.SDK_INT < LOCAL_NETWORK_PERMISSION_SDK ||
                checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED
            ) {
                localNetworkAllowed.value = true
                startDiscovery()
            } else {
                localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION)
            }
        }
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
                                            if (!receiverActive.value) {
                                                createReceiverSession()?.connectWifi(host.address, host.port, localPin.value)
                                            }
                                        },
                                        enabled = !receiverActive.value && isValidLocalPin(localPin.value),
                                    ) {
                                        Text("${host.name} — ${host.address}")
                                    }
                                }
                            }
                        }
                        if (!receiverActive.value && localNetworkAllowed.value && discoveryFailed.value) {
                            Button(onClick = { startDiscovery() }) { Text("Relancer la recherche Wi-Fi") }
                        }
                        if (!receiverActive.value && hosts.isEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                OutlinedTextField(
                                    value = manualAddress.value,
                                    onValueChange = { manualAddress.value = it.take(120) },
                                    label = { Text("Adresse IP (ex. 192.168.1.20)") },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    enabled = !receiverActive.value,
                                )
                                val parsed = parseTvHostAddress(manualAddress.value)
                                Button(
                                    enabled = localNetworkAllowed.value && parsed != null && isValidLocalPin(localPin.value),
                                    onClick = {
                                        val (host, port) = parseTvHostAddress(manualAddress.value) ?: return@Button
                                        createReceiverSession()?.connectWifi(host, port, localPin.value)
                                    },
                                ) { Text("Connexion manuelle") }
                            }
                        }
                        if (!receiverActive.value && !localNetworkAllowed.value && Build.VERSION.SDK_INT >= LOCAL_NETWORK_PERMISSION_SDK) {
                            Button(onClick = { localNetworkPermission.launch(LOCAL_NETWORK_PERMISSION) }) {
                                Text("Autoriser le réseau local")
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            OutlinedTextField(
                                value = localPin.value,
                                onValueChange = { localPin.value = it.filter { digit -> digit in '0'..'9' }.take(6) },
                                label = { Text("Code Wi-Fi") },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                enabled = !receiverActive.value,
                            )
                            OutlinedTextField(
                                value = code.value,
                                onValueChange = { code.value = it.uppercase().take(6) },
                                label = { Text("Code d'invitation") },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                enabled = !receiverActive.value,
                            )
                            Button(
                                enabled = !receiverActive.value && LobbyClient.normalize(code.value) != null,
                                onClick = {
                                    val normalized = LobbyClient.normalize(code.value) ?: return@Button
                                    createReceiverSession()?.connectLobby(normalized)
                                },
                            ) { Text("Connecter") }
                        }
                        if (receiverActive.value) {
                            Text(
                                if (audioReceived.value) "Audio reçu" else "En attente de l'audio",
                                color = if (audioReceived.value) Color(0xFF8FE3B2) else Color(0xFF8F94C7),
                            )
                            Button(onClick = { disconnectReceiver() }) { Text("Déconnecter") }
                        }
                        Text("Le téléphone doit partager son jeu sur cette même Wi-Fi.", color = Color(0xFF8F94C7))
                    }
                }
            } else if (receiverActive.value) {
                Row(
                    modifier = Modifier.align(Alignment.TopEnd).padding(24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(status.value, color = Color.White)
                    Text(
                        if (audioReceived.value) "Audio reçu" else "En attente de l'audio",
                        color = if (audioReceived.value) Color(0xFF8FE3B2) else Color(0xFF8F94C7),
                    )
                    Button(onClick = { disconnectReceiver() }) { Text("Déconnecter") }
                }
            }
        }
    }

    private fun createReceiverSession(): TvReceiverSession? {
        val videoRenderer = renderer
        if (videoRenderer == null) {
            status.value = "Affichage vidéo indisponible"
            android.util.Log.e(TAG, "TV receiver was not started because the renderer is not ready")
            return null
        }
        session?.end("Connexion remplacée")
        videoDisplayed.value = false
        audioReceived.value = false
        receiverActive.value = true
        lateinit var created: TvReceiverSession
        created = TvReceiverSession(
            this,
            videoRenderer,
            egl.eglBaseContext,
            onStatus = { if (session === created) status.value = it },
            onVideoDisplayed = { if (session === created) videoDisplayed.value = true },
            onVideoUnavailable = {
                if (session === created) {
                    videoDisplayed.value = false
                    audioReceived.value = false
                }
            },
            onAudioReceived = { if (session === created) audioReceived.value = true },
        )
        session = created
        return created
    }

    private fun disconnectReceiver() {
        val old = session
        session = null
        receiverActive.value = false
        videoDisplayed.value = false
        audioReceived.value = false
        status.value = "Déconnecté"
        old?.end()
    }

    private fun isValidLocalPin(pin: String): Boolean =
        pin.length == 6 && pin.all { it in '0'..'9' }

    private fun startDiscovery() {
        if (discovery != null) return
        discoveryFailed.value = false
        val manager = getSystemService(NsdManager::class.java)
        discovery = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {
                android.util.Log.e(TAG, "TV service discovery start failed: $errorCode")
                runOnUiThread {
                    discovery = null
                    discoveryFailed.value = true
                    if (!receiverActive.value) status.value = "Échec de la recherche ($errorCode)"
                }
            }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {
                android.util.Log.e(TAG, "TV service discovery stop failed: $errorCode")
            }
            override fun onDiscoveryStarted(serviceType: String?) {
                android.util.Log.i(TAG, "TV service discovery started")
            }
            override fun onDiscoveryStopped(serviceType: String?) {
                android.util.Log.i(TAG, "TV service discovery stopped")
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                android.util.Log.i(TAG, "TV host discovered: ${info.serviceName}")
                val resolver = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        android.util.Log.w(TAG, "TV host resolution failed: ${serviceInfo.serviceName} ($errorCode)")
                    }
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val address = serviceInfo.hostAddresses.firstOrNull()?.hostAddress ?: run {
                            android.util.Log.w(TAG, "TV host resolved without an address: ${serviceInfo.serviceName}")
                            return
                        }
                        val host = TvHost(serviceInfo.serviceName, address, serviceInfo.port)
                        runOnUiThread {
                            if (hosts.none { it.address == address && it.port == host.port }) hosts.add(host)
                            discoveryFailed.value = false
                            if (!receiverActive.value) status.value = "Téléphone détecté"
                        }
                    }
                }
                try {
                    manager.resolveService(info, resolver)
                } catch (error: RuntimeException) {
                    android.util.Log.w(TAG, "TV host resolution could not start: ${info.serviceName}", error)
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                android.util.Log.i(TAG, "TV host lost: ${info.serviceName}")
                runOnUiThread {
                    hosts.removeAll { it.name == info.serviceName }
                    if (!receiverActive.value && hosts.isEmpty()) status.value = "Recherche des téléphones..."
                }
            }
        }
        try {
            manager.discoverServices("_armsx2rp._tcp", NsdManager.PROTOCOL_DNS_SD, discovery)
        } catch (error: RuntimeException) {
            android.util.Log.e(TAG, "TV service discovery could not start", error)
            discovery = null
            discoveryFailed.value = true
            status.value = "Recherche indisponible"
        }
    }

    private fun stopDiscovery() {
        discovery?.let {
            try {
                getSystemService(NsdManager::class.java).stopServiceDiscovery(it)
            } catch (error: RuntimeException) {
                android.util.Log.w(TAG, "TV service discovery could not stop", error)
            }
        }
        discovery = null
    }
}
