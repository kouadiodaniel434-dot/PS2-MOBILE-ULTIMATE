package com.ps2mobile.tv

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.EglBase
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpTransceiver
import org.webrtc.SessionDescription
import org.webrtc.SdpObserver
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import java.io.BufferedReader
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

private open class TvSdpObserver(
    private val onCreate: (SessionDescription) -> Unit = {},
    private val onSet: () -> Unit = {},
    private val onFailure: (String) -> Unit = {},
) : SdpObserver {
    override fun onCreateSuccess(description: SessionDescription) = onCreate(description)
    override fun onSetSuccess() = onSet()
    override fun onCreateFailure(error: String?) = onFailure(error ?: "create failed")
    override fun onSetFailure(error: String?) = onFailure(error ?: "set failed")
}

class TvReceiverSession(
    private val context: Context,
    private val renderer: SurfaceViewRenderer,
    private val eglContext: EglBase.Context,
    private val onStatus: (String) -> Unit,
    private val onVideoDisplayed: () -> Unit,
    private val onVideoUnavailable: () -> Unit,
    private val onAudioReceived: () -> Unit,
) {
    companion object {
        const val PORT = 38433
        const val VERSION = 1
        private const val TAG = "Ps2MobileTv"
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var socket: Socket? = null
    @Volatile
    private var writer: java.io.BufferedWriter? = null
    private var peer: PeerConnection? = null
    private var factory: PeerConnectionFactory? = null
    @Volatile
    private var videoTrack: VideoTrack? = null
    private var audioTrack: AudioTrack? = null
    @Volatile private var ended = false
    private var answerReady = false
    @Volatile private var firstFrameDisplayed = false
    private val firstAudioReceived = AtomicBoolean(false)
    @Volatile private var connectionReady = false

    fun connectWifi(host: String, port: Int, pin: String) {
        end("Recherche...")
        ended = false
        thread(name = "tv-signaling", isDaemon = true) {
            val tcp = Socket()
            try {
                tcp.tcpNoDelay = true
                tcp.connect(InetSocketAddress(host, port), 5_000)
                if (ended) return@thread
                socket = tcp
                writer = tcp.outputStream.bufferedWriter()
                if (ended) return@thread
                main.post { if (!ended) onStatus("Connecté au téléphone") }
                tcp.inputStream.bufferedReader().use { reader ->
                    while (!ended) {
                        val line = reader.readLine() ?: break
                        val message = try {
                            JSONObject(line)
                        } catch (error: org.json.JSONException) {
                            Log.w(TAG, "Ignoring malformed TV signaling message", error)
                            continue
                        }
                        main.post { if (!ended) onSignal(message, pin) }
                    }
                }
                if (!ended) main.post { if (!ended) onStatus("Connexion perdue") }
            } catch (error: Exception) {
                if (!ended) {
                    Log.w(TAG, "LAN signaling failed", error)
                    main.post { if (!ended) onStatus("Impossible de joindre le téléphone") }
                }
            } finally {
                runCatching { tcp.close() }
                if (socket === tcp) {
                    socket = null
                    writer = null
                }
            }
        }
    }

    fun connectLobby(code: String) {
        end("Recherche...")
        ended = false
        thread(name = "tv-lobby", isDaemon = true) {
            if (ended) return@thread
            val offer = LobbyClient.offer(code)
            if (ended) return@thread
            if (offer == null) {
                main.post { if (!ended) onStatus("Code invalide ou session expirée") }
                return@thread
            }
            main.post {
                if (ended) return@post
                createAnswer(offer.optString("sdp")) { answer ->
                    thread(name = "tv-lobby-answer", isDaemon = true) {
                        if (!ended) {
                            val sent = LobbyClient.answer(code, answer)
                            main.post {
                                if (!ended) onStatus(if (sent) "Réception en cours" else "Réponse refusée")
                            }
                        }
                    }
                }
            }
        }
    }

    fun connectOffer(offer: JSONObject) {
        end("Recherche...")
        ended = false
        createAnswer(offer.optString("sdp")) { answer ->
            send(answer)
        }
    }

    fun end(status: String = "Déconnecté") {
        ended = true
        connectionReady = false
        firstFrameDisplayed = false
        firstAudioReceived.set(false)
        videoTrack?.removeSink(renderer)
        peer?.let {
            it.close()
            it.dispose()
        }
        peer = null
        runCatching { socket?.close() }
        socket = null
        writer = null
        synchronized(this) {
            audioTrack?.stop()
            audioTrack?.release()
            audioTrack = null
        }
        videoTrack?.dispose()
        videoTrack = null
        factory?.dispose()
        factory = null
        main.post {
            onVideoUnavailable()
            onStatus(status)
        }
    }

    fun onFirstFrameRendered() {
        if (ended || !connectionReady || videoTrack == null || firstFrameDisplayed) return
        firstFrameDisplayed = true
        main.post {
            if (!ended && firstFrameDisplayed) {
                onVideoDisplayed()
                onStatus("Image affichée sur la télévision")
            }
        }
    }

    private fun onSignal(message: JSONObject, pin: String) {
        if (ended) return
        when (message.optString("t")) {
            "challenge" -> {
                val nonce = message.optString("nonce")
                val proof = localPinProof(pin, nonce)
                if (proof == null) {
                    end("Code Wi-Fi invalide")
                    return
                }
                send(
                    JSONObject()
                        .put("t", "hello")
                        .put("v", VERSION)
                        .put("name", "PS2 MOBILE TV")
                        .put("role", "tv")
                        .put("qos", false)
                        .put("proof", proof),
                )
            }
            "offer" -> createAnswer(message.optString("sdp")) { answer ->
                send(answer)
            }
            "bye" -> end(if (message.optString("reason") == "pin") "Code Wi-Fi incorrect" else "Session terminée")
        }
    }

    private fun localPinProof(pin: String, challenge: String): String? {
        if (pin.length != 6 || pin.any { it !in '0'..'9' }) return null
        if (challenge.length != 43) return null
        val nonce = runCatching { java.util.Base64.getUrlDecoder().decode(challenge) }.getOrNull()
            ?.takeIf { it.size == 32 } ?: return null
        val password = pin.toCharArray()
        val keySpec = PBEKeySpec(password, nonce, 50_000, 256)
        password.fill('\u0000')
        val key = try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(keySpec).encoded
        } finally {
            keySpec.clearPassword()
        }
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(nonce))
        } finally {
            key.fill(0)
        }
    }

    private fun send(message: JSONObject) {
        if (ended) return
        val tcpWriter = writer ?: return
        thread(name = "tv-signal-write", isDaemon = true) {
            runCatching {
                tcpWriter.write(message.toString())
                tcpWriter.write("\n")
                tcpWriter.flush()
            }.onFailure {
                if (!ended) main.post { if (!ended) onStatus("Connexion perdue") }
            }
        }
    }

    private fun createAnswer(offerSdp: String, onAnswer: (JSONObject) -> Unit) {
        if (ended || peer != null || offerSdp.isBlank()) return
        answerReady = false
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions(),
        )
        val peerFactory = PeerConnectionFactory.builder()
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglContext))
            .createPeerConnectionFactory()
        factory = peerFactory

        val rtcConfig = PeerConnection.RTCConfiguration(
            listOf(
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
                PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
            ),
        ).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }

        val pc = peerFactory.createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                main.post {
                    if (ended) return@post
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED -> {
                            connectionReady = true
                            Log.i(TAG, "WebRTC connected; waiting for the first rendered video frame")
                            onStatus(
                                if (firstFrameDisplayed) "Image affichée sur la télévision"
                                else "WebRTC établi, en attente de la première image",
                            )
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED -> {
                            connectionReady = false
                            Log.w(TAG, "WebRTC disconnected; waiting for reconnection")
                            firstFrameDisplayed = false
                            firstAudioReceived.set(false)
                            onVideoUnavailable()
                            onStatus("Reconnexion...")
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            connectionReady = false
                            Log.e(TAG, "WebRTC connection failed")
                            firstFrameDisplayed = false
                            firstAudioReceived.set(false)
                            onVideoUnavailable()
                            onStatus("Connexion perdue")
                        }
                        else -> {
                            connectionReady = false
                            onStatus("Connexion WebRTC")
                        }
                    }
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) {
                    main.post { if (!ended) sendAnswerIfReady(onAnswer) }
                }
            }
            override fun onIceCandidate(candidate: org.webrtc.IceCandidate?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out org.webrtc.IceCandidate>?) {}
            override fun onAddStream(stream: org.webrtc.MediaStream?) {}
            override fun onRemoveStream(stream: org.webrtc.MediaStream?) {}
            override fun onDataChannel(channel: DataChannel) {
                if (!ended && channel.label() == "audio") registerAudio(channel)
            }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) {
                if (ended) return
                val track = receiver?.track() as? VideoTrack ?: return
                videoTrack = track
                Log.i(TAG, "Received remote video track")
                main.post {
                    if (ended) return@post
                    onStatus("Piste vidéo reçue, en attente de la première image")
                    track.addSink(renderer)
                }
            }
            override fun onTrack(transceiver: RtpTransceiver?) {
                if (ended) return
                val track = transceiver?.receiver?.track() as? VideoTrack ?: return
                videoTrack = track
                Log.i(TAG, "Received remote video track")
                main.post {
                    if (ended) return@post
                    onStatus("Piste vidéo reçue, en attente de la première image")
                    track.addSink(renderer)
                }
            }
        })
        if (pc == null) {
            onStatus("Impossible de créer WebRTC")
            return
        }
        peer = pc
        pc.setRemoteDescription(
            TvSdpObserver(
                onSet = remoteDescriptionSet@{
                    if (ended) return@remoteDescriptionSet
                    pc.createAnswer(
                        TvSdpObserver(
                            onCreate = answerCreated@{ description ->
                                if (ended) return@answerCreated
                                pc.setLocalDescription(
                                    TvSdpObserver(
                                        onSet = localDescriptionSet@{
                                            if (ended) return@localDescriptionSet
                                            answerReady = true
                                            main.postDelayed({ sendAnswerIfReady(onAnswer) }, 4_000)
                                        },
                                    ),
                                    description,
                                )
                            },
                            onFailure = { if (!ended) main.post { if (!ended) onStatus("Échec de la création de la réponse") } },
                        ),
                        MediaConstraints(),
                    )
                },
                onFailure = { if (!ended) main.post { if (!ended) onStatus("Échec de la négociation vidéo") } },
            ),
            SessionDescription(SessionDescription.Type.OFFER, offerSdp),
        )
    }

    private fun sendAnswerIfReady(onAnswer: (JSONObject) -> Unit) {
        if (ended || !answerReady || peer == null) return
        val description = peer?.localDescription ?: return
        answerReady = false
        onAnswer(
            JSONObject()
                .put("t", "answer")
                .put("v", VERSION)
                .put("name", "PS2 MOBILE TV")
                .put("role", "tv")
                .put("audio", "pcm")
                .put("sdp", description.description),
        )
    }

    private fun registerAudio(channel: DataChannel) {
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {}
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (ended) return
                val data = buffer.data
                if (!data.hasRemaining()) return
                val copy = data.asReadOnlyBuffer().duplicate().order(ByteOrder.LITTLE_ENDIAN)
                val type = copy.get()
                if (type.toInt() == 7) {
                    main.post {
                        if (!ended && videoTrack == null && !firstFrameDisplayed) {
                            onStatus("En attente de l'approbation de l'hôte")
                        }
                    }
                    return
                }
                if (type.toInt() != 2 || data.remaining() <= 8) return
                copy.position(8)
                val pcm = ByteArray(copy.remaining())
                copy.get(pcm)
                if (pcm.isNotEmpty() && connectionReady && firstAudioReceived.compareAndSet(false, true)) {
                    main.post { if (!ended && connectionReady) onAudioReceived() }
                }
                enqueuePcm(pcm)
            }
        })
    }

    private fun enqueuePcm(pcm: ByteArray) {
        if (ended || pcm.isEmpty()) return
        synchronized(this) {
            if (ended) return
            if (audioTrack == null) {
                val min = AudioTrack.getMinBufferSize(
                    48_000,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT,
                )
                audioTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_GAME)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(48_000)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    )
                    .setBufferSizeInBytes(maxOf(min * 2, pcm.size * 8))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                audioTrack?.play()
            }
            audioTrack?.write(pcm, 0, pcm.size)
        }
    }
}
