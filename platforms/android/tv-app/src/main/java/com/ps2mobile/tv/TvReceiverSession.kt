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
import kotlin.concurrent.thread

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
) {
    companion object {
        const val PORT = 38433
        const val VERSION = 1
        private const val TAG = "Ps2MobileTv"
    }

    private val main = Handler(Looper.getMainLooper())
    private var socket: Socket? = null
    private var writer: java.io.BufferedWriter? = null
    private var peer: PeerConnection? = null
    private var factory: PeerConnectionFactory? = null
    private var videoTrack: VideoTrack? = null
    private var audioTrack: AudioTrack? = null
    @Volatile private var ended = false
    private var answerReady = false
    @Volatile private var firstFrameDisplayed = false

    fun connectWifi(host: String, port: Int) {
        end("Recherche...")
        ended = false
        thread(name = "tv-signaling", isDaemon = true) {
            try {
                val tcp = Socket()
                tcp.tcpNoDelay = true
                tcp.connect(InetSocketAddress(host, port), 5_000)
                socket = tcp
                writer = tcp.outputStream.bufferedWriter()
                main.post { onStatus("Connecté au téléphone") }
                send(JSONObject().put("t", "hello").put("v", VERSION).put("name", "PS2 MOBILE TV").put("role", "tv").put("qos", false))
                tcp.inputStream.bufferedReader().use { reader ->
                    while (!ended) {
                        val line = reader.readLine() ?: break
                        val message = runCatching { JSONObject(line) }.getOrNull() ?: continue
                        main.post { onSignal(message) }
                    }
                }
            } catch (error: Exception) {
                Log.w(TAG, "LAN signaling failed", error)
                main.post { onStatus("Impossible de joindre le téléphone") }
            }
        }
    }

    fun connectLobby(code: String) {
        end("Recherche...")
        ended = false
        thread(name = "tv-lobby", isDaemon = true) {
            val offer = LobbyClient.offer(code)
            if (offer == null) {
                main.post { onStatus("Code invalide ou session expirée") }
                return@thread
            }
            main.post {
                createAnswer(offer.optString("sdp")) { answer ->
                    thread(name = "tv-lobby-answer", isDaemon = true) {
                        val sent = LobbyClient.answer(code, answer)
                        main.post { onStatus(if (sent) "Réception en cours" else "Réponse refusée") }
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
        firstFrameDisplayed = false
        videoTrack?.removeSink(renderer)
        peer?.let {
            it.close()
            it.dispose()
        }
        peer = null
        runCatching { socket?.close() }
        socket = null
        writer = null
        audioTrack?.stop()
        audioTrack?.release()
        audioTrack = null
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
        if (ended || videoTrack == null || firstFrameDisplayed) return
        firstFrameDisplayed = true
        main.post {
            if (!ended && firstFrameDisplayed) {
                onVideoDisplayed()
                onStatus("Image affichée sur la télévision")
            }
        }
    }

    private fun onSignal(message: JSONObject) {
        when (message.optString("t")) {
            "offer" -> createAnswer(message.optString("sdp")) { answer ->
                send(answer)
            }
            "bye" -> end("Session terminée")
        }
    }

    private fun send(message: JSONObject) {
        val tcpWriter = writer ?: return
        thread(name = "tv-signal-write", isDaemon = true) {
            runCatching {
                tcpWriter.write(message.toString())
                tcpWriter.write("\n")
                tcpWriter.flush()
            }.onFailure {
                main.post { onStatus("Connexion perdue") }
            }
        }
    }

    private fun createAnswer(offerSdp: String, onAnswer: (JSONObject) -> Unit) {
        if (peer != null || offerSdp.isBlank()) return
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
                    when (state) {
                        PeerConnection.IceConnectionState.CONNECTED -> {
                            Log.i(TAG, "WebRTC connected; waiting for the first rendered video frame")
                            onStatus(
                                if (firstFrameDisplayed) "Image affichée sur la télévision"
                                else "WebRTC établi, en attente de la première image",
                            )
                        }
                        PeerConnection.IceConnectionState.DISCONNECTED -> {
                            Log.w(TAG, "WebRTC disconnected; waiting for reconnection")
                            firstFrameDisplayed = false
                            onVideoUnavailable()
                            onStatus("Reconnexion...")
                        }
                        PeerConnection.IceConnectionState.FAILED -> {
                            Log.e(TAG, "WebRTC connection failed")
                            firstFrameDisplayed = false
                            onVideoUnavailable()
                            onStatus("Connexion perdue")
                        }
                        else -> onStatus("Connexion WebRTC")
                    }
                }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) main.post { sendAnswerIfReady(onAnswer) }
            }
            override fun onIceCandidate(candidate: org.webrtc.IceCandidate?) {}
            override fun onIceCandidatesRemoved(candidates: Array<out org.webrtc.IceCandidate>?) {}
            override fun onAddStream(stream: org.webrtc.MediaStream?) {}
            override fun onRemoveStream(stream: org.webrtc.MediaStream?) {}
            override fun onDataChannel(channel: DataChannel) {
                if (channel.label() == "audio") registerAudio(channel)
            }
            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) {
                val track = receiver?.track() as? VideoTrack ?: return
                videoTrack = track
                Log.i(TAG, "Received remote video track")
                main.post {
                    onStatus("Piste vidéo reçue, en attente de la première image")
                    track.addSink(renderer)
                }
            }
            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track() as? VideoTrack ?: return
                videoTrack = track
                Log.i(TAG, "Received remote video track")
                main.post {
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
                onSet = {
                    pc.createAnswer(
                        TvSdpObserver(
                            onCreate = { description ->
                                pc.setLocalDescription(
                                    TvSdpObserver(
                                        onSet = {
                                            answerReady = true
                                            main.postDelayed({ sendAnswerIfReady(onAnswer) }, 4_000)
                                        },
                                    ),
                                    description,
                                )
                            },
                            onFailure = { main.post { onStatus("Échec de la création de la réponse") } },
                        ),
                        MediaConstraints(),
                    )
                },
                onFailure = { main.post { onStatus("Échec de la négociation vidéo") } },
            ),
            SessionDescription(SessionDescription.Type.OFFER, offerSdp),
        )
    }

    private fun sendAnswerIfReady(onAnswer: (JSONObject) -> Unit) {
        if (!answerReady || peer == null) return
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
                val data = buffer.data
                if (data.remaining() <= 8) return
                val copy = data.asReadOnlyBuffer().duplicate().order(ByteOrder.LITTLE_ENDIAN)
                val type = copy.get()
                if (type.toInt() != 2) return
                copy.position(8)
                val pcm = ByteArray(copy.remaining())
                copy.get(pcm)
                enqueuePcm(pcm)
            }
        })
    }

    private fun enqueuePcm(pcm: ByteArray) {
        if (pcm.isEmpty()) return
        synchronized(this) {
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
