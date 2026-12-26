package com.momoandmimi.share

import android.content.Context
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf

data class NearbyPeer(val id: String, val name: String)
data class PendingPeerRequest(val id: String, val name: String, val digits: String)

class NearbyManager(context: Context) {
    private val client = Nearby.getConnectionsClient(context.applicationContext)
    val peers = mutableStateListOf<NearbyPeer>()
    var status = mutableStateOf("Not connected")
        private set
    var pendingRequest = mutableStateOf<PendingPeerRequest?>(null)
        private set
    var connectedPeer = mutableStateOf<String?>(null)
        private set

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            status.value = "Receiving data from \${endpointId.take(6)}"
        }
        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            if (update.status == PayloadTransferUpdate.Status.SUCCESS) status.value = "Data received"
            if (update.status == PayloadTransferUpdate.Status.FAILURE) status.value = "Transfer failed"
        }
    }

    private val lifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            pendingRequest.value = PendingPeerRequest(endpointId, info.endpointName, info.authenticationDigits)
            status.value = "Connection request: \${info.endpointName}"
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

    fun startAdvertising(deviceName: String) {
        status.value = "Making this phone visible…"
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startAdvertising(deviceName, SERVICE_ID, lifecycleCallback, options)
            .addOnSuccessListener { status.value = "Visible to nearby Momo And Mimi Share devices" }
            .addOnFailureListener { status.value = "Could not start visibility: \${it.localizedMessage ?: "unknown error"}" }
    }

    fun startDiscovery() {
        peers.clear()
        status.value = "Searching for nearby devices…"
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, options)
            .addOnSuccessListener { status.value = "Searching for nearby devices" }
            .addOnFailureListener { status.value = "Search could not start: \${it.localizedMessage ?: "unknown error"}" }
    }

    fun connect(peer: NearbyPeer, deviceName: String) {
        status.value = "Requesting connection to \${peer.name}…"
        client.requestConnection(deviceName, peer.id, lifecycleCallback)
            .addOnFailureListener { status.value = "Connection request failed: \${it.localizedMessage ?: "unknown error"}" }
    }

    fun acceptRequest() {
        val request = pendingRequest.value ?: return
        client.acceptConnection(request.id, payloadCallback)
            .addOnSuccessListener { status.value = "Waiting for the other device to confirm…" }
            .addOnFailureListener { status.value = "Could not accept: \${it.localizedMessage ?: "unknown error"}" }
        pendingRequest.value = null
    }

    fun rejectRequest() {
        val request = pendingRequest.value ?: return
        client.rejectConnection(request.id)
        pendingRequest.value = null
        status.value = "Connection declined"
    }

    fun stopDiscovery() {
        client.stopDiscovery()
        client.stopAdvertising()
        status.value = "Nearby search stopped"
    }

    fun disconnect() {
        client.stopAllEndpoints()
        connectedPeer.value = null
        pendingRequest.value = null
        status.value = "Disconnected"
    }

    companion object {
        const val SERVICE_ID = "com.momoandmimi.share"
    }
}
