package com.danucosukosuko.calllab

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import org.linphone.core.Account
import org.linphone.core.AudioDevice
import org.linphone.core.Call
import org.linphone.core.Core
import org.linphone.core.CoreListenerStub
import org.linphone.core.Factory
import org.linphone.core.Player
import org.linphone.core.PlayerListener
import org.linphone.core.RegistrationState
import org.linphone.core.TransportType
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Todo lo de VoIP: cuenta SIP, llamadas, meter audio en la llamada y recibir teclas.
 * Motor: Linphone SDK.
 */
object Phone {
    lateinit var core: Core
        private set
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()

    var registration: String = "Sin cuenta"
        private set
    var runner: Runner? = null
        private set
    var currentScriptName: String? = null
        private set
    private var recording: File? = null
    private val started = HashSet<Call>()

    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() = main.post { listeners.toList().forEach { it() } }

    val call: Call? get() = if (::core.isInitialized) core.currentCall ?: core.calls.firstOrNull() else null

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val f = Factory.instance()
        f.setDebugMode(false, "CallLab")
        core = f.createCore(null, null, app)
        core.useFiles = !Cfg.useMic          // sin micrófono: el audio sale solo de los archivos
        core.playFile = null
        core.isNativeRingingEnabled = false
        core.useRfc2833ForDtmf = true
        core.useInfoForDtmf = true
        core.isEchoCancellationEnabled = false // no hace falta sin micro y estropea los audios
        core.setUserAgent("CallLab", "1.0")
        // Escuchar en el 5060 para poder recibir llamadas directas por IP en la WiFi
        core.transports = core.transports.apply { udpPort = 5060; tcpPort = 5060; tlsPort = 0 }
        core.addListener(listener)
        core.start()
        applyAccount()
    }

    /** Cambia entre micrófono real o solo audios (se aplica a la próxima llamada). */
    fun setUseMic(on: Boolean) {
        Cfg.useMic = on
        core.useFiles = !on
    }

    fun applyAccount() {
        core.clearAccounts()
        core.clearAllAuthInfo()
        val user = Cfg.sipUser.trim()
        val domain = Cfg.sipDomain.trim()
        if (user.isEmpty() || domain.isEmpty()) {
            registration = "Sin cuenta SIP"
            changed(); return
        }
        val f = Factory.instance()
        val auth = f.createAuthInfo(user, null, Cfg.sipPass, null, null, domain, null)
        val params = core.createAccountParams()
        val identity = f.createAddress("sip:$user@$domain") ?: run {
            registration = "Dirección SIP no válida"; changed(); return
        }
        identity.displayName = Cfg.displayName
        params.identityAddress = identity
        val server = Cfg.sipProxy.trim().ifEmpty { domain }
        val address = f.createAddress("sip:$server")
        address?.transport = when (Cfg.sipTransport) {
            "TCP" -> TransportType.Tcp
            "TLS" -> TransportType.Tls
            else -> TransportType.Udp
        }
        params.serverAddress = address
        params.isRegisterEnabled = true
        val account = core.createAccount(params)
        core.addAuthInfo(auth)
        core.addAccount(account)
        core.defaultAccount = account
        registration = "Conectando…"
        changed()
    }

    fun localIp(): String {
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses) if (a is Inet4Address && !a.isLoopbackAddress) return a.hostAddress ?: ""
            }
        } catch (_: Exception) { }
        @Suppress("DEPRECATION")
        val ip = (app.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.connectionInfo?.ipAddress ?: 0
        return if (ip == 0) "" else "${ip and 0xff}.${ip shr 8 and 0xff}.${ip shr 16 and 0xff}.${ip shr 24 and 0xff}"
    }

    /**
     * Llama. target puede ser un número (por la cuenta SIP), una dirección sip:… o una IP.
     * scriptName = guion que se ejecuta al descolgar (o null para controlarlo a mano).
     */
    fun dial(target: String, scriptName: String?, direct: Boolean): String? {
        val t = target.trim()
        if (t.isEmpty()) return "Escribe un número o una dirección"
        val uri = when {
            t.startsWith("sip:") || t.startsWith("sips:") -> t
            direct -> "sip:calllab@$t"
            else -> null
        }
        val addr = if (uri != null) core.interpretUrl(uri, false) else core.interpretUrl(t, true)
        addr ?: return "No entiendo «$t»"
        if (!direct && uri == null && core.defaultAccount == null) return "Configura antes la cuenta SIP en Ajustes"
        val params = core.createCallParams(null) ?: return "No se pudo preparar la llamada"
        params.isVideoEnabled = false
        if (Cfg.record) {
            recording = Storage.newRecordingFile(t)
            params.recordFile = recording!!.absolutePath
        }
        currentScriptName = scriptName
        Log.add("📞 Llamando a ${addr.asStringUriOnly()}" + (scriptName?.let { " con «$it»" } ?: ""))
        core.inviteAddressWithParams(addr, params) ?: return "La llamada no ha salido"
        LabService.start(app)
        return null
    }

    fun hangup() { call?.terminate() }

    fun answer(call: Call) {
        val params = core.createCallParams(call)
        if (params != null && Cfg.record) {
            recording = Storage.newRecordingFile(call.remoteAddress.username ?: "entrante")
            params.recordFile = recording!!.absolutePath
        }
        if (params != null) call.acceptWithParams(params) else call.accept()
    }

    fun setSpeaker(on: Boolean) {
        val c = call ?: return
        val type = if (on) AudioDevice.Type.Speaker else AudioDevice.Type.Earpiece
        core.audioDevices.firstOrNull { it.type == type }?.let { c.outputAudioDevice = it }
        changed()
    }

    fun isSpeaker(): Boolean = call?.outputAudioDevice?.type == AudioDevice.Type.Speaker

    /** Lo que se oye por aquí (el otro lado). Silenciarlo no afecta a la llamada. */
    fun setListen(on: Boolean) { call?.speakerMuted = !on; changed() }
    fun isListening(): Boolean = call?.speakerMuted != true

    // --------- Control manual durante la llamada ---------

    fun stopScript() { runner?.stop(); runner = null; changed() }

    fun runScript(name: String) {
        val c = call ?: return
        val text = Storage.loadScript(name)
        val script = try { ScriptParser.parse(text) } catch (e: ScriptError) { Log.add("⚠ $name: ${e.message}"); return }
        runner?.stop()
        currentScriptName = name
        Log.add("▶ Guion «$name»")
        val r = Runner(script, CallOutput(c), mutableMapOf("numero" to (c.remoteAddress.username ?: "")),
            onNode = { changed() }, onEnd = { runner = null; changed() })
        runner = r
        r.start()
        changed()
    }

    fun sayNow(text: String) {
        val c = call ?: return
        stopScript()
        Tts.synth(text, "es-ES", 1f, 1f) { f -> if (f != null) CallOutput(c).play(f) {} }
        Log.add("🗣 (a mano) $text")
    }

    fun playNow(f: File) {
        val c = call ?: return
        stopScript()
        CallOutput(c).play(f) {}
        Log.add("🔊 (a mano) ${f.name}")
    }

    fun sendDtmf(d: String) { call?.sendDtmfs(d); Log.add("⌨ Enviando $d") }

    // --------- Eventos de Linphone ---------

    private val listener = object : CoreListenerStub() {
        override fun onAccountRegistrationStateChanged(core: Core, account: Account, state: RegistrationState, message: String) {
            registration = when (state) {
                RegistrationState.Ok -> "✅ Conectado como ${account.params.identityAddress?.username}"
                RegistrationState.Progress -> "Conectando…"
                RegistrationState.Failed -> "❌ Error: $message"
                RegistrationState.Cleared, RegistrationState.None -> "Desconectado"
                else -> state.name
            }
            Log.add("SIP: $registration")
            changed()
        }

        override fun onCallStateChanged(core: Core, call: Call, state: Call.State, message: String) {
            when (state) {
                Call.State.IncomingReceived -> {
                    val who = call.remoteAddress.asStringUriOnly()
                    Log.add("📲 Llamada entrante de $who")
                    LabService.start(app)
                    if (Cfg.autoAnswer && Cfg.autoScript.isNotBlank()) {
                        currentScriptName = Cfg.autoScript
                        main.postDelayed({
                            if (call.state == Call.State.IncomingReceived) { Log.add("Contestando automáticamente"); answer(call) }
                        }, Cfg.autoDelay * 1000L)
                    } else {
                        currentScriptName = null
                    }
                }
                Call.State.StreamsRunning -> {
                    if (started.add(call)) {
                        Log.add("✅ Conectada")
                        if (Cfg.record) call.startRecording()
                        currentScriptName?.let { runScript(it) }
                    }
                }
                Call.State.Error -> Log.add("❌ Error en la llamada: $message")
                Call.State.End -> Log.add("📴 Llamada terminada (${call.duration} s)")
                Call.State.Released -> {
                    started.remove(call)
                    runner?.stop(); runner = null
                    recording?.let { Storage.publishRecording(it) }
                    recording = null
                    if (core.callsNb == 0 && !Cfg.autoAnswer) LabService.stop(app)
                }
                else -> {}
            }
            changed()
        }

        override fun onDtmfReceived(core: Core, call: Call, dtmf: Int) {
            val c = dtmf.toChar()
            val r = runner
            if (r != null) r.onDigit(c) else Log.add("☎ Tecla $c")
            changed()
        }
    }

    /** Salida de audio hacia la llamada: el reproductor de Linphone mete el WAV en la llamada. */
    private class CallOutput(private val call: Call) : Output {
        private val player: Player? get() = call.player

        override fun play(file: File, onDone: () -> Unit) {
            val p = player ?: return onDone()
            PlayerHub.attach(p)
            p.close()
            if (p.open(file.absolutePath) != 0) {
                Log.add("⚠ No se pudo abrir ${file.name}")
                return onDone()
            }
            PlayerHub.onEof = onDone
            p.start()
        }

        override fun stopPlayback() {
            PlayerHub.onEof = null
            player?.let { it.pause(); it.close() }
        }

        override fun sendDtmf(digits: String) { call.sendDtmfs(digits.replace(",", "")) }
        override fun hangup() { Handler(Looper.getMainLooper()).postDelayed({ call.terminate() }, 300) }
    }

    /** Un único listener por reproductor, para no acumularlos. */
    private object PlayerHub : PlayerListener {
        var onEof: (() -> Unit)? = null
        private val attached = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Player, Boolean>())
        fun attach(p: Player) { if (attached.add(p)) p.addListener(this) }
        override fun onEofReached(player: Player) {
            val cb = onEof; onEof = null
            Handler(Looper.getMainLooper()).post { cb?.invoke() }
        }
    }
}
