package com.momoandmimi.share

import android.content.Context
import android.content.ContentValues
import android.os.Environment
import android.provider.MediaStore
import java.net.URLConnection
import android.bluetooth.BluetoothAdapter
import android.location.LocationManager
import android.os.Build
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import java.io.File
import java.io.FileOutputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import android.util.Base64
import org.json.JSONObject
import java.util.concurrent.Executors

data class NearbyPeer(val id: String, val name: String)
data class PendingPeerRequest(val id: String, val name: String, val digits: String)
data class ReceivedShareFile(val id: Long, val name: String, val file: File)
data class TransferHistoryItem(val id: Long, val name: String, val direction: String, val success: Boolean, val bytes: Long?)

class NearbyManager(private val context: Context) {
    private val client = Nearby.getConnectionsClient(context.applicationContext)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    val peers = mutableStateListOf<NearbyPeer>()
    val qrPayload = mutableStateOf<String?>(null)
    private var pendingQrToken: String? = null
    private var discoveryAttempt = 0
    private var localQrToken: String? = null
    private var shakeMode = false
    private var localShaken = false
    private var shakeToken = ""
    private var shakeConnectAttempted = false
    val receivedFiles = mutableStateListOf<ReceivedShareFile>()
    val transferHistory = mutableStateListOf<TransferHistoryItem>()
    var status = mutableStateOf("Not connected")
        private set
    var transferProgress = mutableStateOf(0)
        private set
    var transferLabel = mutableStateOf("")
        private set
    var transferredBytes = mutableStateOf(0L)
        private set
    var totalTransferBytes = mutableStateOf(0L)
        private set
    var transferSpeedBytesPerSecond = mutableStateOf(0L)
        private set
    var transferEtaSeconds = mutableStateOf<Long?>(null)
        private set
    private var speedWindowStartedAt = 0L
    private var speedWindowBytes = 0L
    var pendingRequest = mutableStateOf<PendingPeerRequest?>(null)
        private set
    var connectedPeer = mutableStateOf<String?>(null)
        private set
    private var incomingName = "Received file"
    private var incomingMime = "application/octet-stream"
    private data class OutgoingItem(val uri: Uri, val name: String)
    private val outgoingQueue = java.util.ArrayDeque<OutgoingItem>()
    private var sending = false
    private var lastOutgoingSuccess = false
    val completedTransferCount = mutableStateOf(0)
    val queuedCount = mutableStateOf(0)
    val isSending = mutableStateOf(false)
    private var activeFilePayloadId: Long? = null
    private var activeMetadataPayloadId: Long? = null
    private var activeEndpointId: String? = null
    private var activeCachedFile: File? = null
    private val pendingIncoming = mutableMapOf<Long, Pair<String, Uri>>()
    private val receivedDirectory = File(context.filesDir, "received").apply { mkdirs() }
    private val receivedPrefs = context.applicationContext.getSharedPreferences("received_file_history", Context.MODE_PRIVATE)
    private val historyPrefs = context.applicationContext.getSharedPreferences("transfer_history", Context.MODE_PRIVATE)

    init { restoreReceivedFiles(); restoreTransferHistory() }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    val raw = payload.asBytes()?.toString(Charsets.UTF_8).orEmpty()
                    val metadata = runCatching { JSONObject(raw) }.getOrNull()
                    if (metadata != null) {
                        incomingName = metadata.optString("name", "Received file").take(180)
                        incomingMime = metadata.optString("mime", "application/octet-stream")
                    } else {
                        incomingName = raw.ifBlank { "Received file" }.take(180)
                        incomingMime = incomingMimeType(incomingName)
                    }
                }
                Payload.Type.FILE -> {
                    val source = payload.asFile()?.asUri() ?: return
                    val name = ensureFileExtension(incomingName, incomingMime)
                    pendingIncoming[payload.id] = name to source
                    transferLabel.value = name
                    transferProgress.value = 0
                    transferredBytes.value = 0L
                    totalTransferBytes.value = 0L
                    transferSpeedBytesPerSecond.value = 0L
                    transferEtaSeconds.value = null
                    speedWindowStartedAt = System.currentTimeMillis()
                    speedWindowBytes = 0L
                    status.value = "Receiving $name…"
                }
                else -> Unit
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.payloadId == activeMetadataPayloadId) {
                when (update.status) {
                    PayloadTransferUpdate.Status.SUCCESS -> startFilePayload()
                    PayloadTransferUpdate.Status.FAILURE -> {
                        status.value = "Could not send file details"
                        finishOutgoingItem()
                    }
                    PayloadTransferUpdate.Status.CANCELED -> {
                        status.value = "File details transfer canceled"
                        finishOutgoingItem()
                    }
                    else -> Unit
                }
                return
            }
            val incoming = pendingIncoming[update.payloadId]
            if (incoming != null) {
                val total = update.totalBytes
                updateTransferMetrics(update.bytesTransferred, total)
                transferProgress.value = if (total > 0) ((update.bytesTransferred * 100L) / total).toInt().coerceIn(0, 100) else 0
                when (update.status) {
                    PayloadTransferUpdate.Status.IN_PROGRESS -> status.value = "Receiving ${incoming.first}… ${transferProgress.value}%"
                    PayloadTransferUpdate.Status.SUCCESS -> {
                        pendingIncoming.remove(update.payloadId)
                        saveIncomingFile(incoming.first, incoming.second)
                    }
                    PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> {
                        pendingIncoming.remove(update.payloadId)
                        status.value = "Incoming transfer did not complete"
                    }
                }
                return
            }
            if (update.payloadId != activeFilePayloadId) return
            val total = update.totalBytes
            updateTransferMetrics(update.bytesTransferred, total)
            transferProgress.value = if (total > 0) ((update.bytesTransferred * 100L) / total).toInt().coerceIn(0, 100) else 0
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> status.value = "Transferring… ${transferProgress.value}%"
                PayloadTransferUpdate.Status.SUCCESS -> {
                    transferProgress.value = 100
                    status.value = "Transfer complete"
                    lastOutgoingSuccess = true
                    finishOutgoingItem()
                }
                PayloadTransferUpdate.Status.FAILURE -> {
                    status.value = "Transfer failed"
                    finishOutgoingItem()
                }
                PayloadTransferUpdate.Status.CANCELED -> {
                    status.value = "Transfer canceled"
                    finishOutgoingItem()
                }
            }
        }
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            if (shakeMode && localShaken && info.endpointName.startsWith("MOMOSHAKE:") && info.endpointName.endsWith(":SHAKEN")) {
                client.acceptConnection(endpointId, payloadCallback)
                    .addOnSuccessListener { status.value = "Shake matched. Connecting…" }
                    .addOnFailureListener { status.value = "Could not accept shake connection: ${it.localizedMessage ?: "unknown error"}" }
                return
            }
            pendingRequest.value = PendingPeerRequest(endpointId, info.endpointName, info.authenticationDigits)
            status.value = "Connection request: ${info.endpointName}"
        }
        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                connectedPeer.value = endpointId
                status.value = "Connected securely"
                pendingRequest.value = null
                qrPayload.value = null
                client.stopAdvertising()
                client.stopDiscovery()
            } else {
                connectedPeer.value = null
                status.value = "Connection was not completed"
            }
        }
        override fun onDisconnected(endpointId: String) {
            if (connectedPeer.value == endpointId) connectedPeer.value = null
            status.value = "Device disconnected"
        }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            if (info.serviceId == SERVICE_ID && peers.none { it.id == endpointId }) {
                peers.add(NearbyPeer(endpointId, info.endpointName))
                status.value = "Found ${info.endpointName}. Tap the device to connect."
                if (shakeMode && localShaken && info.endpointName.startsWith("MOMOSHAKE:") && info.endpointName.endsWith(":SHAKEN") && !shakeConnectAttempted) {
                    val remoteToken = info.endpointName.removePrefix("MOMOSHAKE:").removeSuffix(":SHAKEN")
                    if (shakeToken < remoteToken) {
                        shakeConnectAttempted = true
                        connect(NearbyPeer(endpointId, info.endpointName), "MOMOSHAKE:$shakeToken:SHAKEN")
                    }
                }
                val target = pendingQrToken
                if (target != null && info.endpointName == "MOMOQR:$target") {
                    pendingQrToken = null
                    connect(NearbyPeer(endpointId, info.endpointName), "Momo Mimi Phone")
                }
            }
        }
        override fun onEndpointLost(endpointId: String) {
            peers.removeAll { it.id == endpointId }
        }
    }

    private fun readinessIssue(): String? {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) {
            val location = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (location != null) {
                val enabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) location.isLocationEnabled
                    else location.isProviderEnabled(LocationManager.GPS_PROVIDER) || location.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
                if (!enabled) return "Turn on Location in phone settings, then try again"
            }
            val bluetooth = BluetoothAdapter.getDefaultAdapter()
            if (bluetooth != null && !bluetooth.isEnabled) return "Turn on Bluetooth, then try again"
        }
        return null
    }

    fun startAdvertising(deviceName: String) {
        readinessIssue()?.let { status.value = it; return }
        status.value = "Making this phone visible…"
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startAdvertising(deviceName, SERVICE_ID, lifecycleCallback, options)
            .addOnSuccessListener { status.value = "Visible to nearby Momo And Mimi Share devices" }
            .addOnFailureListener { status.value = "Could not start visibility: ${it.localizedMessage ?: "unknown error"}" }
    }

    fun startDiscovery() {
        readinessIssue()?.let { status.value = it; return }
        peers.clear()
        val attempt = ++discoveryAttempt
        status.value = "Searching for nearby phones…"
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, options)
            .addOnSuccessListener {
                status.value = "Searching… Keep both phones nearby with this screen open."
                main.postDelayed({
                    if (attempt == discoveryAttempt && connectedPeer.value == null && peers.isEmpty()) {
                        client.stopDiscovery()
                        status.value = "No nearby phone found. Check both phones have Bluetooth and Wi-Fi on, permissions allowed, and tap Find again."
                    }
                }, 20000)
            }
            .addOnFailureListener { status.value = "Search could not start: ${it.localizedMessage ?: "unknown error"}" }
    }

    fun startNearby(deviceName: String) {
        readinessIssue()?.let { status.value = it; return }
        peers.clear()
        val attempt = ++discoveryAttempt
        status.value = "Starting nearby mode…"
        val strategy = Strategy.P2P_CLUSTER
        val advertising = AdvertisingOptions.Builder().setStrategy(strategy).build()
        val discovery = DiscoveryOptions.Builder().setStrategy(strategy).build()
        client.stopAdvertising()
        client.stopDiscovery()
        client.startAdvertising(deviceName, SERVICE_ID, lifecycleCallback, advertising)
            .addOnSuccessListener {
                status.value = "Visible to nearby devices. Searching…"
                client.startDiscovery(SERVICE_ID, discoveryCallback, discovery)
                    .addOnSuccessListener {
                        status.value = "Searching… Keep both phones nearby with this screen open."
                        main.postDelayed({
                            if (attempt == discoveryAttempt && connectedPeer.value == null && peers.isEmpty()) {
                                client.stopDiscovery()
                                status.value = "No nearby phone found. Check Bluetooth, Wi-Fi and Nearby permissions on both phones, then tap Find again."
                            }
                        }, 20000)
                    }
                    .addOnFailureListener { status.value = "Visible, but search failed: ${it.localizedMessage ?: "unknown error"}" }
            }
            .addOnFailureListener { status.value = "Could not become visible: ${it.localizedMessage ?: "unknown error"}" }
    }

    fun startShakeMode(deviceName: String) {
        readinessIssue()?.let { status.value = it; return }
        shakeMode = true
        localShaken = false
        shakeConnectAttempted = false
        shakeToken = java.util.UUID.randomUUID().toString().replace("-", "")
        peers.clear()
        val advertising = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        val discovery = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.stopAdvertising()
        client.stopDiscovery()
        client.startAdvertising("MOMOSHAKE:$shakeToken:READY", SERVICE_ID, lifecycleCallback, advertising)
            .addOnSuccessListener {
                client.startDiscovery(SERVICE_ID, discoveryCallback, discovery)
                    .addOnSuccessListener { status.value = "Shake mode ready. Both phones must open this screen and shake." }
                    .addOnFailureListener { status.value = "Shake search failed: ${it.localizedMessage ?: "unknown error"}" }
            }
            .addOnFailureListener { status.value = "Shake mode could not start: ${it.localizedMessage ?: "unknown error"}" }
    }

    fun shakeNow() {
        if (!shakeMode || localShaken || connectedPeer.value != null) return
        localShaken = true
        status.value = "You shook. Waiting for the other phone to shake…"
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.stopAdvertising()
        client.startAdvertising("MOMOSHAKE:$shakeToken:SHAKEN", SERVICE_ID, lifecycleCallback, options)
            .addOnFailureListener { status.value = "Could not publish shake signal: ${it.localizedMessage ?: "unknown error"}" }
        peers.filter { it.name.startsWith("MOMOSHAKE:") && it.name.endsWith(":SHAKEN") }.forEach { peer ->
            val remoteToken = peer.name.removePrefix("MOMOSHAKE:").removeSuffix(":SHAKEN")
            if (shakeToken < remoteToken && !shakeConnectAttempted) {
                shakeConnectAttempted = true
                connect(peer, "MOMOSHAKE:$shakeToken:SHAKEN")
            }
        }
    }

    fun stopShakeMode() {
        shakeMode = false
        localShaken = false
        shakeConnectAttempted = false
        if (connectedPeer.value == null) {
            client.stopAdvertising()
            client.stopDiscovery()
            status.value = "Shake mode stopped"
        }
    }

    fun startQrAdvertising() {
        readinessIssue()?.let { status.value = it; return }
        val token = (100000..999999).random().toString()
        localQrToken = token
        status.value = "Starting QR receiver…"
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.stopAdvertising()
        client.stopDiscovery()
        client.startAdvertising("MOMOQR:$token", SERVICE_ID, lifecycleCallback, options)
            .addOnSuccessListener {
                qrPayload.value = "MOMOMIMI-SHARE:$token"
                status.value = "QR ready. Keep this screen open for the sender to scan."
            }
            .addOnFailureListener {
                qrPayload.value = null
                status.value = "QR could not start: ${it.localizedMessage ?: "unknown error"}"
            }
    }

    fun closeQr() {
        qrPayload.value = null
        localQrToken = null
        client.stopAdvertising()
        status.value = if (connectedPeer.value != null) "Connected securely" else "QR closed"
    }

    fun connectUsingQr(raw: String) {
        val token = raw.removePrefix("MOMOMIMI-SHARE:")
        if (!raw.startsWith("MOMOMIMI-SHARE:") || token.length != 6 || token.any { !it.isDigit() }) {
            status.value = "This is not a Momo And Mimi Share QR code"
            return
        }
        pendingQrToken = token
        peers.clear()
        val attempt = ++discoveryAttempt
        status.value = "Scanning for the phone that created this QR…"
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.stopDiscovery()
        client.startDiscovery(SERVICE_ID, discoveryCallback, options)
            .addOnSuccessListener {
                status.value = "QR accepted. Finding its phone…"
                main.postDelayed({
                    if (attempt == discoveryAttempt && connectedPeer.value == null && peers.isEmpty()) {
                        pendingQrToken = null
                        client.stopDiscovery()
                        status.value = "QR phone not found. Keep its QR screen open and make sure both phones have Bluetooth and Wi-Fi on."
                    }
                }, 20000)
            }
            .addOnFailureListener { pendingQrToken = null; status.value = "Could not find QR device: ${it.localizedMessage ?: "unknown error"}" }
    }

    fun connect(peer: NearbyPeer, deviceName: String) {
        status.value = "Requesting connection to ${peer.name}… Confirm the request on the other phone."
        client.requestConnection(deviceName, peer.id, lifecycleCallback)
            .addOnFailureListener { status.value = "Connection request failed: ${it.localizedMessage ?: "unknown error"}" }
    }

    fun acceptRequest() {
        val request = pendingRequest.value ?: return
        client.acceptConnection(request.id, payloadCallback)
            .addOnSuccessListener { status.value = "Waiting for the other device to confirm…" }
            .addOnFailureListener { status.value = "Could not accept: ${it.localizedMessage ?: "unknown error"}" }
        pendingRequest.value = null
    }

    fun rejectRequest() {
        val request = pendingRequest.value ?: return
        client.rejectConnection(request.id)
        pendingRequest.value = null
        status.value = "Connection declined"
    }

    fun sendFile(uri: Uri, name: String) {
        if (connectedPeer.value == null) {
            status.value = "Connect to a nearby device first"
            return
        }
        outgoingQueue.addLast(OutgoingItem(uri, name))
        queuedCount.value = outgoingQueue.size
        status.value = if (sending) "Added $name to transfer queue" else "Preparing $name…"
        processNextOutgoing()
    }

    private fun processNextOutgoing() {
        if (sending || outgoingQueue.isEmpty()) return
        val endpoint = connectedPeer.value
        if (endpoint == null) {
            outgoingQueue.clear()
            status.value = "Disconnected. Transfer queue cleared."
            return
        }
        val item = outgoingQueue.removeFirst()
        queuedCount.value = outgoingQueue.size
        lastOutgoingSuccess = false
        sending = true
        isSending.value = true
        transferLabel.value = item.name
        transferProgress.value = 0
        transferredBytes.value = 0L
        totalTransferBytes.value = 0L
        transferSpeedBytesPerSecond.value = 0L
        transferEtaSeconds.value = null
        speedWindowStartedAt = System.currentTimeMillis()
        speedWindowBytes = 0L
        io.execute {
            val cached = File(context.cacheDir, "outgoing_${System.currentTimeMillis()}_${safeName(item.name)}")
            runCatching {
                context.contentResolver.openInputStream(item.uri)?.use { rawInput ->
                    BufferedInputStream(rawInput, 256 * 1024).use { input ->
                        BufferedOutputStream(FileOutputStream(cached), 256 * 1024).use { output ->
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                            output.flush()
                        }
                    }
                } ?: error("Unable to read selected file")
                cached
            }.onSuccess { prepared ->
                // Return to the main thread before publishing transfer state or sending.
                // If the peer disconnected while the file was being prepared, discard the
                // temporary copy instead of attempting to send it to a stale endpoint.
                main.post {
                    if (!sending || connectedPeer.value != endpoint) {
                        prepared.delete()
                        if (sending) finishOutgoingItem()
                        return@post
                    }
                    activeCachedFile = prepared
                    activeEndpointId = endpoint
                    val mime = context.contentResolver.getType(item.uri) ?: incomingMimeType(item.name)
                    val metadataJson = JSONObject().put("name", item.name).put("mime", mime).toString()
                    val metadata = Payload.fromBytes(metadataJson.toByteArray(Charsets.UTF_8))
                    activeMetadataPayloadId = metadata.id
                    client.sendPayload(endpoint, metadata)
                        .addOnFailureListener { failure ->
                            main.post {
                                status.value = "Could not send file name: ${failure.localizedMessage ?: "unknown error"}"
                                finishOutgoingItem()
                            }
                        }
                }
            }.onFailure { failure ->
                main.post {
                    status.value = "Could not prepare file: ${failure.localizedMessage ?: "unknown error"}"
                    finishOutgoingItem()
                }
            }
        }
    }

    private fun updateTransferMetrics(bytes: Long, total: Long) {
        transferredBytes.value = bytes.coerceAtLeast(0L)
        totalTransferBytes.value = total.coerceAtLeast(0L)
        val now = System.currentTimeMillis()
        val elapsed = now - speedWindowStartedAt
        if (elapsed >= 700L) {
            val delta = (bytes - speedWindowBytes).coerceAtLeast(0L)
            transferSpeedBytesPerSecond.value = delta * 1000L / elapsed
            speedWindowStartedAt = now
            speedWindowBytes = bytes
        }
        val speed = transferSpeedBytesPerSecond.value
        transferEtaSeconds.value = if (total > bytes && speed > 0L) (total - bytes) / speed else null
    }

    private fun saveIncomingFile(name: String, source: Uri) {
        io.execute {
            val target = File(receivedDirectory, "incoming_${System.currentTimeMillis()}_${safeName(name)}")
            runCatching {
                context.contentResolver.openInputStream(source)?.use { rawInput ->
                    BufferedInputStream(rawInput, 256 * 1024).use { input ->
                        BufferedOutputStream(FileOutputStream(target), 256 * 1024).use { output ->
                            val buffer = ByteArray(256 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                            output.flush()
                        }
                    }
                } ?: error("Unable to open incoming file")
            }.onSuccess {
                val publicSaveResult = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val mime = incomingMimeType(name)
                        val isImage = mime.startsWith("image/")
                        val isVideo = mime.startsWith("video/")
                        val isAudio = mime.startsWith("audio/")
                        val collection = when {
                            isImage -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                            isVideo -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                            isAudio -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                            else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL)
                        }
                        val relativePath = when {
                            isImage -> Environment.DIRECTORY_PICTURES + "/Momo And Mimi Share"
                            isVideo -> Environment.DIRECTORY_MOVIES + "/Momo And Mimi Share"
                            isAudio -> Environment.DIRECTORY_MUSIC + "/Momo And Mimi Share"
                            else -> Environment.DIRECTORY_DOWNLOADS + "/Momo And Mimi Share"
                        }
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                            put(MediaStore.MediaColumns.MIME_TYPE, mime)
                            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                        val resolver = context.contentResolver
                        val destination = resolver.insert(collection, values)
                            ?: error("Could not create destination in the phone media library")
                        try {
                            resolver.openOutputStream(destination)?.use { output ->
                                target.inputStream().use { input -> input.copyTo(output) }
                            } ?: error("Could not write received file")
                            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                            resolver.update(destination, ready, null, null)
                        } catch (failure: Throwable) {
                            resolver.delete(destination, null, null)
                            throw failure
                        }
                    } else {
                        error("Automatic media-library saving requires Android 10 or later")
                    }
                }
                main.post {
                    receivedFiles.add(ReceivedShareFile(System.currentTimeMillis(), name, target))
                    transferHistory.add(0, TransferHistoryItem(System.currentTimeMillis(), name, "Received", true, target.length()))
                    completedTransferCount.value += 1
                    while (transferHistory.size > 50) transferHistory.removeAt(transferHistory.lastIndex)
                    persistReceivedFiles()
                    persistTransferHistory()
                    transferProgress.value = 100
                    transferLabel.value = name
                    status.value = if (publicSaveResult.isSuccess) {
                        "Received and saved to the phone media library: $name"
                    } else {
                        "Received in app. Public save failed: ${publicSaveResult.exceptionOrNull()?.localizedMessage ?: "unknown error"}"
                    }
                }
            }.onFailure { failure ->
                target.delete()
                main.post { status.value = "Receive failed: ${failure.localizedMessage ?: "unknown error"}" }
            }
        }
    }

    private fun ensureFileExtension(name: String, mime: String): String {
        if (name.substringAfterLast('.', "").isNotBlank()) return name
        val extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
            ?: when (mime.lowercase()) {
                "video/mp4" -> "mp4"
                "video/quicktime" -> "mov"
                "video/x-matroska" -> "mkv"
                "video/webm" -> "webm"
                "video/3gpp" -> "3gp"
                "image/jpeg" -> "jpg"
                "image/png" -> "png"
                "audio/mpeg" -> "mp3"
                else -> null
            }
        return if (extension.isNullOrBlank()) name else name + "." + extension
    }

    private fun incomingMimeType(name: String): String {        val extension = name.substringAfterLast('.', "").lowercase()
        android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)?.let { return it }
        return when (extension) {
            "jpg", "jpeg", "jpe" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "wav" -> "audio/wav"
            "ogg", "oga" -> "audio/ogg"
            "flac" -> "audio/flac"
            else -> "application/octet-stream"
        }
    }

    private fun startFilePayload() {
        val prepared = activeCachedFile ?: return
        val endpoint = activeEndpointId ?: run {
            finishOutgoingItem()
            return
        }
        val filePayload = Payload.fromFile(prepared)
        activeFilePayloadId = filePayload.id
        client.sendPayload(endpoint, filePayload)
            .addOnSuccessListener { main.post { status.value = "Sending ${transferLabel.value}…" } }
            .addOnFailureListener { failure ->
                main.post {
                    status.value = "Send failed: ${failure.localizedMessage ?: "unknown error"}"
                    finishOutgoingItem()
                }
            }
    }

    private fun finishOutgoingItem() {
        // Payload callbacks and task failure listeners can race. Finalize each queued
        // item only once so history and the next queue item are not processed twice.
        if (!sending) return
        val completedName = transferLabel.value
        val completedBytes = activeCachedFile?.length()
        if (completedName.isNotBlank()) {
            transferHistory.add(0, TransferHistoryItem(System.currentTimeMillis(), completedName, "Sent", lastOutgoingSuccess, completedBytes))
            if (lastOutgoingSuccess) completedTransferCount.value += 1
            while (transferHistory.size > 50) transferHistory.removeAt(transferHistory.lastIndex)
            persistTransferHistory()
        }
        activeCachedFile?.delete()
        activeCachedFile = null
        activeFilePayloadId = null
        activeMetadataPayloadId = null
        activeEndpointId = null
        sending = false
        isSending.value = false
        queuedCount.value = outgoingQueue.size
        if (outgoingQueue.isNotEmpty()) {
            status.value = "Preparing next file…"
            processNextOutgoing()
        }
    }

    private fun persistTransferHistory() {
        val records = transferHistory.take(50).map { item ->
            listOf(item.id.toString(), Base64.encodeToString(item.name.toByteArray(Charsets.UTF_8), Base64.NO_WRAP), item.direction,
                if (item.success) "1" else "0", item.bytes?.toString() ?: "-").joinToString("|")
        }.toSet()
        historyPrefs.edit().putStringSet("items", records).apply()
    }

    private fun restoreTransferHistory() {
        val records = historyPrefs.getStringSet("items", emptySet()).orEmpty()
        val restored = records.mapNotNull { record ->
            runCatching {
                val parts = record.split("|", limit=5)
                require(parts.size == 5)
                TransferHistoryItem(parts[0].toLong(), Base64.decode(parts[1], Base64.NO_WRAP).toString(Charsets.UTF_8),
                    parts[2], parts[3] == "1", parts[4].takeIf { it != "-" }?.toLong())
            }.getOrNull()
        }.sortedByDescending { it.id }
        transferHistory.clear()
        transferHistory.addAll(restored.take(50))
    }

    fun removeReceived(file: ReceivedShareFile) {
        receivedFiles.remove(file)
        file.file.delete()
        persistReceivedFiles()
    }

    private fun restoreReceivedFiles() {
        val restored = receivedPrefs.getStringSet("items", emptySet()).orEmpty()
        restored.forEach { record ->
            val parts = record.split("\\t", limit = 3)
            if (parts.size == 3) {
                val id = parts[0].toLongOrNull()
                val file = File(receivedDirectory, parts[1])
                val name = runCatching { Base64.decode(parts[2], Base64.NO_WRAP).toString(Charsets.UTF_8) }.getOrNull()
                if (id != null && name != null && file.isFile) receivedFiles.add(ReceivedShareFile(id, name, file))
            }
        }
        receivedFiles.sortByDescending { it.id }
        persistReceivedFiles()
    }

    private fun persistReceivedFiles() {
        val records = receivedFiles.filter { it.file.isFile }.map { item ->
            item.id.toString() + "\\t" + item.file.name + "\\t" + Base64.encodeToString(item.name.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        }.toSet()
        receivedPrefs.edit().putStringSet("items", records).apply()
    }

    fun stopDiscovery() {
        client.stopDiscovery()
        client.stopAdvertising()
        status.value = "Nearby search stopped"
    }

    fun disconnect() {
        client.stopAllEndpoints()
        outgoingQueue.clear()
        queuedCount.value = 0
        activeCachedFile?.delete()
        activeCachedFile = null
        activeFilePayloadId = null
        activeMetadataPayloadId = null
        activeEndpointId = null
        sending = false
        isSending.value = false
        connectedPeer.value = null
        pendingRequest.value = null
        status.value = "Disconnected"
    }

    fun close() {
        stopDiscovery()
        disconnect()
        io.shutdown()
    }

    private fun safeName(name: String): String =
        name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").take(100).ifBlank { "shared_file" }

    companion object {
        const val SERVICE_ID = "com.momoandmimi.share"
    }
}
