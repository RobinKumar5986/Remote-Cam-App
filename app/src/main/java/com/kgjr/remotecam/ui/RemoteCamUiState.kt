package com.kgjr.remotecam.ui

import com.kgjr.remotecam.core.model.DeviceState
import com.kgjr.remotecam.core.model.LatencyMode
import com.kgjr.remotecam.core.model.P2pInfo
import com.kgjr.remotecam.core.model.PicturePreset
import com.kgjr.remotecam.core.model.PictureSettings
import com.kgjr.remotecam.core.model.QualityChoice
import com.kgjr.remotecam.core.model.SavedCamera
import com.kgjr.remotecam.core.model.ScannedDevice
import com.kgjr.remotecam.core.model.WifiStatus
import com.kgjr.remotecam.data.ble.BleLink
import com.kgjr.remotecam.data.cloud.CloudLink
import com.kgjr.remotecam.data.p2p.PublicEndpoint
import com.kgjr.remotecam.data.stream.LinkStats
import com.kgjr.remotecam.data.stream.StreamStatus
import com.kgjr.remotecam.data.wifi.PhoneWifi

enum class PairingStatus { Idle, Reading, Saved, WindowClosed, NoCloud, Failed }

// How the phone's address reaches the camera before the direct link starts.
enum class SignalVia(val label: String) { Auto("Auto"), Bluetooth("Bluetooth"), Internet("Internet") }

data class RemoteCamUiState(
    val bluetoothOn: Boolean = true,
    val scanning: Boolean = false,
    val scanError: String? = null,
    val devices: List<ScannedDevice> = emptyList(),
    val selected: ScannedDevice? = null,
    val lastDeviceAddress: String? = null,
    val bleLink: BleLink = BleLink.Disconnected,
    val device: DeviceState? = null,
    val ssid: String = "",
    val password: String = "",
    val editingWifi: Boolean = false,
    val sendingWifi: Boolean = false,
    val refreshingWifi: Boolean = false,
    val phoneWifi: PhoneWifi? = null,
    val notice: String? = null,
    val stream: StreamStatus = StreamStatus.Idle,
    val fps: Int = 0,
    val quality: QualityChoice = QualityChoice.Auto,
    val activeLevel: String = "",
    val latency: LatencyMode = LatencyMode.Balanced,
    val link: LinkStats = LinkStats(),
    val picturePreset: PicturePreset = PicturePreset.Default,
    val picture: PictureSettings = PicturePreset.Default.settings ?: PictureSettings(),
    val cameraP2p: P2pInfo? = null,
    val phoneEndpoint: PublicEndpoint? = null,
    val remotePhase: String = "",
    val remoteActive: Boolean = false,
    val useMobileData: Boolean = false,
    val cameras: List<SavedCamera> = emptyList(),
    val activeCamera: SavedCamera? = null,
    val remoteOnly: Boolean = false,
    val pairing: PairingStatus = PairingStatus.Idle,
    val signalVia: SignalVia = SignalVia.Auto,
    val cloudLink: CloudLink = CloudLink.Off,
    val cameraOnline: Boolean? = null,
    val videoNote: String? = null,
    val ownSessionId: String? = null,
) {
    val showWifiForm: Boolean
        get() = editingWifi || device?.wifi == WifiStatus.Idle || device?.wifi == WifiStatus.Failed

    val canSendWifi: Boolean
        get() = ssid.isNotBlank() && ssid.length <= 32 && password.length <= 64 && !sendingWifi

    val isStreaming: Boolean
        get() = stream is StreamStatus.Streaming

    val isStreamBusy: Boolean
        get() = stream is StreamStatus.Connecting || stream is StreamStatus.Reconnecting

    val wantsVideo: Boolean
        get() = isStreaming || isStreamBusy

    val bleReady: Boolean
        get() = bleLink == BleLink.Ready

    // Frames or a welcome on the direct link prove the camera is on, whatever the broker's flag says.
    val cameraLive: Boolean
        get() = remoteActive && (stream is StreamStatus.Streaming || stream is StreamStatus.Ready)

    val cameraReachable: Boolean?
        get() = if (cameraLive) true else cameraOnline

    // The camera serves one viewer at a time. If it reports a session that isn't ours, another phone has it.
    val cameraInUse: Boolean
        get() {
            val ours = remoteActive || (stream !is StreamStatus.Idle && stream !is StreamStatus.Error)
            if (ours) return false
            val lanBusy = device?.stream == "streaming" || device?.stream == "ready"
            val p2p = cameraP2p
            val remoteBusy = (p2p?.state == "connected" || p2p?.state == "streaming") &&
                !(p2p.sessionId.isNotBlank() && p2p.sessionId == ownSessionId)
            return lanBusy || remoteBusy
        }

    val internetReady: Boolean
        get() = activeCamera != null && cloudLink == CloudLink.Online && cameraReachable == true

    val canSendCommands: Boolean
        get() = bleReady || internetReady

    val canShowCamera: Boolean
        get() = device != null && !showWifiForm && (device.isReachable || (remoteOnly && device.isOnline))

    // The channel the next remote link will actually use, or null if the chosen one isn't available.
    val signalRoute: SignalVia?
        get() = when (signalVia) {
            SignalVia.Bluetooth -> SignalVia.Bluetooth.takeIf { bleReady }
            SignalVia.Internet -> SignalVia.Internet.takeIf { internetReady }
            SignalVia.Auto -> when {
                bleReady -> SignalVia.Bluetooth
                internetReady -> SignalVia.Internet
                else -> null
            }
        }

    val signalProblem: String
        get() = when {
            signalVia == SignalVia.Bluetooth -> "Bluetooth isn't connected. Move closer, or switch to Internet."
            activeCamera == null -> "This camera isn't saved for remote access yet. Pair it over Bluetooth first."
            cloudLink is CloudLink.Failed -> cloudLink.reason
            cloudLink != CloudLink.Online -> "Still connecting to the signaling broker. Try again in a moment."
            cameraReachable == false -> "The camera is offline."
            else -> "Waiting for the camera to report in through the broker."
        }

    fun cleared() = copy(
        selected = null, device = null, cameraP2p = null, remoteOnly = false, activeCamera = null,
        pairing = PairingStatus.Idle, editingWifi = false, sendingWifi = false, notice = null, videoNote = null,
    )
}
