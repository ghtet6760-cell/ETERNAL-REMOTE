package com.eternal.remote.controller

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Black = Color(0xFF080808)
private val Panel = Color(0xFF171512)
private val Gold = Color(0xFFD6B15E)
private val Muted = Color(0xFFAAA18E)
private val White = Color(0xFFF7F1E5)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { AsYouWishApp() }
    }
}

@Composable
fun AsYouWishApp() {
    var page by remember { mutableStateOf("Home") }
    var connected by remember { mutableStateOf(false) }
    var accepted by remember { mutableStateOf(false) }

    BackHandler(page != "Home") { page = "Home" }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Gold,
            background = Black,
            surface = Panel,
            onPrimary = Black,
            onBackground = White,
            onSurface = White
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Black
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 24.dp)
            ) {
                Text(
                    "AS YOU WISH",
                    color = Gold,
                    fontSize = 25.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp
                )
                Text(
                    "controller",
                    color = Muted,
                    fontSize = 10.sp,
                    letterSpacing = 3.sp
                )
                Spacer(Modifier.height(24.dp))

                if (page == "Home") {
                    Text(
                        "Your Private Connection",
                        color = White,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Secure • Private • Connected",
                        color = Muted,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(22.dp))

                    GoldPanel {
                        Text("CONNECTION STATUS", color = Muted, fontSize = 11.sp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (connected) "Connected" else "Not Connected",
                            color = Gold,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Pair your two devices to begin.",
                            color = Muted,
                            fontSize = 12.sp
                        )
                        Spacer(Modifier.height(14.dp))
                        GoldButton(
                            text = if (connected) "Disconnect" else "Pair Device",
                            onClick = { connected = !connected }
                        )
                    }

                    Spacer(Modifier.height(18.dp))
                    Text("FEATURES", color = Gold, fontSize = 12.sp,
                        letterSpacing = 2.sp)
                    Spacer(Modifier.height(12.dp))

                    val features = listOf(
                        "Login & Security",
                        "Travel Companion",
                        "Two-Way Voice Call",
                        "Live Camera & Video Call"
                    )
                    features.forEach { feature ->
                        FeatureCard(feature) { page = feature }
                        Spacer(Modifier.height(10.dp))
                    }

                    Spacer(Modifier.height(16.dp))
                    Text(
                        "Gold Black Luxury Edition",
                        color = Muted,
                        fontSize = 11.sp,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                } else {
                    Text(
                        page,
                        color = Gold,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(16.dp))
                    GoldPanel {
                        when (page) {
                            "Login & Security" -> {
                                Text("Device Security", color = White,
                                    fontSize = 18.sp)
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "Secure account and device pairing will be configured here.",
                                    color = Muted
                                )
                                Spacer(Modifier.height(14.dp))
                                OutlinedTextField(
                                    value = "",
                                    onValueChange = {},
                                    readOnly = true,
                                    label = { Text("Account setup — coming next") },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            "Travel Companion" -> {
                                Text("Live GPS Companion", color = White,
                                    fontSize = 18.sp)
                                Spacer(Modifier.height(10.dp))
                                Box(
                                    Modifier.fillMaxWidth().height(220.dp)
                                        .background(Color(0xFF24231F),
                                            RoundedCornerShape(14.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "MAP VIEW\nGPS integration pending",
                                        color = Gold,
                                        textAlign = TextAlign.Center
                                    )
                                }
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "Location sharing requires device permission and receiver approval.",
                                    color = Muted
                                )
                            }
                            "Two-Way Voice Call" -> {
                                Text("Private Voice Call", color = White,
                                    fontSize = 18.sp)
                                Spacer(Modifier.height(12.dp))
                                Text("Microphone • Speaker • Call status",
                                    color = Muted)
                                Spacer(Modifier.height(12.dp))
                                Text("Call connection will be enabled with WebRTC.",
                                    color = Muted)
                            }
                            "Live Camera & Video Call" -> {
                                Text("Live Camera", color = White,
                                    fontSize = 18.sp)
                                Spacer(Modifier.height(12.dp))
                                Text("Camera preview and video connection require receiver permission.",
                                    color = Muted)
                                Spacer(Modifier.height(12.dp))
                                Text("WebRTC video integration pending.",
                                    color = Muted)
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    GoldButton("Back to Home") { page = "Home" }
                }
            }
        }
    }
}

@Composable
fun GoldPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .border(1.dp, Gold.copy(alpha = 0.55f),
                RoundedCornerShape(18.dp))
            .background(Panel, RoundedCornerShape(18.dp))
            .padding(18.dp),
        content = content
    )
}

@Composable
fun FeatureCard(title: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .border(1.dp, Gold.copy(alpha = 0.35f),
                RoundedCornerShape(14.dp))
            .background(Panel, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, color = White, fontSize = 15.sp,
            fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        Text("›", color = Gold, fontSize = 25.sp)
    }
}

@Composable
fun GoldButton(text: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(52.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Gold,
            contentColor = Black
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Text(text, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
    }
}
