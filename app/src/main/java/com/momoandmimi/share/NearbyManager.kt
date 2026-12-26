package com.momoandmimi.share

import android.content.Context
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
import android.util.Base64
import java.util.concurrent.Executors

data class NearbyPeer(val id: String, val name: String)
data class PendingPeerRequest(val id: String, val name: String, val digits: String)
data class ReceivedShareFile(val id: Long, val name: String, val file: File)

class NearbyManager(private val context: Context) {
    private val client = Nearby.getConnectionsClient(context.applicationContext)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    val peers = mutableStateListOf<NearbyPeer>()
    val receivedFiles = mutableStateListOf<ReceivedShareFile>()
    var status = mutableStateOf("Not connected")
        private set
    var transferProgress = mutableStateOf(0)
        private set
    var transferLabel = mutableStateOf("")
        private set
    var pendingRequest = mutableStateOf<PendingPeerRequest?>(null)
        private set
    var connectedPeer = mutableStateOf<String?>(null)
        private set
    private var incomingName = "Received file"
    private data class OutgoingItem(val uri: Uri, val name: String)
    private val outgoingQueue = java.util.ArrayDeque<OutgoingItem>()
    private var sending = false
    val queuedCount = mutableStateOf(0)
    val isSending = mutableStateOf(false)
    private var activeFilePayloadId: Long? = null
    private var activeMetadataPayloadId: Long? = null
    private var activeEndpointId: String? = null
    private var activeCachedFile: File? = null
    private val pendingIncoming = mutableMapOf<Long, Pair<String, Uri>>()
    private val receivedDirectory = File(context.filesDir, "received").apply { mkdirs() }
    private val receivedPrefs = context.applicationContext.getSharedPreferences("received_file_history", Context.MODE_PRIVATE)

    init { restoreReceivedFiles() }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    incomingName = payload.asBytes()?.toString(Charsets.UTF_8)?.take(180) ?: "Received file"
                }
                Payload.Type.FILE -> {
                    val source = payload.asFile()?.asUri() ?: return
                    val name = incomingName
                    pendingIncoming[payload.id] = name to source
                    transferLabel.value = name
                    transferProgress.value = 0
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
            transferProgress.value = if (total > 0) ((update.bytesTransferred * 100L) / total).toInt().coerceIn(0, 100) else 0
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS -> status.value = "Transferring… ${transferProgress.value}%"
                PayloadTransferUpdate.Status.SUCCESS -> {
                    transferProgress.value = 100
                    status.value = "Transfer complete"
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
            pendingRequest.value = PendingPeerRequest(endpointId, info.endpointName, info.authenticationDigits)
            status.value = "Connection request: ${info.endpointName}"
        }
        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                connectedPeer.value = endpointId
                status.value = "Connected securely"
                pendingRequest.value = null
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
        status.value = "Searching for nearby devices…"
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, options)
            .addOnSuccessListener { status.value = "Searching for nearby devices" }
            .addOnFailureListener { status.value = "Search could not start: ${it.localizedMessage ?: "unknown error"}" }
    }

    fun connect(peer: NearbyPeer, deviceName: String) {
        status.value = "Requesting connection to " + peer.name + "…"
        client.requestConnection(deviceName, peer.id, lifecycleCallback)
            .addOnFailureListener { status.value = "Connection request failed: " + (it.localizedMessage ?: "unknown error") }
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
        sending = true
        isSending.value = true
        transferLabel.value = item.name
        transferProgress.value = 0
        io.execute {
            val cached = File(context.cacheDir, "outgoing_${System.currentTimeMillis()}_${safeName(item.name)}")
            runCatching {
                context.contentResolver.openInputStream(item.uri)?.use { input ->
                    FileOutputStream(cached).use { output -> input.copyTo(output) }
                } ?: error("Unable to read selected file")
                cached
            }.onSuccess { prepared ->
                activeCachedFile = prepared
                activeEndpointId = endpoint
                val metadata = Payload.fromBytes(item.name.toByteArray(Charsets.UTF_8))
                activeMetadataPayloadId = metadata.id
                client.sendPayload(endpoint, metadata)
                    .addOnFailureListener { failure ->
                        main.post {
                            status.value = "Could not send file name: ${failure.localizedMessage ?: "unknown error"}"
                            finishOutgoingItem()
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

    private fun saveIncomingFile(name: String, source: Uri) {
        io.execute {
            val target = File(receivedDirectory, "incoming_${System.currentTimeMillis()}_${safeName(name)}")
            runCatching {
                context.contentResolver.openInputStream(source)?.use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                } ?: error("Unable to open incoming file")
            }.onSuccess {
                main.post {
                    receivedFiles.add(ReceivedShareFile(System.currentTimeMillis(), name, target))
                    persistReceivedFiles()
                    transferProgress.value = 100
                    transferLabel.value = name
                    status.value = "Received $name"
                }
            }.onFailure { failure ->
                target.delete()
                main.post { status.value = "Receive failed: ${failure.localizedMessage ?: "unknown error"}" }
            }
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
        sending = true
        isSending.value = true
        transferLabel.value = item.name
        transferProgress.value = 0
        io.execute {
            val cached = File(context.cacheDir, "outgoing_${System.currentTimeMillis()}_${safeName(item.name)}")
            runCatching {
                context.contentResolver.openInputStream(item.uri)?.use { input ->
                    FileOutputStream(cached).use { output -> input.copyTo(output) }
                } ?: error("Unable to read selected file")
                cached
            }.onSuccess { prepared ->
                activeCachedFile = prepared
                activeEndpointId = endpoint
                val metadata = Payload.fromBytes(item.name.toByteArray(Charsets.UTF_8))
                activeMetadataPayloadId = metadata.id
                client.sendPayload(endpoint, metadata)
                    .addOnFailureListener { failure ->
                        main.post {
                            status.value = "Could not send file name: ${failure.localizedMessage ?: "unknown error"}"
                            finishOutgoingItem()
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

    private fun saveIncomingFile(name: String, source: Uri) {
        io.execute {
            val target = File(receivedDirectory, "incoming_${System.currentTimeMillis()}_${safeName(name)}")
            runCatching {
                context.contentResolver.openInputStream(source)?.use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                } ?: error("Unable to open incoming file")
            }.onSuccess {
                main.post {
                    receivedFiles.add(ReceivedShareFile(System.currentTimeMillis(), name, target))
                    persistReceivedFiles()
                    transferProgress.value = 100
                    transferLabel.value = name
                    status.value = "Received $name"
                }
            }.onFailure { failure ->
                target.delete()
                main.post { status.value = "Receive failed: ${failure.localizedMessage ?: "unknown error"}" }
            }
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
}{failure.localizedMessage ?: "unknown error"}" } }
        client.startDiscovery(SERVICE_ID, discoveryCallback, discovery)
            .addOnSuccessListener { main.post { status.value = "Visible and searching for nearby devices" } }
            .addOnFailureListener { failure -> main.post { status.value = "Search could not start: ${'
        status.value = "Requesting connection to ${peer.name}…"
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
        sending = true
        isSending.value = true
        transferLabel.value = item.name
        transferProgress.value = 0
        io.execute {
            val cached = File(context.cacheDir, "outgoing_${System.currentTimeMillis()}_${safeName(item.name)}")
            runCatching {
                context.contentResolver.openInputStream(item.uri)?.use { input ->
                    FileOutputStream(cached).use { output -> input.copyTo(output) }
                } ?: error("Unable to read selected file")
                cached
            }.onSuccess { prepared ->
                activeCachedFile = prepared
                activeEndpointId = endpoint
                val metadata = Payload.fromBytes(item.name.toByteArray(Charsets.UTF_8))
                activeMetadataPayloadId = metadata.id
                client.sendPayload(endpoint, metadata)
                    .addOnFailureListener { failure ->
                        main.post {
                            status.value = "Could not send file name: ${failure.localizedMessage ?: "unknown error"}"
                            finishOutgoingItem()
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

    private fun saveIncomingFile(name: String, source: Uri) {
        io.execute {
            val target = File(receivedDirectory, "incoming_${System.currentTimeMillis()}_${safeName(name)}")
            runCatching {
                context.contentResolver.openInputStream(source)?.use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                } ?: error("Unable to open incoming file")
            }.onSuccess {
                main.post {
                    receivedFiles.add(ReceivedShareFile(System.currentTimeMillis(), name, target))
                    persistReceivedFiles()
                    transferProgress.value = 100
                    transferLabel.value = name
                    status.value = "Received $name"
                }
            }.onFailure { failure ->
                target.delete()
                main.post { status.value = "Receive failed: ${failure.localizedMessage ?: "unknown error"}" }
            }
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
}{failure.localizedMessage ?: "unknown error"}" } }
    }

    fun connect(peer: NearbyPeer, deviceName: String) {
        status.value = "Requesting connection to ${peer.name}…"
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
        sending = true
        isSending.value = true
        transferLabel.value = item.name
        transferProgress.value = 0
        io.execute {
            val cached = File(context.cacheDir, "outgoing_${System.currentTimeMillis()}_${safeName(item.name)}")
            runCatching {
                context.contentResolver.openInputStream(item.uri)?.use { input ->
                    FileOutputStream(cached).use { output -> input.copyTo(output) }
                } ?: error("Unable to read selected file")
                cached
            }.onSuccess { prepared ->
                activeCachedFile = prepared
                activeEndpointId = endpoint
                val metadata = Payload.fromBytes(item.name.toByteArray(Charsets.UTF_8))
                activeMetadataPayloadId = metadata.id
                client.sendPayload(endpoint, metadata)
                    .addOnFailureListener { failure ->
                        main.post {
                            status.value = "Could not send file name: ${failure.localizedMessage ?: "unknown error"}"
                            finishOutgoingItem()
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

    private fun saveIncomingFile(name: String, source: Uri) {
        io.execute {
            val target = File(receivedDirectory, "incoming_${System.currentTimeMillis()}_${safeName(name)}")
            runCatching {
                context.contentResolver.openInputStream(source)?.use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                } ?: error("Unable to open incoming file")
            }.onSuccess {
                main.post {
                    receivedFiles.add(ReceivedShareFile(System.currentTimeMillis(), name, target))
                    persistReceivedFiles()
                    transferProgress.value = 100
                    transferLabel.value = name
                    status.value = "Received $name"
                }
            }.onFailure { failure ->
                target.delete()
                main.post { status.value = "Receive failed: ${failure.localizedMessage ?: "unknown error"}" }
            }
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
