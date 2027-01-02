package com.momoandmimi.share

import android.content.ClipData
import android.app.DownloadManager
import android.os.Environment
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import android.content.Intent
import android.content.pm.PackageManager
import android.Manifest
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.graphics.Bitmap
import android.util.Size
import android.provider.OpenableColumns
import android.provider.MediaStore
import android.content.ContentUris
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import android.widget.VideoView
import android.widget.MediaController
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.content.pm.ApplicationInfo
import java.io.File
import java.io.FileOutputStream
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.unity3d.mediation.LevelPlay
import com.unity3d.mediation.LevelPlayInitRequest
import com.unity3d.mediation.LevelPlayInitListener
import com.unity3d.mediation.LevelPlayConfiguration
import com.unity3d.mediation.LevelPlayInitError
import com.unity3d.mediation.interstitial.LevelPlayInterstitialAd
import com.unity3d.mediation.interstitial.LevelPlayInterstitialAdListener
import com.unity3d.mediation.banner.LevelPlayBannerAdView
import com.unity3d.mediation.banner.LevelPlayBannerAdViewListener
import com.unity3d.mediation.LevelPlayAdSize
import com.unity3d.mediation.LevelPlayAdInfo
import com.unity3d.mediation.LevelPlayAdError


private data class ReleaseUpdate(val version:String,val notes:String,val apkUrl:String,val fileName:String)

private suspend fun fetchLatestRelease(currentVersion:String): ReleaseUpdate? = withContext(Dispatchers.IO) {
    val connection = (URL("https://api.github.com/repos/lineapps163-cpu/Momo-And-Mimi-Share/releases/latest").openConnection() as HttpURLConnection)
    try {
        connection.requestMethod = "GET"
        connection.connectTimeout = 12000
        connection.readTimeout = 12000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (connection.responseCode !in 200..299) return@withContext null
        val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        val latest = json.optString("tag_name").removePrefix("v").trim()
        if (latest.isBlank() || compareVersions(latest,currentVersion) <= 0) return@withContext null
        val assets = json.optJSONArray("assets") ?: return@withContext null
        var apkUrl = ""
        var fileName = ""
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name")
            if (name.endsWith(".apk", ignoreCase=true)) {
                apkUrl = asset.optString("browser_download_url")
                fileName = name
                break
            }
        }
        if (apkUrl.isBlank()) return@withContext null
        ReleaseUpdate(latest,json.optString("body"),apkUrl,fileName)
    } finally { connection.disconnect() }
}

private fun compareVersions(first:String,second:String):Int {
    fun parts(value:String)=value.split(".","-","+").map { it.toIntOrNull() ?: 0 }
    val a=parts(first); val b=parts(second)
    for(index in 0 until maxOf(a.size,b.size)) {
        val diff=(a.getOrElse(index){0}).compareTo(b.getOrElse(index){0})
        if(diff!=0) return diff
    }
    return 0
}

private fun downloadReleaseApk(context:android.content.Context,update:ReleaseUpdate) {
    val manager=context.getSystemService(DownloadManager::class.java)
    val request=DownloadManager.Request(Uri.parse(update.apkUrl))
        .setTitle("Momo And Mimi Share " + update.version)
        .setDescription("Downloading app update")
        .setMimeType("application/vnd.android.package-archive")
        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        .setAllowedOverMetered(true)
        .setAllowedOverRoaming(false)
        .setDestinationInExternalFilesDir(context,Environment.DIRECTORY_DOWNLOADS,update.fileName)
    manager.enqueue(request)
}

private data class ShareFile(val uri: Uri, val name: String, val bytes: Long?, val mime: String?, val selected: Boolean = false, val appPackage: String? = null)
private data class InstalledApp(val name: String, val packageName: String, val icon: Bitmap?, val parts: List<ShareFile>)
private enum class Page { HOME, FILES, TRANSFERS, SETTINGS, SHAKE }
private enum class Kind { ALL, IMAGE, VIDEO, MUSIC, DOC, OTHER, APPS }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        currentResolver = contentResolver
        nearbyManager = NearbyManager(this)
        levelPlayAds = LevelPlayAdsController(this)
        levelPlayAds.initialize()
        setContent { MomoShare(nearbyManager, levelPlayAds, { showInterstitialAd() }) { shareFiles(it) } }
        lifecycleScope.launch {
            val installedVersion = runCatching {
                packageManager.getPackageInfo(packageName,0).versionName ?: "0.0.0"
            }.getOrDefault("0.0.0")
            val availableUpdate = runCatching { fetchLatestRelease(installedVersion) }.getOrNull()
            if (availableUpdate != null && !isFinishing) {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Momo And Mimi Share update")
                    .setMessage("Version " + availableUpdate.version + " is available. Download the APK now?")
                    .setPositiveButton("Download") { _, _ -> downloadReleaseApk(this@MainActivity,availableUpdate) }
                    .setNegativeButton("Later",null)
                    .show()
            }
        }
    }

    private lateinit var nearbyManager: NearbyManager
    private lateinit var levelPlayAds: LevelPlayAdsController

    private fun showInterstitialAd() {
        if (::levelPlayAds.isInitialized) levelPlayAds.showInterstitial()
    }

    override fun onDestroy() {
        nearbyManager.close()
        if (::levelPlayAds.isInitialized) levelPlayAds.destroy()
        super.onDestroy()
    }

    private fun shareFiles(files: List<ShareFile>) {
        if (files.isEmpty()) {
            nearbyManager.status.value = "Select files first"
            return
        }
        if (nearbyManager.connectedPeer.value == null) {
            nearbyManager.status.value = "Connect to a nearby Momo And Mimi Share device first"
            return
        }
        files.forEach { file -> nearbyManager.sendFile(file.uri, file.name) }
    }
}

private val ink = Color(0xFF080D1B)
private val panelDark = Color(0xFF111A2D)
private val raised = Color(0xFF202B45)
private val lilac = Color(0xFF9D8BFF)
private val mint = Color(0xFF5CE1C1)
private val paper = Color(0xFFF5F7FF)

private data class Labels(
    val home:String,val files:String,val transfers:String,val settings:String,val greeting:String,
    val tagline:String,val description:String,val choose:String,val share:String,val selected:String,
    val clear:String,val nearby:String,val nearbyInfo:String,val emptyTransfer:String,val transferInfo:String,
    val language:String,val theme:String,val dark:String,val light:String,val all:String,val images:String,
    val videos:String,val docs:String,val other:String,val apps:String,val empty:String,val ready:String
)

private fun tr(language:String, en:String, my:String, ja:String):String = when(language) { "မြန်မာ" -> my; "日本語" -> ja; else -> en }

private fun labels(language:String): Labels = when(language) {
    "မြန်မာ" -> Labels("ပင်မ","ဖိုင်များ","လွှဲပြောင်းမှု","ဆက်တင်","မင်္ဂလာပါ!",
        "MOMO & MIMI SHARE • SIMPLE • SECURE","မျှဝေလိုသော ဓာတ်ပုံ၊ ဗီဒီယိုနှင့် ဖိုင်များကို ရွေးချယ်ပါ။",
        "ဖိုင်ရွေးရန်","မျှဝေရန်","ရွေးထားသောဖိုင်","အားလုံးဖယ်ရှားရန်","အနီးအနားကိရိယာများ",
        "အနီးအနားဖုန်းများကို ရှာဖွေချိတ်ဆက်ပြီး ဖိုင်ပို့လက်ခံနိုင်ပါသည်။",
        "လွှဲပြောင်းမှု မရှိသေးပါ","ဖုန်းနှစ်လုံးချိတ်ဆက်ပြီး ဖိုင်လက်ခံရရှိလာပါက ဤနေရာတွင် ပေါ်လာပါမည်။",
        "ဘာသာစကား","အသွင်အပြင်","အမှောင်","အလင်း","အားလုံး","ဓာတ်ပုံ","ဗီဒီယို","စာရွက်စာတမ်း","အခြား","Apps","ဖိုင်မရွေးရသေးပါ","အသင့်ဖြစ်ပြီ")
    "日本語" -> Labels("ホーム","ファイル","転送","設定","こんにちは！",
        "MOMO & MIMI SHARE • SIMPLE • SECURE","共有したい写真、動画、ファイルを選択してください。",
        "ファイルを選択","共有","選択済み","選択をクリア","近くのデバイス",
        "近くの端末を検索して接続し、ファイルを送受信できます。","転送履歴はありません",
        "受信したファイルは転送画面から保存できます。QR接続と履歴は開発中です。","言語","外観","ダーク","ライト",
        "すべて","画像","動画","書類","その他","アプリ","ファイルが選択されていません","準備完了")
    else -> Labels("Home","Files","Transfers","Settings","Hello there!",
        "MOMO & MIMI SHARE • SIMPLE • SECURE","Choose photos, videos and documents you want to share.",
        "Choose files","Share files","Selected files","Clear selection","Nearby devices",
        "Find nearby phones, connect, and send or receive files.","No transfers yet",
        "Connect another phone above. Sent and received files will appear here when a transfer starts.",
        "Language","Appearance","Dark","Light","All","Images","Videos","Documents","Other","Apps",
        "No files selected yet","Ready")
}

@Composable
private fun MomoShare(nearby: NearbyManager, ads: LevelPlayAdsController, onTransferAdBreak:()->Unit, onShare:(List<ShareFile>)->Unit) {
    val files = remember { mutableStateListOf<ShareFile>() }
    val installedApps = remember { mutableStateListOf<InstalledApp>() }
    val context = LocalContext.current
    var pendingSave by remember { mutableStateOf<ReceivedShareFile?>(null) }
    val saveReceivedLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { destination ->
        val received = pendingSave
        if (destination != null && received != null) {
            runCatching {
                context.contentResolver.openOutputStream(destination)?.use { output ->
                    received.file.inputStream().use { input -> input.copyTo(output) }
                } ?: error("Unable to create destination file")
            }.onSuccess { nearby.removeReceived(received) }
                .onFailure { nearby.status.value = "Save failed: " + (it.localizedMessage ?: "unknown error") }
        }
        pendingSave = null
    }
    val saveReceived: (ReceivedShareFile) -> Unit = { received ->
        pendingSave = received
        saveReceivedLauncher.launch(received.name)
    }
    var pendingNearbyAction by remember { mutableStateOf<String?>(null) }
    val qrScanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val value = result.contents
        if (value != null) nearby.connectUsingQr(value) else nearby.status.value = "QR scan cancelled"
    }
    val scanQr: () -> Unit = {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Scan Momo And Mimi Share QR")
            setBeepEnabled(false)
            setOrientationLocked(true)
            setCameraId(0)
        }
        qrScanner.launch(options)
    }
    val nearbyPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val action = pendingNearbyAction
        pendingNearbyAction = null
        if (result.values.all { it }) {
            when (action) {
                "advertise" -> nearby.startAdvertising(Build.MODEL ?: "Momo Mimi Phone")
                "discover" -> nearby.startDiscovery()
                "quick" -> nearby.startNearby(Build.MODEL ?: "Momo Mimi Phone")
                "qr" -> nearby.startQrAdvertising()
                "scan" -> scanQr()
            }
        } else {
            val denied = result.filterValues { !it }.keys.joinToString()
            nearby.status.value = "Permission denied: $denied. Allow Nearby devices permissions in Android Settings, then retry."
        }
    }
    val runNearbyAction: (String) -> Unit = { action ->
        val required = nearbyPermissions()
        if (required.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) {
            when (action) {
                "advertise" -> nearby.startAdvertising(Build.MODEL ?: "Momo Mimi Phone")
                "discover" -> nearby.startDiscovery()
                "quick" -> nearby.startNearby(Build.MODEL ?: "Momo Mimi Phone")
                "qr" -> nearby.startQrAdvertising()
                "scan" -> scanQr()
            }
        } else {
            pendingNearbyAction = action
            nearbyPermissionLauncher.launch(required)
        }
    }
    var pageName by rememberSaveable { mutableStateOf(Page.HOME.name) }
    var language by rememberSaveable { mutableStateOf("English") }
    var dark by rememberSaveable { mutableStateOf(true) }
    var kindName by rememberSaveable { mutableStateOf(Kind.ALL.name) }
    val page = Page.valueOf(pageName)
    val kind = Kind.valueOf(kindName)
    val t = labels(language)
    var showSplash by rememberSaveable { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(1900); showSplash = false }
    var fileMessage by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val scanPhoneFiles: () -> Unit = {
        scope.launch {
            fileMessage = tr(language,"Scanning phone storage…","ဖုန်းထဲရှိဖိုင်များ ရှာဖွေနေသည်…","端末内のファイルを検索中…")
            val found = withContext(Dispatchers.IO) { queryPhoneFiles(context) }
            // Keep manually picked and app-export files when the phone library is rescanned.
            // A scan should refresh the library, not silently discard the user's current selection.
            val preserved = files.filter { it.selected || it.appPackage != null }
            val merged = (found + preserved)
                .distinctBy { it.uri }
                .map { scanned ->
                    val previous = files.firstOrNull { it.uri == scanned.uri }
                    if (previous != null && previous.selected) scanned.copy(selected = true) else scanned
                }
            files.clear()
            files.addAll(merged)
            fileMessage = tr(language,"Found ","တွေ့ရှိသောဖိုင် ","見つかったファイル ") + found.size
        }
    }
    val mediaPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) scanPhoneFiles()
        else fileMessage = tr(language,"Permission denied. Use Browse storage.","ခွင့်ပြုချက်မရပါ။ Browse storage ကိုသုံးပါ။","権限がありません。ストレージ参照を使用してください。")
    }
    val requestPhoneScan: () -> Unit = {
        val required = mediaPermissions()
        if (required.any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }) scanPhoneFiles()
        else mediaPermissionLauncher.launch(required)
    }
    // Automatically populate the Files library whenever the Files tab opens.
    LaunchedEffect(page) {
        if (page == Page.FILES) requestPhoneScan()
    }
    // Browse storage remains available if media permission is declined.
    // Browsing with Android's document picker remains available without broad media access.

    val background = if (dark) ink else Color(0xFFF1F2F8)
    val surface = if (dark) panelDark else Color.White
    val foreground = if (dark) paper else Color(0xFF172039)
    val secondary = if (dark) Color(0xFFAAB4CE) else Color(0xFF66718A)
    val scheme = if (dark) darkColorScheme(primary=lilac, secondary=mint, background=background, surface=surface, onBackground=foreground, onSurface=foreground)
        else lightColorScheme(primary=Color(0xFF6652C8), secondary=Color(0xFF168C77), background=background, surface=surface, onBackground=foreground, onSurface=foreground)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            if (files.none { it.uri == uri }) {
                val meta = fileMetadata(uri)
                files.add(ShareFile(uri, meta.first, meta.second, runCatching { uriMime(uri) }.getOrNull(), selected = true))
            }
        }
        pageName = Page.FILES.name
        if (uris.isNotEmpty()) runNearbyAction("quick")
    }
    MaterialTheme(colorScheme=scheme) {
        Surface(Modifier.fillMaxSize(), color=background) {
            if (showSplash) MomoMimiSplash(dark) else Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal=20.dp, vertical=17.dp), verticalAlignment=Alignment.CenterVertically) {
                    BrandWordmark(compact=true, dark=dark)
                    Column(Modifier.weight(1f).padding(start=12.dp)) {
                        Text("Momo And Mimi", color=foreground, fontSize=20.sp, fontWeight=FontWeight.ExtraBold, letterSpacing=(-0.3).sp)
                        Text(t.tagline, color=secondary, fontSize=8.sp, letterSpacing=1.sp)
                    }
                    val isConnected = nearby.connectedPeer.value != null
                    Text(
                        "● " + if (isConnected) tr(language,"Connected","ချိတ်ဆက်ပြီး","接続済み")
                        else tr(language,"Ready","အသင့်ဖြစ်ပြီ","準備完了"),
                        color=if (isConnected) mint else secondary,
                        fontSize=10.sp,
                        fontWeight=FontWeight.Bold
                    )
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    when(page) {
                        Page.HOME -> HomePage(t,files,nearby.receivedFiles.size,language,foreground,secondary,surface,dark,nearby,
                            { runNearbyAction("advertise") }, { runNearbyAction("discover") }, { runNearbyAction("quick") },
                            { runNearbyAction("qr") }, { runNearbyAction("scan") },
                            { picker.launch(arrayOf("*/*")) }, { pageName=Page.FILES.name }, { pageName=Page.FILES.name }, { pageName=Page.SHAKE.name })
                        Page.SHAKE -> ShakeConnectPage(language,foreground,secondary,surface,dark,nearby, { nearby.startShakeMode(Build.MODEL ?: "Momo Mimi Phone") }, { nearby.stopShakeMode() }, { nearby.shakeNow() })
                        Page.FILES -> FilesPage(t,files,installedApps,kind,language,foreground,secondary,surface,dark,nearby,fileMessage,
                            { selectedKind -> kindName=selectedKind.name; if (selectedKind==Kind.APPS) { scope.launch { fileMessage="Loading installed apps…"; val appList=withContext(Dispatchers.IO) { loadInstalledApps(context) }; installedApps.clear(); installedApps.addAll(appList); files.removeAll { it.appPackage != null }; files.addAll(appList.flatMap { it.parts }); fileMessage="Found ${appList.size} installed apps" } } }, { picker.launch(arrayOf("*/*")) }, requestPhoneScan,
                            { file -> val index=files.indexOfFirst { it.uri==file.uri }; if(index>=0) files[index]=files[index].copy(selected=!files[index].selected) },
                            { app -> val selectedNow=app.parts.all { part -> files.firstOrNull { it.uri==part.uri }?.selected == true }; app.parts.forEach { part -> val index=files.indexOfFirst { it.uri==part.uri }; if(index>=0) files[index]=files[index].copy(selected=!selectedNow) } },
                            { files.remove(it) },
                            { files.indices.forEach { index -> files[index]=files[index].copy(selected=false) } },
                            { files.filter { it.selected }.forEach { file -> nearby.sendFile(file.uri, file.name) } },
                            { files.filter { it.selected }.forEach { file -> nearby.sendFile(file.uri, file.name) } })
                        Page.TRANSFERS -> TransfersPage(t,language,foreground,secondary,surface,nearby,saveReceived,
                            { runNearbyAction("advertise") }, { runNearbyAction("discover") }, { runNearbyAction("quick") },
                            { runNearbyAction("qr") }, { runNearbyAction("scan") })
                        Page.SETTINGS -> SettingsPage(t,language,dark,foreground,secondary,surface,ads,
                            { language=it }, { dark=it })
                    }
                    Spacer(Modifier.height(22.dp))
                }
                if (page == Page.FILES) {
                    Surface(color=surface, shadowElevation=8.dp) {
                        Row(
                            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=16.dp, vertical=10.dp),
                            verticalAlignment=Alignment.CenterVertically,
                            horizontalArrangement=Arrangement.spacedBy(12.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    files.count { it.selected }.toString() + " " +
                                        tr(language,"selected","ရွေးထားသည်","選択済み"),
                                    color=foreground, fontWeight=FontWeight.SemiBold, fontSize=13.sp
                                )
                                Text(
                                    if (nearby.connectedPeer.value != null)
                                        tr(language,"Phone connected","ဖုန်းချိတ်ဆက်ပြီး","接続済み")
                                    else tr(language,"Connect a phone first","ဖုန်းအရင်ချိတ်ဆက်ပါ","先に端末を接続"),
                                    color=secondary, fontSize=10.sp
                                )
                            }
                            Button(
                                onClick = { onShare(files.filter { it.selected }) },
                                enabled = files.any { it.selected } && nearby.connectedPeer.value != null && !nearby.isSending.value,
                                modifier = Modifier.widthIn(min=116.dp).height(48.dp),
                                colors = ButtonDefaults.buttonColors(containerColor=lilac),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text(
                                    if (nearby.isSending.value) tr(language,"Sending…","ပို့နေသည်…","送信中…")
                                    else tr(language,"SEND","ပို့မည်","送信"),
                                    color=ink, fontWeight=FontWeight.Bold
                                )
                            }
                        }
                    }
                }
                LevelPlayBanner(ads)
                NavigationBar(containerColor=surface, tonalElevation=14.dp,windowInsets=WindowInsets.navigationBars) {
                    listOf(Page.HOME to t.home,Page.FILES to t.files,Page.TRANSFERS to t.transfers,Page.SETTINGS to t.settings).forEach { (destination,title) ->
                        NavigationBarItem(selected=page==destination,onClick={pageName=destination.name},
                            icon={Text(when(destination){Page.HOME->"⌂";Page.FILES->"▦";Page.TRANSFERS->"⇄";Page.SETTINGS->"⚙";Page.SHAKE->"↔"},fontSize=20.sp)},
                            label={Text(title,fontSize=10.sp,fontWeight=if(page==destination) FontWeight.Bold else FontWeight.Medium)},colors=NavigationBarItemDefaults.colors(selectedIconColor=lilac,selectedTextColor=foreground,indicatorColor=if(dark) Color(0xFF302B4B) else Color(0xFFEAE5FF),unselectedIconColor=secondary,unselectedTextColor=secondary))
                    }
                }
            }
        }
    }
}

@Composable
private fun HomePage(t:Labels,files:List<ShareFile>,receivedCount:Int,language:String,fg:Color,sub:Color,surface:Color,dark:Boolean,
    nearby:NearbyManager,onAdvertise:()->Unit,onDiscover:()->Unit,onQuickConnect:()->Unit,onShowQr:()->Unit,onScanQr:()->Unit,pick:()->Unit,share:()->Unit,openFiles:()->Unit,onShake:()->Unit) {
    val connected = nearby.connectedPeer.value != null
    val selectedCount = files.count { it.selected }
    Column(Modifier.padding(horizontal=18.dp),verticalArrangement=Arrangement.spacedBy(18.dp)) {
        Box(
            Modifier.fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        if(dark) listOf(Color(0xFF172747),Color(0xFF29234B),Color(0xFF123A43))
                        else listOf(Color(0xFFE4EEFF),Color(0xFFF0E9FF),Color(0xFFE3F8F2))
                    ),
                    RoundedCornerShape(30.dp)
                )
                .padding(20.dp)
        ) {
            Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("MOMO  &  MIMI",color=if(dark) Color(0xFFC8C0FF) else Color(0xFF6555B6),
                            fontSize=10.sp,fontWeight=FontWeight.ExtraBold,letterSpacing=2.sp)
                        Spacer(Modifier.height(5.dp))
                        Text(tr(language,"Share beautifully.","လှပစွာ မျှဝေလိုက်ပါ။","もっと素敵にシェア。"),
                            color=fg,fontSize=23.sp,fontWeight=FontWeight.ExtraBold,letterSpacing=(-0.5).sp)
                        Text(tr(language,"Fast. Private. Effortless.","မြန်ဆန်၊ လုံခြုံ၊ လွယ်ကူ။","速く、安全、かんたん。"),
                            color=sub,fontSize=11.sp,fontWeight=FontWeight.Medium)
                    }
                    BrandWordmark(compact=false, dark=dark)
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().background(if(dark) Color(0x443B4569) else Color(0xAAFFFFFF),RoundedCornerShape(16.dp))
                        .padding(horizontal=13.dp,vertical=11.dp),
                    verticalAlignment=Alignment.CenterVertically
                ) {
                    Box(Modifier.size(9.dp).background(if(connected) mint else Color(0xFFFFC56D),CircleShape))
                    Column(Modifier.weight(1f).padding(start=10.dp)) {
                        Text(if(connected) tr(language,"Device connected","ဖုန်းချိတ်ဆက်ပြီး","接続済み")
                            else tr(language,"Ready to connect","ချိတ်ဆက်ရန် အသင့်","接続できます"),
                            color=fg,fontSize=12.sp,fontWeight=FontWeight.Bold)
                        Text(if(connected) tr(language,"You can start sharing files.","ဖိုင်များ စတင်မျှဝေနိုင်ပါပြီ။","ファイルを共有できます。")
                            else tr(language,"Connect nearby phones to share files.","ဖိုင်မျှဝေရန် အနီးအနားဖုန်းကို ချိတ်ဆက်ပါ။","近くの端末と接続して共有します。"),
                            color=sub,fontSize=10.sp)
                    }
                    Text(if(connected) "ONLINE" else "READY",color=if(connected) mint else Color(0xFFFFC56D),
                        fontSize=9.sp,fontWeight=FontWeight.ExtraBold,letterSpacing=0.7.sp)
                }
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr(language,"Start sharing","မျှဝေမှု စတင်ပါ","共有を始める"),color=fg,fontSize=19.sp,fontWeight=FontWeight.ExtraBold)
                Text(tr(language,"Choose what you want to do","လုပ်ဆောင်လိုတာကို ရွေးချယ်ပါ","操作を選択してください"),color=sub,fontSize=11.sp)
            }
            Text("2 ACTIONS",color=sub,fontSize=9.sp,fontWeight=FontWeight.Bold,letterSpacing=1.sp)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            PremiumActionTile(
                modifier=Modifier.weight(1f),title=tr(language,"Send files","ဖိုင်ပို့ရန်","ファイルを送信"),
                subtitle=tr(language,"Choose & share","ရွေးချယ်ပြီးပို့ရန်","選んで共有"),
                symbol="↑",tint=Color(0xFF8CCBFF),dark=dark,onClick=pick
            )
            PremiumActionTile(
                modifier=Modifier.weight(1f),title=tr(language,"Receive files","ဖိုင်လက်ခံရန်","ファイルを受信"),
                subtitle=tr(language,"Be discoverable","လက်ခံရန် အသင့်","受信待機"),
                symbol="↓",tint=Color(0xFFFFA9D2),dark=dark,onClick=onAdvertise
            )
        }
        Card(
            modifier=Modifier.fillMaxWidth().clickable { openFiles() },
            colors=CardDefaults.cardColors(containerColor=surface),
            shape=RoundedCornerShape(22.dp),
            elevation=CardDefaults.cardElevation(defaultElevation=1.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).background(if(dark) Color(0xFF292747) else Color(0xFFECE8FF),RoundedCornerShape(16.dp)),
                    contentAlignment=Alignment.Center) {
                    Text("▦",color=lilac,fontSize=24.sp,fontWeight=FontWeight.Bold)
                }
                Column(Modifier.weight(1f).padding(start=13.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Text(tr(language,"Your file library","သင့်ဖိုင်များ","ファイルライブラリ"),color=fg,fontWeight=FontWeight.Bold,fontSize=13.sp)
                    Text("${files.size} ${tr(language,"available","ဖိုင်","件")}  •  $receivedCount ${tr(language,"received","လက်ခံပြီး","受信済み")}",
                        color=sub,fontSize=10.sp)
                }
                Text("›",color=lilac,fontSize=28.sp,fontWeight=FontWeight.Light)
            }
        }
        OutlinedButton(
            onClick=onQuickConnect,
            modifier=Modifier.fillMaxWidth().height(54.dp),
            shape=RoundedCornerShape(17.dp),
            border=androidx.compose.foundation.BorderStroke(1.dp,if(dark) Color(0xFF514A79) else Color(0xFFD8D0FA)),
            colors=ButtonDefaults.outlinedButtonColors(contentColor=fg)
        ) {
            Text("⌁",fontSize=20.sp,color=mint)
            Spacer(Modifier.width(9.dp))
            Text(tr(language,"Find nearby devices","အနီးအနားဖုန်းများ ရှာရန်","近くの端末を検索"),fontWeight=FontWeight.Bold,fontSize=12.sp)
        }
        Card(
            modifier=Modifier.fillMaxWidth().clickable { onShake() },
            colors=CardDefaults.cardColors(containerColor=if(dark) Color(0xFF20223F) else Color(0xFFF0ECFF)),
            shape=RoundedCornerShape(22.dp)
        ) {
            Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).background(Color(0x339D8BFF),RoundedCornerShape(15.dp)),contentAlignment=Alignment.Center) {
                    Text("↔",color=lilac,fontSize=27.sp,fontWeight=FontWeight.Bold)
                }
                Column(Modifier.weight(1f).padding(start=13.dp)) {
                    Text(tr(language,"Shake to Connect","လှုပ်ခါပြီး ချိတ်ဆက်ရန်","シェイクして接続"),color=fg,fontWeight=FontWeight.ExtraBold,fontSize=14.sp)
                    Text(tr(language,"Both phones shake to connect automatically","ဖုန်းနှစ်လုံးစလုံး လှုပ်ခါပါက အလိုအလျောက်ချိတ်ဆက်မည်","両方の端末を振ると自動接続"),color=sub,fontSize=10.sp)
                }
                Text("›",color=lilac,fontSize=28.sp)
            }
        }
        if(selectedCount>0) {
            Button(onClick=share,modifier=Modifier.fillMaxWidth().height(54.dp),
                colors=ButtonDefaults.buttonColors(containerColor=lilac,contentColor=ink),shape=RoundedCornerShape(17.dp)) {
                Text(tr(language,"Send $selectedCount selected files","ရွေးထားသောဖိုင် $selectedCount ခု ပို့ရန်","選択した${selectedCount}件を送信"),
                    fontWeight=FontWeight.ExtraBold,fontSize=12.sp)
            }
        }
    }
}


@Composable
private fun ShakeConnectPage(language:String,fg:Color,sub:Color,surface:Color,dark:Boolean,nearby:NearbyManager,
    start:()->Unit,stop:()->Unit,shake:()->Unit) {
    val context=LocalContext.current
    var sensorAvailable by remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        val manager=context.getSystemService(android.content.Context.SENSOR_SERVICE) as SensorManager
        val sensor=manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        sensorAvailable=sensor!=null
        var lastShake=0L
        var lastMagnitude=0f
        val listener=object:SensorEventListener {
            override fun onAccuracyChanged(sensor:Sensor?,accuracy:Int) {}
            override fun onSensorChanged(event:SensorEvent) {
                val x=event.values[0]; val y=event.values[1]; val z=event.values[2]
                val magnitude=kotlin.math.sqrt((x*x+y*y+z*z).toDouble()).toFloat()
                val delta=kotlin.math.abs(magnitude-lastMagnitude)
                lastMagnitude=magnitude
                val now=System.currentTimeMillis()
                if(delta>13.5f && now-lastShake>1800L) { lastShake=now; shake() }
            }
        }
        if(sensor!=null) manager.registerListener(listener,sensor,SensorManager.SENSOR_DELAY_UI)
        start()
        onDispose { manager.unregisterListener(listener); stop() }
    }
    Column(Modifier.fillMaxWidth().padding(22.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(18.dp)) {
        Text(tr(language,"Shake to Connect","လှုပ်ခါပြီး ချိတ်ဆက်ရန်","シェイクして接続"),color=fg,fontSize=24.sp,fontWeight=FontWeight.ExtraBold)
        Text(tr(language,"Open this screen on both phones. When both phones are shaken, they will connect automatically.","ဖုန်းနှစ်လုံးစလုံးတွင် ဒီစာမျက်နှာကို ဖွင့်ထားပါ။ နှစ်ဖက်စလုံး လှုပ်ခါလိုက်သည်နှင့် အလိုအလျောက်ချိတ်ဆက်ပါမည်။","両方の端末でこの画面を開き、両方を振ると自動接続します。"),color=sub,fontSize=13.sp)
        Box(Modifier.fillMaxWidth().height(190.dp).background(if(dark) Color(0xFF1B2540) else Color(0xFFECEBFA),RoundedCornerShape(28.dp)),contentAlignment=Alignment.Center) {
            Text("📱   ↔   📱",fontSize=42.sp)
        }
        Text(if(nearby.connectedPeer.value!=null) tr(language,"Connected!","ချိတ်ဆက်ပြီးပါပြီ!","接続しました！") else nearby.status.value,
            color=if(nearby.connectedPeer.value!=null) mint else fg,fontSize=14.sp,fontWeight=FontWeight.Bold)
        Text(if(sensorAvailable) tr(language,"Shake your phone when both screens are ready.","ဖုန်းနှစ်လုံး အသင့်ဖြစ်ပါက ဖုန်းကို လှုပ်ခါပါ။","準備ができたら端末を振ってください。") else "Accelerometer sensor unavailable",
            color=sub,fontSize=11.sp)
        OutlinedButton(onClick=stop,modifier=Modifier.fillMaxWidth()) {
            Text(tr(language,"Stop Shake Mode","Shake Mode ပိတ်ရန်","シェイクモードを停止"))
        }
    }
}

@Composable
private fun PremiumActionTile(
    modifier:Modifier,title:String,subtitle:String,symbol:String,tint:Color,dark:Boolean,onClick:()->Unit
) {
    Card(
        modifier=modifier.height(132.dp).clickable(onClick=onClick),
        shape=RoundedCornerShape(23.dp),
        colors=CardDefaults.cardColors(containerColor=if(dark) Color(0xFF151F34) else Color.White),
        elevation=CardDefaults.cardElevation(defaultElevation=2.dp)
    ) {
        Column(Modifier.fillMaxSize().padding(14.dp),verticalArrangement=Arrangement.SpaceBetween) {
            Box(Modifier.size(42.dp).background(tint.copy(alpha=0.18f),RoundedCornerShape(14.dp)),contentAlignment=Alignment.Center) {
                Text(symbol,color=tint,fontSize=26.sp,fontWeight=FontWeight.ExtraBold)
            }
            Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Text(title,color=if(dark) paper else Color(0xFF172039),fontSize=13.sp,fontWeight=FontWeight.ExtraBold)
                Text(subtitle,color=if(dark) Color(0xFFAAB4CE) else Color(0xFF66718A),fontSize=10.sp)
            }
        }
    }
}

@Composable
private fun BrandWordmark(compact:Boolean, dark:Boolean, large:Boolean=false) {
    val blue = Color(0xFF36CFFF)
    val pink = Color(0xFFFF78C8)
    val title = if (dark) Color(0xFFF8F7FF) else Color(0xFF172039)
    Column(
        horizontalAlignment=Alignment.CenterHorizontally,
        verticalArrangement=Arrangement.Center,
        modifier=if (large) Modifier.padding(horizontal=8.dp, vertical=10.dp) else Modifier
    ) {
        Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.Center) {
            Text("MOMO", color=blue, fontSize=if(large) 28.sp else if(compact) 13.sp else 17.sp,
                fontWeight=FontWeight.Black, letterSpacing=if(large) 2.sp else 1.sp)
            Text("  &  ", color=title, fontSize=if(large) 17.sp else 10.sp, fontWeight=FontWeight.Bold)
            Text("MIMI", color=pink, fontSize=if(large) 28.sp else if(compact) 13.sp else 17.sp,
                fontWeight=FontWeight.Black, letterSpacing=if(large) 2.sp else 1.sp)
        }
        if (!compact || large) {
            Text("SHARE", color=title, fontSize=if(large) 13.sp else 8.sp,
                fontWeight=FontWeight.ExtraBold, letterSpacing=if(large) 5.sp else 3.sp)
        }
    }
}

@Composable
private fun MomoMimiSplash(dark:Boolean) {
    val titleColor = Color(0xFFF8F7FF)
    val accentBlue = Color(0xFF36CFFF)
    val accentPink = Color(0xFFFF78C8)
    val progress = remember { androidx.compose.animation.core.Animatable(0.08f) }
    LaunchedEffect(Unit) {
        progress.animateTo(
            targetValue = 0.92f,
            animationSpec = androidx.compose.animation.core.tween(
                durationMillis = 1850,
                easing = androidx.compose.animation.core.FastOutSlowInEasing
            )
        )
    }
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF07164A),Color(0xFF123D91),Color(0xFF2467B8),Color(0xFF101E55)))
        ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.fillMaxSize().padding(horizontal=28.dp, vertical=42.dp),
            horizontalAlignment=Alignment.CenterHorizontally,
            verticalArrangement=Arrangement.Center
        ) {
            Text("✦      ✧      ✦",color=Color(0xFFFFD8F2),fontSize=22.sp)
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier.size(220.dp).background(
                    Brush.radialGradient(listOf(Color(0x6646CFFF),Color(0x223B72FF),Color.Transparent)),
                    CircleShape
                ),
                contentAlignment=Alignment.Center
            ) {
                BrandWordmark(compact=false, dark=true, large=true)
            }
            Spacer(Modifier.height(16.dp))
            Text("Momo & Mimi",color=titleColor,fontSize=19.sp,fontWeight=FontWeight.Bold,letterSpacing=1.sp)
            Spacer(Modifier.height(13.dp))
            Text("◉  CONNECTING YOUR WORLD  ◉",color=Color(0xFFB9EFFF),fontSize=10.sp,fontWeight=FontWeight.Bold,letterSpacing=1.4.sp)
            Spacer(Modifier.height(46.dp))
            Text("Loading…",color=titleColor,fontSize=18.sp,fontWeight=FontWeight.Bold)
            Spacer(Modifier.height(13.dp))
            Box(
                Modifier.fillMaxWidth().height(13.dp).background(Color(0x664B8DFF),RoundedCornerShape(20.dp)).padding(2.dp)
            ) {
                Box(
                    Modifier.fillMaxWidth(progress.value).fillMaxHeight().background(
                        Brush.horizontalGradient(listOf(accentBlue,Color(0xFF8BDEFF),accentPink)),
                        RoundedCornerShape(20.dp)
                    )
                )
            }
            Spacer(Modifier.height(17.dp))
            Text("Share Faster • Connect Closer ♥",color=Color(0xFFE6E8FF),fontSize=13.sp,fontWeight=FontWeight.SemiBold)
            Spacer(Modifier.height(30.dp))
            Text("Made with Momo & Mimi",color=Color(0xFFB5C8F4),fontSize=10.sp)
        }
    }
}

@Composable
private fun MiniPill(text:String,dark:Boolean) {
    Box(Modifier.background(if(dark) Color(0x553B4569) else Color(0xAAFFFFFF),CircleShape).padding(horizontal=10.dp,vertical=7.dp)) {
        Text(text,color=if(dark) paper else Color(0xFF34405D),fontSize=9.sp,fontWeight=FontWeight.SemiBold)
    }
}
@Composable
private fun StatCard(label:String,value:String,surface:Color,fg:Color,sub:Color,modifier:Modifier) {
    Card(modifier,colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("✧",color=lilac,fontSize=21.sp); Text(value,color=fg,fontSize=23.sp,fontWeight=FontWeight.Bold)
            Text(label,color=sub,fontSize=11.sp)
        }
    }
}

@Composable
private fun FilesPage(t:Labels,files:List<ShareFile>,apps:List<InstalledApp>,kind:Kind,language:String,fg:Color,sub:Color,surface:Color,dark:Boolean,
    nearby:NearbyManager,fileMessage:String,setKind:(Kind)->Unit,pick:()->Unit,scan:()->Unit,toggle:(ShareFile)->Unit,toggleApp:(InstalledApp)->Unit,remove:(ShareFile)->Unit,clear:()->Unit,share:()->Unit,sendNearby:()->Unit) {
    var search by rememberSaveable { mutableStateOf("") }
    var previewFile by remember { mutableStateOf<ShareFile?>(null) }
    val filtered=files.filter { f -> f.name.contains(search,ignoreCase=true) && when(kind) {
        Kind.ALL -> true
        Kind.IMAGE -> f.mime?.startsWith("image/")==true
        Kind.VIDEO -> f.mime?.startsWith("video/")==true
        Kind.MUSIC -> f.mime?.startsWith("audio/")==true || f.name.substringAfterLast('.', "").lowercase() in listOf("mp3","m4a","aac","wav","ogg","flac","opus","wma")
        Kind.DOC -> f.mime=="application/pdf" || f.name.substringAfterLast('.', "").lowercase() in listOf("pdf","txt","doc","docx","xls","xlsx","ppt","pptx")
        Kind.OTHER -> f.mime?.startsWith("image/")!=true && f.mime?.startsWith("video/")!=true && f.mime!="application/pdf" && !f.name.endsWith(".apk", true)
        Kind.APPS -> f.name.endsWith(".apk", true)
    } }
    Column(Modifier.padding(horizontal=18.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Text(t.files,color=fg,fontSize=25.sp,fontWeight=FontWeight.ExtraBold)
        Card(
            modifier=Modifier.fillMaxWidth(),
            colors=CardDefaults.cardColors(containerColor=surface),
            shape=RoundedCornerShape(22.dp),
            elevation=CardDefaults.cardElevation(defaultElevation=1.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal=15.dp,vertical=13.dp),
                verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                    Text(
                        files.count { it.selected }.toString()+" "+tr(language,"selected","ရွေးထားသည်","選択済み"),
                        color=fg,fontSize=16.sp,fontWeight=FontWeight.Bold
                    )
                    Text(
                        files.size.toString()+" "+tr(language,"files","ဖိုင်","件")+" • "+sizeText(files.mapNotNull { it.bytes }.sum()),
                        color=sub,fontSize=10.sp
                    )
                }
                TextButton(onClick=clear,enabled=files.any { it.selected }) {
                    Text(tr(language,"Clear selection","ရွေးချယ်မှုဖျက်ရန်","選択解除"),color=lilac,fontSize=11.sp)
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf(Kind.ALL to t.all,Kind.IMAGE to t.images,Kind.VIDEO to t.videos,Kind.MUSIC to tr(language,"Music","သီချင်း","音楽"),Kind.DOC to t.docs,Kind.OTHER to t.other,Kind.APPS to t.apps).forEach { (item,title) ->
                val active=kind==item
                Box(Modifier.background(if(active) lilac else surface,RoundedCornerShape(50)).clickable { setKind(item) }.padding(horizontal=14.dp,vertical=9.dp)) {
                    Text(title,color=if(active) ink else fg,fontSize=11.sp,fontWeight=FontWeight.SemiBold)
                }
            }
        }
        OutlinedTextField(value=search,onValueChange={search=it},modifier=Modifier.fillMaxWidth(),
            placeholder={Text(tr(language,"Search files on this phone","ဖိုင်အမည်ဖြင့် ရှာရန်","ファイル名で検索"),fontSize=12.sp)},
            leadingIcon={Text("⌕",fontSize=22.sp,color=sub)},singleLine=true,shape=RoundedCornerShape(17.dp),
            colors=OutlinedTextFieldDefaults.colors(focusedBorderColor=lilac,unfocusedBorderColor=if(dark) Color(0xFF34415D) else Color(0xFFD9DDED),cursorColor=lilac))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(onClick=scan,modifier=Modifier.weight(1f).height(50.dp),shape=RoundedCornerShape(15.dp),colors=ButtonDefaults.buttonColors(containerColor=lilac)) {
                Text(tr(language,"Scan phone","ဖုန်းထဲမှရှာရန်","端末をスキャン"),color=ink,fontWeight=FontWeight.Bold,fontSize=11.sp)
            }
            OutlinedButton(onClick=pick,modifier=Modifier.weight(1f).height(50.dp),shape=RoundedCornerShape(15.dp)) {
                Text(tr(language,"Browse storage","ဖိုင်ရွေးရန်","ストレージ参照"),color=fg,fontSize=11.sp)
            }
        }
        if(fileMessage.isNotBlank()) Text(fileMessage,color=sub,fontSize=11.sp)
        if (kind == Kind.APPS) {
            if (apps.isEmpty()) {
                Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
                    Column(Modifier.fillMaxWidth().padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text("No installed apps found",color=fg,fontWeight=FontWeight.Bold)
                        Text(fileMessage.ifBlank { "Tap Apps again to scan this phone." },color=sub,fontSize=11.sp)
                    }
                }
            } else {
                apps.filter { it.name.contains(search, ignoreCase=true) }.forEach { app ->
                    val chosen = app.parts.all { part -> files.firstOrNull { it.uri == part.uri }?.selected == true }
                    Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(18.dp),
                        modifier=Modifier.fillMaxWidth().clickable { toggleApp(app) }) {
                        Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                            if (app.icon != null) androidx.compose.foundation.Image(
                                app.icon.asImageBitmap(), contentDescription=app.name,
                                modifier=Modifier.size(52.dp), contentScale=androidx.compose.ui.layout.ContentScale.Fit
                            ) else Box(Modifier.size(52.dp),contentAlignment=Alignment.Center) { Text("▣",color=lilac,fontSize=28.sp) }
                            Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
                                Text(app.name,color=fg,fontWeight=FontWeight.SemiBold,fontSize=13.sp,maxLines=2)
                                Text(app.parts.size.toString()+" APK part(s) • "+sizeText(app.parts.mapNotNull { it.bytes }.sum()),color=sub,fontSize=10.sp)
                            }
                            Checkbox(checked=chosen,onCheckedChange={ toggleApp(app) })
                        }
                    }
                }
            }
        } else if(filtered.isEmpty()) {
            Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
                Column(Modifier.fillMaxWidth().padding(28.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text("▤",color=lilac,fontSize=38.sp); Text(t.empty,color=fg,fontWeight=FontWeight.Bold); Text(t.description,color=sub,fontSize=12.sp)
                }
            }
        } else {
            filtered.forEach { file ->
                val canPreview = file.mime?.startsWith("image/")==true || file.mime?.startsWith("video/")==true ||
                    file.mime?.startsWith("audio/")==true ||
                    file.name.substringAfterLast(".","").lowercase() in listOf("jpg","jpeg","png","gif","webp","mp4","mkv","mov","3gp","webm","mp3","m4a","aac","wav","ogg","flac","opus","wma")
                Card(
                    modifier=Modifier.fillMaxWidth().clickable {
                        if (canPreview) previewFile=file else toggle(file)
                    },
                    colors=CardDefaults.cardColors(containerColor=surface),
                    shape=RoundedCornerShape(20.dp),
                    elevation=CardDefaults.cardElevation(defaultElevation=1.dp)
                ) {
                    Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                        FileThumbnail(file=file, dark=dark, modifier=Modifier.size(62.dp))
                        Column(Modifier.weight(1f).padding(horizontal=11.dp)) {
                            Text(file.name,color=fg,fontSize=12.sp,fontWeight=FontWeight.Bold,maxLines=2)
                            Text(sizeText(file.bytes),color=sub,fontSize=10.sp,fontWeight=FontWeight.Medium)
                        }
                        Checkbox(checked=file.selected,onCheckedChange={ toggle(file) })
                        Text("×",color=sub,fontSize=22.sp,modifier=Modifier.clickable { remove(file) }.padding(6.dp))
                    }
                }
            }
            OutlinedButton(onClick=clear,modifier=Modifier.fillMaxWidth()) { Text(t.clear,color=fg) }
        }
        previewFile?.let { selected -> FilePreviewDialog(selected) { previewFile=null } }
    }
}

@Composable
private fun FilePreviewDialog(file: ShareFile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val extension = file.name.substringAfterLast(".", "").lowercase()
    val isAudio = file.mime?.startsWith("audio/") == true || extension in listOf("mp3","m4a","aac","wav","ogg","flac","opus","wma")
    if (isAudio) {
        var player by remember(file.uri) { mutableStateOf<android.media.MediaPlayer?>(null) }
        var playing by remember(file.uri) { mutableStateOf(false) }
        var error by remember(file.uri) { mutableStateOf<String?>(null) }
        DisposableEffect(file.uri) { onDispose { runCatching { player?.stop() }; player?.release(); player = null } }
        Dialog(onDismissRequest=onDismiss) {
            Surface(shape=RoundedCornerShape(22.dp),color=panelDark) {
                Column(Modifier.fillMaxWidth().padding(22.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    Text("♫",color=lilac,fontSize=48.sp)
                    Text(file.name,color=Color.White,fontWeight=FontWeight.Bold,fontSize=14.sp,maxLines=3)
                    Text(sizeText(file.bytes),color=Color.LightGray,fontSize=11.sp)
                    Row(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                        Button(onClick={
                            runCatching {
                                if (player == null) {
                                    player = android.media.MediaPlayer().apply {
                                        setDataSource(context, file.uri)
                                        setOnCompletionListener { playing=false }
                                        prepare()
                                    }
                                }
                                if (playing) { player?.pause(); playing=false } else { player?.start(); playing=true }
                            }.onFailure { error=it.localizedMessage ?: "Unable to play this audio" }
                        },colors=ButtonDefaults.buttonColors(containerColor=lilac)) { Text(if(playing) "Pause" else "Play",color=ink,fontWeight=FontWeight.Bold) }
                        OutlinedButton(onClick={ runCatching { player?.stop() }; player?.release(); player=null; playing=false }) { Text("Stop",color=Color.White) }
                    }
                    error?.let { Text(it,color=Color(0xFFFFB4AB),fontSize=11.sp) }
                    TextButton(onClick=onDismiss) { Text("Close",color=Color.White) }
                }
            }
        }
    } else {
    val isVideo = file.mime?.startsWith("video/") == true || file.name.substringAfterLast(".","").lowercase() in listOf("mp4","mkv","mov","3gp","webm","avi")
    if (isVideo) {
        val player = remember(file.uri) { VideoView(context) }
        DisposableEffect(player) { onDispose { runCatching { player.stopPlayback() } } }
        Dialog(onDismissRequest=onDismiss) {
            Surface(shape=RoundedCornerShape(20.dp),color=Color.Black) {
                Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(file.name,color=Color.White,fontWeight=FontWeight.SemiBold,maxLines=2)
                    AndroidView(factory={ player.apply {
                        val controller=MediaController(context)
                        controller.setAnchorView(this)
                        setMediaController(controller)
                        setVideoURI(file.uri)
                        setOnPreparedListener { it.isLooping=false; start() }
                    } }, modifier=Modifier.fillMaxWidth().heightIn(min=220.dp,max=440.dp))
                    TextButton(onClick=onDismiss) { Text("Close",color=Color.White) }
                }
            }
        }
    } else {
        var bitmap by remember(file.uri) { mutableStateOf<Bitmap?>(null) }
        LaunchedEffect(file.uri) {
            bitmap=withContext(Dispatchers.IO) { runCatching {
                if (Build.VERSION.SDK_INT >= 29) context.contentResolver.loadThumbnail(file.uri,Size(1800,1800),null)
                else context.contentResolver.openInputStream(file.uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
            }.getOrNull() }
        }
        Dialog(onDismissRequest=onDismiss) {
            Surface(shape=RoundedCornerShape(20.dp),color=Color.Black) {
                Column(Modifier.fillMaxWidth().padding(10.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Text(file.name,color=Color.White,fontWeight=FontWeight.SemiBold,maxLines=2)
                    if(bitmap!=null) androidx.compose.foundation.Image(bitmap!!.asImageBitmap(),contentDescription=file.name,
                        modifier=Modifier.fillMaxWidth().heightIn(max=620.dp),contentScale=androidx.compose.ui.layout.ContentScale.Fit)
                    else Text("Unable to open this image",color=Color.White,modifier=Modifier.padding(30.dp))
                    TextButton(onClick=onDismiss) { Text("Close",color=Color.White) }
                }
            }
        }
    }
    }
}

@Composable
private fun TransfersPage(
    t:Labels,language:String,fg:Color,sub:Color,surface:Color,nearby:NearbyManager,
    onSave:(ReceivedShareFile)->Unit,onAdvertise:()->Unit,onDiscover:()->Unit,onQuickConnect:()->Unit,onShowQr:()->Unit,onScanQr:()->Unit
) {
    val context = LocalContext.current
    var previewReceived by remember { mutableStateOf<ReceivedShareFile?>(null) }
    var historyFilter by rememberSaveable { mutableStateOf("All") }
    val history = nearby.transferHistory
    val filteredHistory = history.filter { item ->
        when (historyFilter) {
            "Sent" -> item.direction == "Sent"
            "Received" -> item.direction == "Received"
            "Failed" -> !item.success
            else -> true
        }
    }
    val sentCount = history.count { it.direction == "Sent" }
    val receivedCount = history.count { it.direction == "Received" }
    val failedCount = history.count { !it.success }

    Column(Modifier.padding(horizontal=18.dp),verticalArrangement=Arrangement.spacedBy(17.dp)) {
        Text(t.transfers,color=fg,fontSize=25.sp,fontWeight=FontWeight.ExtraBold)
        Text(tr(language,"DEVICE CONNECTION","ဖုန်းချိတ်ဆက်မှု","端末接続"),color=sub,fontSize=10.sp,fontWeight=FontWeight.Bold,letterSpacing=1.sp)
        NearbyPanel(nearby,language,fg,sub,surface,onAdvertise,onDiscover,onQuickConnect,onShowQr,onScanQr)

        Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(38.dp).background(if(nearby.isSending.value) Color(0x3348CFAE) else if(fg==paper) raised else Color(0xFFEAE7FA),CircleShape),contentAlignment=Alignment.Center) {
                        Text(if(nearby.isSending.value) "↗" else "⇄",color=if(nearby.isSending.value) mint else lilac,fontSize=20.sp,fontWeight=FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f).padding(start=10.dp)) {
                        Text(tr(language,"Transfer status","လွှဲပြောင်းမှုအခြေအနေ","転送状況"),color=fg,fontWeight=FontWeight.Bold,fontSize=15.sp)
                        Text(nearby.status.value,color=sub,fontSize=11.sp,maxLines=2)
                    }
                    if(nearby.isSending.value) {
                        CircularProgressIndicator(modifier=Modifier.size(21.dp),strokeWidth=2.dp,color=mint)
                    }
                }
                if (nearby.transferLabel.value.isNotBlank()) {
                    HorizontalDivider(color=if(fg==paper) raised else Color(0xFFEAE7FA))
                    Text(nearby.transferLabel.value,color=fg,fontSize=12.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
                    LinearProgressIndicator(progress={nearby.transferProgress.value.coerceIn(0,100)/100f},modifier=Modifier.fillMaxWidth(),color=mint,trackColor=if(fg==paper) raised else Color(0xFFE6E2F2))
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                        Text(nearby.transferProgress.value.toString()+"%",color=fg,fontSize=25.sp,fontWeight=FontWeight.ExtraBold)
                        Column(horizontalAlignment=Alignment.End) {
                            Text(tr(language,"TRANSFER SPEED","လွှဲပြောင်းနှုန်း","転送速度"),color=sub,fontSize=9.sp,fontWeight=FontWeight.Bold)
                            Text(formatSpeed(nearby.transferSpeedBytesPerSecond.value),color=mint,fontSize=17.sp,fontWeight=FontWeight.Bold)
                        }
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                        Column {
                            Text(tr(language,"TRANSFERRED","လွှဲပြီး","転送済み"),color=sub,fontSize=9.sp,fontWeight=FontWeight.Bold)
                            Text(sizeText(nearby.transferredBytes.value)+" / "+sizeText(nearby.totalTransferBytes.value),color=fg,fontSize=11.sp,fontWeight=FontWeight.SemiBold)
                        }
                        Column(horizontalAlignment=Alignment.End) {
                            Text(tr(language,"TIME LEFT","ကျန်ချိန်","残り時間"),color=sub,fontSize=9.sp,fontWeight=FontWeight.Bold)
                            Text(nearby.transferEtaSeconds.value?.let { formatDuration(it) } ?: "—",color=fg,fontSize=11.sp,fontWeight=FontWeight.SemiBold)
                        }
                    }
                }
                HorizontalDivider(color=if(fg==paper) raised else Color(0xFFEAE7FA))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    Text(tr(language,"Files waiting in queue","တန်းစီစောင့်ဆိုင်းနေသောဖိုင်များ","待機中のファイル"),color=sub,fontSize=11.sp)
                    Text(nearby.queuedCount.value.toString(),color=fg,fontSize=14.sp,fontWeight=FontWeight.Bold)
                }
            }
        }

        Text(tr(language,"TRANSFER HISTORY","လွှဲပြောင်းမှုမှတ်တမ်း","転送履歴"),color=fg,fontWeight=FontWeight.Bold,fontSize=14.sp)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(7.dp)) {
            listOf("All","Sent","Received","Failed").forEach { filter ->
                val active = historyFilter == filter
                val label = when(filter) {
                    "Sent" -> tr(language,"Sent","ပို့ပြီး","送信")
                    "Received" -> tr(language,"Received","လက်ခံ","受信")
                    "Failed" -> tr(language,"Failed","မအောင်မြင်","失敗")
                    else -> tr(language,"All","အားလုံး","すべて")
                }
                Box(Modifier.weight(1f).background(if(active) lilac else surface,RoundedCornerShape(12.dp))
                    .clickable { historyFilter=filter }.padding(vertical=10.dp),contentAlignment=Alignment.Center) {
                    Text(label,color=if(active) ink else fg,fontSize=10.sp,fontWeight=FontWeight.Bold)
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf(
                Triple(tr(language,"Sent","ပို့ပြီး","送信"),sentCount.toString(),Color(0xFF78B8FF)),
                Triple(tr(language,"Received","လက်ခံ","受信"),receivedCount.toString(),mint),
                Triple(tr(language,"Failed","မအောင်မြင်","失敗"),failedCount.toString(),Color(0xFFE59A70))
            ).forEach { (label,value,tint) ->
                Card(modifier=Modifier.weight(1f),colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text(value,color=tint,fontSize=20.sp,fontWeight=FontWeight.ExtraBold)
                        Text(label,color=sub,fontSize=10.sp,fontWeight=FontWeight.SemiBold)
                    }
                }
            }
        }
        if (filteredHistory.isEmpty()) {
            Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(22.dp),elevation=CardDefaults.cardElevation(defaultElevation=2.dp)) {
                Column(Modifier.fillMaxWidth().padding(25.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(7.dp)) {
                    Text("⇄",color=lilac,fontSize=38.sp)
                    Text(
                        if(history.isEmpty()) tr(language,"No transfer history yet","လွှဲပြောင်းမှုမှတ်တမ်း မရှိသေးပါ","転送履歴はまだありません")
                        else tr(language,"Nothing in this filter","ဒီအမျိုးအစားမှာ မှတ်တမ်းမရှိပါ","この項目の履歴はありません"),
                        color=fg,fontWeight=FontWeight.Bold,fontSize=14.sp
                    )
                    Text(tr(language,"Your sent and received files will appear here.","ပို့ပြီး၊ လက်ခံပြီးသောဖိုင်များကို ဒီမှာမြင်ရပါမယ်။","送受信したファイルがここに表示されます。"),color=sub,fontSize=11.sp)
                }
            }
        } else {
            filteredHistory.forEach { item ->
                Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(20.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
                    Row(Modifier.fillMaxWidth().padding(13.dp),verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).background(if(item.success) Color(0x333DBD9B) else Color(0x33E59A70),CircleShape),contentAlignment=Alignment.Center) {
                            Text(if(item.direction=="Sent") "↗" else "↙",color=if(item.success) mint else Color(0xFFE59A70),fontSize=20.sp,fontWeight=FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f).padding(horizontal=10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)) {
                            Text(item.name,color=fg,fontSize=12.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
                            Text((if(item.direction=="Sent") tr(language,"Sent","ပို့ပြီး","送信") else tr(language,"Received","လက်ခံရရှိ","受信"))+" • "+sizeText(item.bytes),color=sub,fontSize=10.sp)
                            Text(java.text.SimpleDateFormat("yyyy-MM-dd  HH:mm",java.util.Locale.getDefault()).format(java.util.Date(item.id)),color=sub,fontSize=9.sp)
                        }
                        Column(horizontalAlignment=Alignment.End) {
                            Text(if(item.success) "✓" else "!",color=if(item.success) mint else Color(0xFFE59A70),fontSize=17.sp,fontWeight=FontWeight.Bold)
                            Text(if(item.success) tr(language,"Done","ပြီးဆုံး","完了") else tr(language,"Failed","မအောင်မြင်","失敗"),color=if(item.success) mint else Color(0xFFE59A70),fontSize=9.sp)
                        }
                    }
                }
            }
        }

        Text(tr(language,"RECEIVED FILES","လက်ခံရရှိသောဖိုင်များ","受信ファイル"),color=fg,fontWeight=FontWeight.Bold,fontSize=14.sp)
        if (nearby.receivedFiles.isEmpty()) {
            Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(20.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
                Text(tr(language,"Files received on this phone will be listed here.","ဒီဖုန်းမှာ လက်ခံရရှိတဲ့ဖိုင်တွေ ဒီမှာပေါ်လာပါမယ်။","この端末で受信したファイルがここに表示されます。"),color=sub,fontSize=11.sp,modifier=Modifier.padding(18.dp))
            }
        } else {
            nearby.receivedFiles.forEach { received ->
                Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(20.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
                    Row(Modifier.fillMaxWidth().padding(13.dp),verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.size(42.dp).background(if(fg==paper) raised else Color(0xFFEAE7FA),RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center) {
                            Text(fileGlyph(android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(received.name.substringAfterLast(".","").lowercase())),color=lilac,fontSize=19.sp)
                        }
                        Column(Modifier.weight(1f).padding(horizontal=10.dp)) {
                            Text(received.name,color=fg,fontWeight=FontWeight.SemiBold,fontSize=12.sp,maxLines=2)
                            Text(sizeText(received.file.length()),color=sub,fontSize=10.sp)
                        }
                        val extension=received.name.substringAfterLast(".","").lowercase()
                        if(extension in listOf("jpg","jpeg","png","gif","webp","bmp","heic","mp4","mkv","mov","3gp","webm","avi")) {
                            TextButton(onClick={previewReceived=received}) { Text(tr(language,"View","ကြည့်ရန်","表示"),color=lilac,fontSize=10.sp) }
                        }
                        if(received.name.endsWith(".apk",true)) {
                            Button(onClick={installReceivedApk(context,received.file)},colors=ButtonDefaults.buttonColors(containerColor=mint),contentPadding=PaddingValues(horizontal=10.dp,vertical=7.dp)) {
                                Text(tr(language,"Install","တပ်ဆင်","インストール"),color=ink,fontSize=10.sp)
                            }
                        }
                        TextButton(onClick={nearby.removeReceived(received)}) { Text(tr(language,"Remove","ဖယ်ရှား","削除"),color=sub,fontSize=10.sp) }
                    }
                }
            }
        }
    }
    previewReceived?.let { received ->
        val mime = when (received.name.substringAfterLast(".", "").lowercase()) {
            "jpg","jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "heic" -> "image/heic"
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            else -> "application/octet-stream"
        }
        FilePreviewDialog(ShareFile(Uri.fromFile(received.file),received.name,received.file.length(),mime,false),{previewReceived=null})
    }
}

@Composable
private fun SettingsPage(t:Labels,language:String,dark:Boolean,fg:Color,sub:Color,surface:Color,ads:LevelPlayAdsController,
    setLanguage:(String)->Unit,setDark:(Boolean)->Unit) {
    val context = LocalContext.current
    var showPrivacy by remember { mutableStateOf(false) }
    var latestUpdate by remember { mutableStateOf<ReleaseUpdate?>(null) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateError by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    val versionName = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName,0).versionName }.getOrNull() ?: "0.5.0"
    }
    LaunchedEffect(Unit) {
        checkingUpdate = true
        try {
            latestUpdate = fetchLatestRelease(versionName)
            if (latestUpdate != null) showUpdateDialog = true
        } catch (_: Exception) { updateError = true }
        checkingUpdate = false
    }
    fun checkForUpdates() {
        if (checkingUpdate) return
        checkingUpdate = true
        updateError = false
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch {
            try {
                latestUpdate = fetchLatestRelease(versionName)
                if (latestUpdate != null) showUpdateDialog = true
            } catch (_: Exception) { updateError = true }
            finally { checkingUpdate = false }
        }
    }
    fun openWebPage(url:String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url))) }
            .onFailure { android.widget.Toast.makeText(context,"No app can open this link.",android.widget.Toast.LENGTH_SHORT).show() }
    }
    Column(Modifier.padding(horizontal=18.dp),verticalArrangement=Arrangement.spacedBy(17.dp)) {
        Text(t.settings,color=fg,fontSize=27.sp,fontWeight=FontWeight.ExtraBold,letterSpacing=(-0.5).sp)
        Text(tr(language,"PERSONALIZE YOUR APP","သင့် App ကို စိတ်ကြိုက်ပြင်ဆင်ပါ","アプリをカスタマイズ"),color=sub,fontSize=10.sp,fontWeight=FontWeight.Bold,letterSpacing=1.sp)

        Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
            Column(Modifier.fillMaxWidth().padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Box(Modifier.size(38.dp).background(if(dark) raised else Color(0xFFEAE7FA),RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center) {
                        Text("文",color=lilac,fontWeight=FontWeight.Bold,fontSize=17.sp)
                    }
                    Column(Modifier.weight(1f).padding(start=11.dp)) {
                        Text(t.language,color=fg,fontWeight=FontWeight.Bold,fontSize=14.sp)
                        Text(tr(language,"Choose the language used across the app.","App တစ်ခုလုံးမှာ အသုံးပြုမယ့် ဘာသာစကားကို ရွေးပါ။","アプリ全体で使用する言語を選択します。"),color=sub,fontSize=10.sp)
                    }
                }
                listOf("English","မြန်မာ","日本語").forEach { option ->
                    val active=language==option
                    Row(Modifier.fillMaxWidth().background(if(active) (if(dark) Color(0x334CBAA3) else Color(0xFFE4F6F0)) else if(dark) raised else Color(0xFFF4F2FA),RoundedCornerShape(13.dp))
                        .clickable { setLanguage(option) }.padding(horizontal=13.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text(when(option) { "မြန်မာ" -> "🇲🇲"; "日本語" -> "🇯🇵"; else -> "🇬🇧" },fontSize=17.sp)
                        Text(option,color=fg,fontSize=12.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f).padding(start=10.dp))
                        if(active) Text("✓",color=if(dark) mint else Color(0xFF168C77),fontSize=17.sp,fontWeight=FontWeight.ExtraBold)
                    }
                }
            }
        }

        Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
            Row(Modifier.fillMaxWidth().padding(20.dp),verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(38.dp).background(if(dark) raised else Color(0xFFEAE7FA),RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center) {
                    Text(if(dark) "☾" else "☀",color=lilac,fontSize=20.sp)
                }
                Column(Modifier.weight(1f).padding(start=11.dp)) {
                    Text(t.theme,color=fg,fontWeight=FontWeight.Bold,fontSize=14.sp)
                    Text(tr(language,"Switch between dark and light appearance.","အမှောင်နဲ့ အလင်း အသွင်အပြင်ကို ပြောင်းပါ။","ダークとライトの表示を切り替えます。"),color=sub,fontSize=10.sp)
                    Text(if(dark) t.dark else t.light,color=if(dark) mint else Color(0xFF168C77),fontSize=10.sp,fontWeight=FontWeight.Bold)
                }
                Switch(checked=dark,onCheckedChange=setDark,colors=SwitchDefaults.colors(checkedThumbColor=Color(0xFF17152B),checkedTrackColor=lilac,checkedBorderColor=lilac,uncheckedThumbColor=Color(0xFF66718A),uncheckedTrackColor=Color(0xFFE1E5EF)))
            }
        }

        Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text("ADVERTISEMENT STATUS",color=fg,fontWeight=FontWeight.Bold,fontSize=14.sp)
                Text(ads.status,color=if(ads.isInitialized) Color(0xFF36B98F) else sub,fontSize=12.sp)
                Text(ads.diagnostic,color=sub,fontSize=11.sp)
                if (!ads.isInitialized) OutlinedButton(onClick={ ads.initialize() },modifier=Modifier.fillMaxWidth()) {
                    Text("RETRY AD INITIALIZATION",color=fg)
                }
            }
        }

        Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Text(tr(language,"HOW TO SHARE","ဖိုင်မျှဝေနည်း","共有方法"),color=fg,fontWeight=FontWeight.Bold,fontSize=14.sp)
                listOf(
                    Triple("1",tr(language,"Open Send or Receive","Send သို့မဟုတ် Receive ကိုဖွင့်ပါ","送信または受信を開く"),tr(language,"Choose the role for each phone.","ဖုန်းတစ်လုံးစီမှာ လုပ်ဆောင်မယ့်အခန်းကဏ္ဍကို ရွေးပါ။","各端末で役割を選びます。")),
                    Triple("2",tr(language,"Connect both phones","ဖုန်းနှစ်လုံးကို ချိတ်ဆက်ပါ","2台の端末を接続"),tr(language,"Use nearby search or scan the QR code.","အနီးအနားရှာဖွေမှု သို့မဟုတ် QR ကုဒ်ကို အသုံးပြုပါ။","近くの端末検索またはQRコードを使用します。")),
                    Triple("3",tr(language,"Confirm and transfer","အတည်ပြုပြီး ပို့ပါ","確認して転送"),tr(language,"Compare the security code on both phones before accepting.","လက်ခံမီ ဖုန်းနှစ်လုံးရှိ လုံခြုံရေးကုဒ်ကို တိုက်စစ်ပါ။","承認前に両方の端末で確認コードを照合します。"))
                ).forEach { (number,title,description) ->
                    Row(verticalAlignment=Alignment.Top) {
                        Box(Modifier.size(27.dp).background(if(dark) raised else Color(0xFFEAE7FA),CircleShape),contentAlignment=Alignment.Center) {
                            Text(number,color=lilac,fontSize=11.sp,fontWeight=FontWeight.Bold)
                        }
                        Column(Modifier.weight(1f).padding(start=10.dp)) {
                            Text(title,color=fg,fontWeight=FontWeight.SemiBold,fontSize=12.sp)
                            Text(description,color=sub,fontSize=10.sp,lineHeight=15.sp)
                        }
                    }
                }
            }
        }


        Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(tr(language,"APP UPDATES","App Update","アプリの更新"),color=fg,fontWeight=FontWeight.Bold,fontSize=14.sp)
                Text(
                    if (checkingUpdate) tr(language,"Checking GitHub for updates…","GitHub မှ Update အသစ် စစ်ဆေးနေသည်…","GitHubで更新を確認中…")
                    else if (latestUpdate != null) tr(language,"Version " + latestUpdate!!.version + " is available.","Version " + latestUpdate!!.version + " အသစ်ရှိပါပြီ။","バージョン " + latestUpdate!!.version + " を利用できます。")
                    else if (updateError) tr(language,"Could not check right now. Check your internet connection.","ယခုစစ်ဆေး၍မရပါ။ Internet ချိတ်ဆက်မှုကို စစ်ဆေးပါ။","現在確認できません。ネット接続を確認してください。")
                    else tr(language,"You are using Version " + versionName + ".","လက်ရှိ Version " + versionName + " ကို အသုံးပြုနေသည်။","現在のバージョン：" + versionName),
                    color=sub,fontSize=11.sp
                )
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                    OutlinedButton(onClick={checkForUpdates()},enabled=!checkingUpdate) {
                        Text(if(checkingUpdate) tr(language,"Checking…","စစ်ဆေးနေသည်…","確認中…") else tr(language,"Check for updates","Update စစ်ဆေးရန်","更新を確認"))
                    }
                    if(latestUpdate!=null) {
                        Spacer(Modifier.width(8.dp))
                        Button(onClick={downloadReleaseApk(context,latestUpdate!!)}) {
                            Text(tr(language,"Download","Download","ダウンロード"))
                        }
                    }
                }
            }
        }

        Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Text(tr(language,"LEGAL & SUPPORT","မူဝါဒနှင့် အကူအညီ","ポリシーとサポート"),color=fg,fontWeight=FontWeight.Bold,fontSize=14.sp)
                Row(Modifier.fillMaxWidth().clickable { showPrivacy=true },verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr(language,"Privacy Policy","ကိုယ်ရေးအချက်အလက် မူဝါဒ","プライバシーポリシー"),color=fg,fontWeight=FontWeight.SemiBold,fontSize=12.sp)
                        Text(tr(language,"Permissions, file handling and advertising","ခွင့်ပြုချက်၊ ဖိုင်များနှင့် ကြော်ငြာဒေတာ","権限・ファイル・広告データ"),color=sub,fontSize=10.sp)
                    }
                    Text("›",color=sub,fontSize=23.sp)
                }
                HorizontalDivider(color=if(dark) raised else Color(0xFFEAE7FA))
                listOf(
                    Triple(tr(language,"Contact","ဆက်သွယ်ရန်","お問い合わせ"),"momoandmimi.rf.gd/contact/","https://momoandmimi.rf.gd/contact/"),
                    Triple(tr(language,"Official website","တရားဝင် ဝဘ်ဆိုဒ်","公式ウェブサイト"),"momoandmimi.rf.gd","https://momoandmimi.rf.gd/"),
                    Triple(tr(language,"Blog","ဘလော့ဂ်","ブログ"),"momoandmimi.rf.gd/blog/","https://momoandmimi.rf.gd/blog/")
                ).forEachIndexed { index,item ->
                    Row(Modifier.fillMaxWidth().clickable { openWebPage(item.third) },verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.first,color=fg,fontWeight=FontWeight.SemiBold,fontSize=12.sp)
                            Text(item.second,color=sub,fontSize=10.sp)
                        }
                        Text("↗",color=sub,fontSize=17.sp)
                    }
                    if(index<2) HorizontalDivider(color=if(dark) raised else Color(0xFFEAE7FA))
                }
            }
        }

        Card(colors=CardDefaults.cardColors(containerColor=surface),shape=RoundedCornerShape(24.dp),elevation=CardDefaults.cardElevation(defaultElevation=1.dp)) {
            Row(Modifier.fillMaxWidth().padding(17.dp),verticalAlignment=Alignment.CenterVertically) {
                BrandWordmark(compact=true, dark=dark)
                Column(Modifier.weight(1f).padding(start=12.dp)) {
                    Text("Momo And Mimi Share",color=fg,fontWeight=FontWeight.Bold,fontSize=13.sp)
                    Text("Version $versionName • Android",color=sub,fontSize=10.sp)
                    Text(tr(language,"Nearby file sharing","အနီးအနားဖိုင်မျှဝေမှု","近くの端末とのファイル共有"),color=sub,fontSize=10.sp)
                }
            }
        }
    }

    if(showUpdateDialog && latestUpdate!=null) {
        val update=latestUpdate!!
        AlertDialog(
            onDismissRequest={showUpdateDialog=false},
            title={Text(tr(language,"New version available","Version အသစ် ရရှိပါပြီ","新しいバージョンがあります"),color=fg,fontWeight=FontWeight.Bold)},
            text={
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("Momo And Mimi Share " + update.version,color=fg,fontWeight=FontWeight.SemiBold)
                    Text(update.notes.ifBlank { tr(language,"Bug fixes and improvements.","အမှားပြင်ဆင်မှုများနှင့် တိုးတက်မှုများ။","不具合修正と改善。") },color=sub,fontSize=12.sp)
                    Text(tr(language,"Download the APK, then confirm installation in Android.","APK ကို Download လုပ်ပြီး Android မှာ Install လုပ်ရန် အတည်ပြုပါ။","APKをダウンロードし、Androidでインストールを確認してください。"),color=sub,fontSize=11.sp)
                }
            },
            confirmButton={Button(onClick={downloadReleaseApk(context,update);showUpdateDialog=false}){Text(tr(language,"Download update","Update Download","更新をダウンロード"))}},
            dismissButton={TextButton(onClick={showUpdateDialog=false}){Text(tr(language,"Later","နောက်မှ","後で"))}},
            containerColor=surface
        )
    }
    if(showPrivacy) {
        AlertDialog(
            onDismissRequest={ showPrivacy=false },
            title={ Text(tr(language,"Privacy Policy","ကိုယ်ရေးအချက်အလက် မူဝါဒ","プライバシーポリシー"),color=fg,fontWeight=FontWeight.Bold) },
            text={
                Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    Text(tr(language,
                        "Last updated: December 28, 2026\n\nMomo And Mimi Share is a file-sharing app. We aim to collect as little information as possible.\n\n1. Files and transfers\nFiles you choose are sent to the nearby device you connect to using Google Nearby Connections. The app does not upload your selected files to the Momo And Mimi website or our own server. Only choose files you intend to share and verify the receiving device before sending.\n\n2. Permissions\nBluetooth, nearby-device and Wi-Fi/network permissions are used to discover nearby phones, establish a connection and transfer files. Media/file access is used to show files you select and to save files you receive. You can manage app permissions in Android Settings.\n\n3. Advertising\nThis app may show ads through Unity LevelPlay and the Unity Ads network. Unity and its advertising partners may process device identifiers, app interactions or diagnostics as described in their privacy information and your device/ad settings.\n\n4. Data storage and security\nReceived files are saved on your device. Transfer records or app preferences may be stored locally by the app. Keep your device secure and do not accept transfers from devices you do not trust.\n\n5. Children\nThe app is a general-purpose utility and is not designed to collect personal information from children.\n\n6. Changes and contact\nThis policy may be updated as app features change. For questions, visit https://momoandmimi.rf.gd/contact/ . Official website: https://momoandmimi.rf.gd/ .",
                        "နောက်ဆုံးပြင်ဆင်သည့်နေ့: ၂၀၂၆ ဒီဇင်ဘာ ၂၈\n\nMomo And Mimi Share သည် ဖုန်းအချင်းချင်း ဖိုင်မျှဝေရန် App ဖြစ်သည်။ လိုအပ်သည့်အချက်အလက် အနည်းဆုံးသာ ကိုင်တွယ်ရန် ရည်ရွယ်ထားသည်။\n\n၁။ ဖိုင်များနှင့် ပေးပို့မှု\nသင်ရွေးချယ်ထားသော ဖိုင်များကို Google Nearby Connections ဖြင့် ချိတ်ဆက်ထားသည့် အနီးအနားဖုန်းသို့ ပေးပို့သည်။ ဖိုင်များကို Momo And Mimi ဝဘ်ဆိုဒ် သို့မဟုတ် ကျွန်ုပ်တို့၏ ကိုယ်ပိုင်ဆာဗာသို့ မတင်ပို့ပါ။ မပို့မီ လက်ခံမည့်ဖုန်းကို သေချာစစ်ဆေးပါ။\n\n၂။ ခွင့်ပြုချက်များ\nBluetooth၊ Nearby Devices နှင့် Wi-Fi/Network ခွင့်ပြုချက်များကို အနီးအနားဖုန်းရှာဖွေခြင်း၊ ချိတ်ဆက်ခြင်းနှင့် ဖိုင်ပို့ခြင်းအတွက် အသုံးပြုသည်။ Media/File ခွင့်ပြုချက်များကို ရွေးချယ်ထားသောဖိုင်များ ပြသရန်နှင့် လက်ခံရရှိသောဖိုင်များ သိမ်းဆည်းရန် အသုံးပြုသည်။ Android Settings မှ ခွင့်ပြုချက်များကို ပြင်ဆင်နိုင်သည်။\n\n၃။ ကြော်ငြာများ\nဤ App တွင် Unity LevelPlay နှင့် Unity Ads ကွန်ရက်မှ ကြော်ငြာများ ပါဝင်နိုင်သည်။ Unity နှင့် ကြော်ငြာမိတ်ဖက်များသည် ၎င်းတို့၏ ကိုယ်ရေးအချက်အလက်မူဝါဒနှင့် သင့်စက်၏ ကြော်ငြာဆက်တင်များအတိုင်း Device ID၊ App အသုံးပြုပုံ သို့မဟုတ် ရောဂါရှာဖွေရေးဒေတာများကို ကိုင်တွယ်နိုင်သည်။\n\n၄။ သိမ်းဆည်းမှုနှင့် လုံခြုံရေး\nလက်ခံရရှိသောဖိုင်များကို သင့်ဖုန်းတွင် သိမ်းဆည်းသည်။ လွှဲပြောင်းမှုမှတ်တမ်းနှင့် App ဆက်တင်အချို့ကို ဖုန်းအတွင်းတွင် သိမ်းဆည်းနိုင်သည်။ မယုံကြည်ရသောဖုန်းများမှ ဖိုင်လက်ခံခြင်းကို ရှောင်ကြဉ်ပါ။\n\n၅။ ကလေးသူငယ်များ\nဤ App သည် အထွေထွေ အသုံးဝင် App ဖြစ်ပြီး ကလေးသူငယ်များ၏ ကိုယ်ရေးအချက်အလက်ကို စုဆောင်းရန် ရည်ရွယ်ထားခြင်း မဟုတ်ပါ။\n\n၆။ မူဝါဒပြောင်းလဲမှုနှင့် ဆက်သွယ်ရန်\nApp လုပ်ဆောင်ချက်များ ပြောင်းလဲလာပါက ဤမူဝါဒကို ပြင်ဆင်နိုင်သည်။ မေးမြန်းလိုပါက https://momoandmimi.rf.gd/contact/ သို့ ဝင်ရောက်ပါ။ တရားဝင်ဝဘ်ဆိုဒ်: https://momoandmimi.rf.gd/ ။",
                        "最終更新日：2026年12月28日\n\nMomo And Mimi Share は近くの端末間でファイルを共有するアプリです。取り扱う情報を必要最小限にすることを目指しています。\n\n1. ファイルと転送\n選択したファイルは Google Nearby Connections を使用して接続先の近くの端末へ送信されます。選択したファイルを Momo And Mimi のウェブサイトや当社サーバーへアップロードしません。送信前に受信端末を確認してください。\n\n2. 権限\nBluetooth、付近のデバイス、Wi-Fi/ネットワーク権限は端末の検出、接続、転送に使用します。メディア/ファイルへのアクセスは選択したファイルの表示と受信ファイルの保存に使用します。権限は Android の設定で管理できます。\n\n3. 広告\nUnity LevelPlay と Unity Ads ネットワークを通じて広告が表示される場合があります。Unity および広告パートナーは、それぞれのプライバシー情報と端末の広告設定に従い、端末識別子、アプリ操作、診断情報などを処理する場合があります。\n\n4. 保存とセキュリティ\n受信したファイルは端末に保存されます。転送履歴やアプリ設定の一部は端末内に保存される場合があります。信頼できない端末からの転送を受け取らないでください。\n\n5. 子ども\n本アプリは一般向けユーティリティであり、子どもの個人情報を収集する目的では設計されていません。\n\n6. 変更とお問い合わせ\n機能の変更に応じて本ポリシーを更新する場合があります。お問い合わせ：https://momoandmimi.rf.gd/contact/ 。公式サイト：https://momoandmimi.rf.gd/ 。"
                    ),color=fg,fontSize=12.sp,lineHeight=18.sp)
                }
            },
            confirmButton={ TextButton(onClick={showPrivacy=false}) { Text(tr(language,"Close","ပိတ်မည်","閉じる")) } },
            containerColor=surface
        )
    }
}

@Composable
private fun FileThumbnail(file: ShareFile, dark: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bitmap by remember(file.uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file.uri) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 29) {
                    context.contentResolver.loadThumbnail(file.uri, Size(240, 240), null)
                } else if (file.mime?.startsWith("image/") == true) {
                    context.contentResolver.openInputStream(file.uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
                } else null
            }.getOrNull()
        }
    }
    Box(modifier.background(if(dark) raised else Color(0xFFEAE7FA),RoundedCornerShape(13.dp)),
        contentAlignment=Alignment.Center) {
        if (bitmap != null) {
            androidx.compose.foundation.Image(bitmap!!.asImageBitmap(),contentDescription=file.name,
                modifier=Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop)
            if (file.mime?.startsWith("video/")==true) {
                Box(Modifier.align(Alignment.BottomEnd).padding(4.dp).background(Color(0xAA000000),CircleShape).padding(horizontal=6.dp,vertical=2.dp)) {
                    Text("▶",color=Color.White,fontSize=9.sp)
                }
            }
        } else Text(fileGlyph(file.mime),fontSize=20.sp,color=if(dark) paper else ink)
    }
}

private fun loadInstalledApps(context: android.content.Context): List<InstalledApp> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val packages = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        .map { it.activityInfo.applicationInfo }
        .distinctBy { it.packageName }
        .filter { it.packageName != context.packageName }
    val dir = File(context.cacheDir, "app_exports").apply { mkdirs() }
    return packages.mapNotNull { info ->
        runCatching {
            val appName = context.packageManager.getApplicationLabel(info).toString()
            val iconBitmap = runCatching {
                val drawable = context.packageManager.getApplicationIcon(info)
                val width = drawable.intrinsicWidth.coerceAtLeast(1)
                val height = drawable.intrinsicHeight.coerceAtLeast(1)
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bitmap ->
                    val canvas = android.graphics.Canvas(bitmap)
                    drawable.setBounds(0, 0, canvas.width, canvas.height)
                    drawable.draw(canvas)
                }
            }.getOrNull()
            val safeLabel = appName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40).ifBlank { "App" }
            val safePackage = info.packageName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val sourceFiles = buildList {
                add(File(info.sourceDir))
                info.splitSourceDirs?.forEach { add(File(it)) }
            }.distinctBy { it.absolutePath }
            val parts = sourceFiles.mapIndexedNotNull { index, source ->
                runCatching {
                    if (!source.isFile || !source.canRead()) return@runCatching null
                    val partName = if (index == 0) "base" else "split_$index"
                    val destination = File(dir, "${safeLabel}_${safePackage}_${partName}.apk")
                    if (!destination.exists() || destination.length() != source.length() ||
                        destination.lastModified() < source.lastModified()) source.copyTo(destination, overwrite = true)
                    ShareFile(
                        FileProvider.getUriForFile(context, context.packageName + ".fileprovider", destination),
                        destination.name, destination.length(), "application/vnd.android.package-archive",
                        false, info.packageName
                    )
                }.getOrNull()
            }
            if (parts.isEmpty()) null else InstalledApp(appName, info.packageName, iconBitmap, parts)
        }.getOrNull()
    }.sortedBy { it.name.lowercase() }
}

private fun queryPhoneFiles(context: android.content.Context): List<ShareFile> {
    val results = mutableListOf<ShareFile>()
    val collection = MediaStore.Files.getContentUri("external")
    val projection = arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME, MediaStore.Files.FileColumns.SIZE, MediaStore.Files.FileColumns.MIME_TYPE)
    runCatching {
        context.contentResolver.query(collection, projection, null, null, MediaStore.Files.FileColumns.DATE_MODIFIED + " DESC")?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol) ?: "Unnamed file"
                val size = if (cursor.isNull(sizeCol)) null else cursor.getLong(sizeCol)
                val mime = if (cursor.isNull(mimeCol)) null else cursor.getString(mimeCol)
                results.add(ShareFile(ContentUris.withAppendedId(collection,id),name,size,mime,false))
            }
        }
    }
    return results.distinctBy { it.uri }
}

private fun mediaPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= 33) arrayOf(
    Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO
) else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

private fun uriMime(uri:Uri):String? = currentResolver?.getType(uri)
private var currentResolver:android.content.ContentResolver? = null
private fun fileMetadata(uri:Uri):Pair<String,Long?> {
    var name=uri.lastPathSegment?.substringAfterLast('/') ?: "Selected file"
    var size:Long?=null
    runCatching {
        currentResolver?.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE),null,null,null)?.use { cursor ->
            if(cursor.moveToFirst()) {
                val n=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val s=cursor.getColumnIndex(OpenableColumns.SIZE)
                if(n>=0) name=cursor.getString(n) ?: name
                if(s>=0 && !cursor.isNull(s)) size=cursor.getLong(s)
            }
        }
    }
    return name to size
}
private fun fileGlyph(mime:String?)=when {
    mime?.startsWith("image/")==true -> "▧"
    mime?.startsWith("video/")==true -> "▶"
    mime?.startsWith("audio/")==true -> "♫"
    mime=="application/pdf" -> "PDF"
    else -> "▤"
}
private fun formatSpeed(bytesPerSecond:Long):String = if(bytesPerSecond<=0L) "—" else sizeText(bytesPerSecond)+"/s"
private fun formatDuration(seconds:Long):String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds/60}m ${seconds%60}s"
    else -> "${seconds/3600}h ${(seconds%3600)/60}m"
}
private fun sizeText(bytes:Long?):String {
    if(bytes==null || bytes<0) return "Size unavailable"
    if(bytes<1024) return bytes.toString()+" B"
    if(bytes<1024*1024) return "%.1f KB".format(bytes/1024.0)
    if(bytes<1024L*1024L*1024L) return "%.1f MB".format(bytes/(1024.0*1024.0))
    return "%.2f GB".format(bytes/(1024.0*1024.0*1024.0))
}


private fun nearbyPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 33 -> arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.NEARBY_WIFI_DEVICES
    )
    Build.VERSION.SDK_INT >= 31 -> arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.ACCESS_FINE_LOCATION
    )
    else -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

@Composable
private fun NearbyPanel(
    nearby: NearbyManager, language:String, fg: Color, sub: Color, surface: Color,
    onAdvertise: () -> Unit, onDiscover: () -> Unit, onQuickConnect: () -> Unit,
    onShowQr: () -> Unit, onScanQr: () -> Unit
) {
    val request = nearby.pendingRequest.value
    Card(colors = CardDefaults.cardColors(containerColor = surface), shape = RoundedCornerShape(24.dp), elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(tr(language,"Connect two phones","ဖုန်းနှစ်လုံး ချိတ်ဆက်ရန်","2台の端末を接続"),
                color = fg, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(nearby.status.value, color = sub, fontSize = 12.sp)
            Button(onClick = onQuickConnect, modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = mint), shape = RoundedCornerShape(18.dp)) {
                Text(tr(language,"FIND NEARBY PHONES","အနီးအနားဖုန်းများ ရှာရန်","近くの端末を検索"),
                    color = ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            if (nearby.peers.isNotEmpty()) {
                Text(tr(language,"AVAILABLE DEVICES — tap to connect","တွေ့ရှိသောဖုန်းများ — နှိပ်၍ ချိတ်ဆက်ပါ","見つかった端末 — タップして接続"),
                    color = fg, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                nearby.peers.toList().forEach { peer ->
                    OutlinedButton(onClick = { nearby.connect(peer, Build.MODEL ?: "Momo Mimi Phone") },
                        modifier = Modifier.fillMaxWidth()) {
                        Text("▣  " + peer.name + "   •   CONNECT", color = fg, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                Text(tr(language,"Open this app on both phones and tap FIND NEARBY PHONES on both. Select the other phone when it appears.",
                    "ဖုန်းနှစ်လုံးစလုံးတွင် App ဖွင့်ပြီး FIND NEARBY PHONES ကိုနှိပ်ပါ။ တစ်ဖက်ဖုန်းပေါ်လာလျှင် ရွေးချယ်ပါ။",
                    "両方の端末でアプリを開き、近くの端末を検索を押してください。相手が表示されたら選択します。"),
                    color = sub, fontSize = 11.sp)
            }
            Button(onClick = onShowQr, modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = lilac), shape = RoundedCornerShape(18.dp)) {
                Text(tr(language,"RECEIVE  •  Show my QR","လက်ခံမည်  •  QR ပြရန်","受信 • QRを表示"),
                    color = ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Button(onClick = onScanQr, modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = mint), shape = RoundedCornerShape(18.dp)) {
                Text(tr(language,"SEND  •  Scan QR","ပို့မည်  •  QR ဖတ်ရန်","送信 • QRをスキャン"),
                    color = ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            if (nearby.connectedPeer.value != null) {
                Text(tr(language,"Connected. You can now choose files to send.","ချိတ်ဆက်ပြီးပါပြီ။ ယခု ပို့မည့်ဖိုင်များကို ရွေးနိုင်ပါပြီ။","接続しました。送信するファイルを選択できます。"),
                    color = mint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                OutlinedButton(onClick = { nearby.disconnect() }, modifier = Modifier.fillMaxWidth()) {
                    Text(tr(language,"Disconnect","ချိတ်ဆက်မှုဖြုတ်ရန်","切断"), color = fg)
                }
            }
        }
    }
    val qrValue = nearby.qrPayload.value
    if (qrValue != null) {
        val qrBitmap = remember(qrValue) {
            val matrix = QRCodeWriter().encode(qrValue, BarcodeFormat.QR_CODE, 720, 720)
            Bitmap.createBitmap(720, 720, Bitmap.Config.ARGB_8888).apply {
                for (x in 0 until 720) for (y in 0 until 720)
                    setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
            }
        }
        AlertDialog(
            onDismissRequest = { },
            title = { Text(tr(language,"Ready to receive","လက်ခံရန် အသင့်ဖြစ်ပါပြီ","受信準備完了")) },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    androidx.compose.foundation.Image(qrBitmap.asImageBitmap(),
                        contentDescription = "Momo Mimi pairing QR",
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f))
                    Text(tr(language,"Keep this QR open. On the other phone tap SEND → Scan QR.",
                        "ဒီ QR ကို မပိတ်ပါနှင့်။ တစ်ဖက်ဖုန်းတွင် ပို့မည် → QR ဖတ်ရန် ကိုနှိပ်ပါ။",
                        "このQRを開いたまま、相手の端末で送信 → QRスキャンを押してください。"),
                        fontSize = 12.sp, color = fg)
                    Text(nearby.status.value, fontSize = 11.sp, color = sub)
                }
            },
            confirmButton = {
                TextButton(onClick = { nearby.closeQr() }) { Text(tr(language,"Close","ပိတ်မည်","閉じる")) }
            }
        )
    }
    if (request != null) {
        AlertDialog(
            onDismissRequest = { nearby.rejectRequest() },
            title = { Text(tr(language,"Confirm connection","ချိတ်ဆက်မှု အတည်ပြုရန်","接続を確認")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(request.name + tr(language," wants to connect."," က ချိတ်ဆက်လိုပါသည်။"," から接続リクエストがあります。"))
                    Text(tr(language,"Check that this code matches on both phones:",
                        "ဖုန်းနှစ်လုံးလုံးတွင် ကုဒ်တူညီကြောင်း စစ်ဆေးပါ။",
                        "両方の端末で同じコードか確認してください:"), fontSize = 12.sp)
                    Text(request.digits, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
            },
            confirmButton = { TextButton(onClick = { nearby.acceptRequest() }) { Text(tr(language,"Accept","လက်ခံမည်","承認")) } },
            dismissButton = { TextButton(onClick = { nearby.rejectRequest() }) { Text(tr(language,"Decline","ငြင်းပယ်မည်","拒否")) } }
        )
    }
}

 
private class LevelPlayAdsController(private val activity: ComponentActivity) {
    var isInitialized by mutableStateOf(false)
        private set
    var status by mutableStateOf("Waiting for LevelPlay initialization")
        private set
    var diagnostic by mutableStateOf("Checking app key and ad unit configuration")
        private set
    private var interstitialAd: LevelPlayInterstitialAd? = null
    private var bannerAd: LevelPlayBannerAdView? = null
    private var initializationInProgress = false

    fun initialize() {
        if (isInitialized || initializationInProgress) return
        val appKey = BuildConfig.LEVELPLAY_APP_KEY
        val bannerId = BuildConfig.LEVELPLAY_BANNER_AD_UNIT_ID
        val interstitialId = BuildConfig.LEVELPLAY_INTERSTITIAL_AD_UNIT_ID
        if (appKey.isBlank()) {
            status = "LevelPlay App Key is missing"
            diagnostic = "The app key was not injected into this APK at build time."
            android.util.Log.e("MomoLevelPlay", diagnostic)
            return
        }
        if (bannerId.isBlank()) {
            status = "Banner Ad Unit ID is missing"
            diagnostic = "The app key exists, but the banner ID was not injected into this APK."
            android.util.Log.e("MomoLevelPlay", diagnostic)
        } else diagnostic = "App key and banner ID are present in this APK."
        initializationInProgress = true
        status = "Initializing LevelPlay SDK…"
        android.util.Log.i("MomoLevelPlay", "Initializing. App key present=" + appKey.isNotBlank() + ", banner ID present=" + bannerId.isNotBlank() + ", interstitial ID present=" + interstitialId.isNotBlank())
        val request = LevelPlayInitRequest.Builder(appKey).build()
        LevelPlay.init(activity, request, object : LevelPlayInitListener {
            override fun onInitSuccess(configuration: LevelPlayConfiguration) {
                initializationInProgress = false
                isInitialized = true
                status = "LevelPlay SDK initialized"
                diagnostic = if (bannerId.isBlank()) "Banner cannot load because its Ad Unit ID is missing." else "SDK initialized. Requesting banner ad."
                android.util.Log.i("MomoLevelPlay", status)
                val unitId = BuildConfig.LEVELPLAY_INTERSTITIAL_AD_UNIT_ID
                if (unitId.isNotBlank()) {
                    interstitialAd = LevelPlayInterstitialAd(unitId).also { ad ->
                        ad.setListener(object : LevelPlayInterstitialAdListener {
                            override fun onAdLoaded(adInfo: LevelPlayAdInfo) {}
                            override fun onAdLoadFailed(error: LevelPlayAdError) {}
                            override fun onAdDisplayed(adInfo: LevelPlayAdInfo) {}
                            override fun onAdDisplayFailed(error: LevelPlayAdError, adInfo: LevelPlayAdInfo) {
                                interstitialAd?.loadAd()
                            }
                            override fun onAdClicked(adInfo: LevelPlayAdInfo) {}
                            override fun onAdClosed(adInfo: LevelPlayAdInfo) {
                                interstitialAd?.loadAd()
                            }
                            override fun onAdInfoChanged(adInfo: LevelPlayAdInfo) {}
                        })
                        ad.loadAd()
                    }
                }
            }

            override fun onInitFailed(error: LevelPlayInitError) {
                initializationInProgress = false
                isInitialized = false
                status = "LevelPlay initialization failed"
                diagnostic = error.toString()
                android.util.Log.e("MomoLevelPlay", status + ": " + error)
            }
        })
    }

    fun showInterstitial() {
        val ad = interstitialAd ?: return
        if (ad.isAdReady() && !activity.isFinishing) ad.showAd(activity)
    }

    fun createBanner(context: android.content.Context): LevelPlayBannerAdView? {
        val unitId = BuildConfig.LEVELPLAY_BANNER_AD_UNIT_ID
        if (!isInitialized) {
            status = "LevelPlay is not initialized"
            return null
        }
        if (unitId.isBlank()) {
            status = "Banner Ad Unit ID is missing"
            diagnostic = "UNITY_LEVELPLAY_BANNER_AD_UNIT_ID was not included in this APK."
            return null
        }
        val config = LevelPlayBannerAdView.Config.Builder()
            .setAdSize(LevelPlayAdSize.BANNER)
            .build()
        return LevelPlayBannerAdView(context, unitId, config).also { banner ->
            banner.setBannerListener(object : LevelPlayBannerAdViewListener {
                override fun onAdLoaded(adInfo: LevelPlayAdInfo) {
                    status = "Banner ad loaded"
                    diagnostic = "LevelPlay returned a banner successfully."
                    android.util.Log.i("MomoLevelPlay", status)
                }
                override fun onAdLoadFailed(error: LevelPlayAdError) {
                    status = "Banner ad failed to load"
                    diagnostic = error.toString()
                    android.util.Log.e("MomoLevelPlay", status + ": " + error)
                }
                override fun onAdDisplayed(adInfo: LevelPlayAdInfo) {
                    status = "Banner ad is displayed"
                    diagnostic = "The banner has been rendered by the ad view."
                    android.util.Log.i("MomoLevelPlay", status)
                }
                override fun onAdDisplayFailed(adInfo: LevelPlayAdInfo, error: LevelPlayAdError) {
                    status = "Banner display failed"
                    diagnostic = error.toString()
                    android.util.Log.e("MomoLevelPlay", status + ": " + error)
                }
                override fun onAdClicked(adInfo: LevelPlayAdInfo) {}
                override fun onAdExpanded(adInfo: LevelPlayAdInfo) {}
                override fun onAdCollapsed(adInfo: LevelPlayAdInfo) {}
                override fun onAdLeftApplication(adInfo: LevelPlayAdInfo) {}
            })
            banner.loadAd()
            bannerAd = banner
        }
    }

    fun destroyBanner(banner: LevelPlayBannerAdView) {
        banner.destroy()
        if (bannerAd === banner) bannerAd = null
    }

    fun destroy() {
        bannerAd?.destroy()
        bannerAd = null
        interstitialAd = null
    }
}

@Composable
private fun LevelPlayBanner(ads: LevelPlayAdsController) {
    val context = LocalContext.current
    if (!ads.isInitialized || BuildConfig.LEVELPLAY_BANNER_AD_UNIT_ID.isBlank()) return
    val banner = remember(ads) { ads.createBanner(context) } ?: return
    DisposableEffect(banner) {
        onDispose { ads.destroyBanner(banner) }
    }
    AndroidView(
        factory = { banner },
        modifier = Modifier.fillMaxWidth().wrapContentHeight()
    )
}
