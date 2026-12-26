package com.momoandmimi.share

import android.net.Uri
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MomoMimiShareApp() }
    }
}

@Composable
private fun MomoMimiShareApp() {
    val selectedFiles = remember { mutableStateListOf<String>() }
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        selectedFiles.clear()
        selectedFiles.addAll(uris.map { it.lastPathSegment?.substringAfterLast('/') ?: "Selected file" })
    }
    ShareHome(
        selectedFiles = selectedFiles,
        onChooseFiles = { picker.launch(arrayOf("*/*")) },
        onClearFiles = { selectedFiles.clear() }
    )
}

private val Ink = Color(0xFF101426)
private val Panel = Color(0xFF1B2340)
private val Lavender = Color(0xFF9B8CFF)
private val Mint = Color(0xFF6FE0C1)
private val SoftWhite = Color(0xFFF4F3FF)

@Composable
private fun ShareHome(
    selectedFiles: List<String>,
    onChooseFiles: () -> Unit,
    onClearFiles: () -> Unit
) {
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFF20294A), Ink, Color(0xFF11182B))))
                    .padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                item {
                    Spacer(Modifier.height(24.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .background(Brush.linearGradient(listOf(Lavender, Mint)), CircleShape)
                                .padding(horizontal = 15.dp, vertical = 12.dp)
                        ) { Text("M&M", color = Ink, fontWeight = FontWeight.Black) }
                        Column(Modifier.padding(start = 12.dp)) {
                            Text("Momo And Mimi", color = SoftWhite, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                            Text("SHARE • SIMPLE • PRIVATE", color = Mint, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                        }
                    }
                }
                item {
                    Card(shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = Panel), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(22.dp)) {
                            Text("Share without limits", color = SoftWhite, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
                            Text("A simple place to start sending photos, videos and documents between nearby devices.", color = Color(0xFFB8C0D9), fontSize = 14.sp, lineHeight = 21.sp)
                            Spacer(Modifier.height(18.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FeaturePill("OFFLINE READY")
                                FeaturePill("MULTI-FILE")
                            }
                        }
                    }
                }
                item {
                    Text("GET STARTED", color = Mint, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Panel), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp)) {
                            Text("Choose files to share", color = SoftWhite, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text("Select multiple files in one go.", color = Color(0xFFB8C0D9), fontSize = 13.sp)
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = onChooseFiles, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Lavender), shape = RoundedCornerShape(16.dp)) {
                                Text("＋  Select files", color = Ink, fontWeight = FontWeight.Bold)
                            }
                            if (selectedFiles.isNotEmpty()) {
                                Spacer(Modifier.height(12.dp))
                                Text("${selectedFiles.size} file(s) selected", color = Mint, fontWeight = FontWeight.SemiBold)
                                selectedFiles.take(5).forEach { name -> Text("•  $name", color = SoftWhite, fontSize = 12.sp) }
                                if (selectedFiles.size > 5) Text("and ${selectedFiles.size - 5} more…", color = Color.LightGray, fontSize = 12.sp)
                                OutlinedButton(onClick = onClearFiles) { Text("Clear selection", color = SoftWhite) }
                            }
                        }
                    }
                }
                item {
                    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = Panel.copy(alpha = 0.88f)), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(18.dp)) {
                            Text("Coming next", color = SoftWhite, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(10.dp))
                            Text("• Nearby device discovery", color = Color(0xFFB8C0D9), fontSize = 13.sp)
                            Text("• QR code pairing", color = Color(0xFFB8C0D9), fontSize = 13.sp)
                            Text("• Fast peer-to-peer transfer", color = Color(0xFFB8C0D9), fontSize = 13.sp)
                            Text("• Transfer progress and history", color = Color(0xFFB8C0D9), fontSize = 13.sp)
                        }
                    }
                    Spacer(Modifier.height(28.dp))
                }
            }
        }
    }
}

@Composable
private fun FeaturePill(label: String) {
    Box(Modifier.background(Color(0xFF303A5C), RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 7.dp)) {
        Text(label, color = Mint, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
    }
}
