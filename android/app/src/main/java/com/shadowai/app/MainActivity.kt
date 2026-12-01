package com.shadowai.app

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

private val Bg = Color(0xFF090B10)
private val Panel = Color(0xFF141923)
private val Accent = Color(0xFFB83245)
private val TextMain = Color(0xFFE9EDF4)
private val Muted = Color(0xFF98A2B3)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ShadowApp(this) }
    }
}

data class ChatMessage(val role: String, val text: String, val sources: String = "")

class ShadowPrefs(context: Context) {
    private val p = context.getSharedPreferences("shadow_settings", Context.MODE_PRIVATE)
    fun baseUrl() = p.getString("base_url", "https://YOUR-SHADOW-BACKEND.onrender.com") ?: ""
    fun token() = p.getString("app_token", "") ?: ""
    fun userId(): String {
        val old = p.getString("user_id", null)
        if (old != null) return old
        val id = UUID.randomUUID().toString()
        p.edit().putString("user_id", id).apply()
        return id
    }
    fun save(url: String, token: String) { p.edit().putString("base_url", url.trim().trimEnd('/')).putString("app_token", token.trim()).apply() }
}

private suspend fun apiCall(base: String, token: String, path: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
    val clean = base.trim().trimEnd('/')
    if (!clean.startsWith("https://") && !clean.startsWith("http://10.0.2.2")) throw Exception("Settings-এ সঠিক HTTPS backend URL দাও।")
    val conn = (URL(clean + path).openConnection() as HttpURLConnection)
    conn.requestMethod = if (body == null) "GET" else "POST"
    conn.connectTimeout = 20000
    conn.readTimeout = 100000
    conn.setRequestProperty("Accept", "application/json")
    if (token.isNotBlank()) conn.setRequestProperty("X-App-Token", token)
    if (body != null) {
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
    }
    val code = conn.responseCode
    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
    val raw = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
    conn.disconnect()
    val json = JSONObject(raw)
    if (code !in 200..299) throw Exception(json.optString("detail", "Server error ($code)"))
    json
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShadowApp(context: Context) {
    val prefs = remember { ShadowPrefs(context) }
    var baseUrl by remember { mutableStateOf(prefs.baseUrl()) }
    var token by remember { mutableStateOf(prefs.token()) }
    var draft by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val messages = remember { mutableStateListOf<ChatMessage>() }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val userId = remember { prefs.userId() }

    LaunchedEffect(Unit) {
        if (baseUrl.contains("YOUR-SHADOW-BACKEND")) showSettings = true
        else try {
            val h = apiCall(baseUrl, token, "/history?user_id=$userId")
            val arr = h.optJSONArray("messages") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                messages.add(ChatMessage(item.optString("role"), item.optString("content")))
            }
        } catch (_: Exception) { }
    }

    fun sendMessage() {
        val text = draft.trim()
        if (text.isEmpty() || loading) return
        if (baseUrl.contains("YOUR-SHADOW-BACKEND")) { showSettings = true; error = "আগে backend URL সেট করো।"; return }
        draft = ""; error = ""; messages.add(ChatMessage("user", text)); loading = true
        scope.launch {
            try {
                val body = JSONObject().put("user_id", userId).put("message", text)
                val result = apiCall(baseUrl, token, "/chat", body)
                val src = result.optJSONArray("sources") ?: JSONArray()
                val sourceText = if (src.length() == 0) "" else buildString {
                    append("\n\n📚 References: ")
                    for (i in 0 until src.length()) {
                        val s = src.getJSONObject(i)
                        if (i > 0) append(" • ")
                        append(s.optString("title").substringBeforeLast(".pdf"))
                        append(" (p.").append(s.optInt("page")).append(")")
                    }
                }
                messages.add(ChatMessage("model", result.optString("answer") + sourceText))
            } catch (e: Exception) { error = e.message ?: "Connection failed"; messages.add(ChatMessage("model", "দুঃখিত, সার্ভারে সংযোগ করা যাচ্ছে না। Settings এবং backend status পরীক্ষা করো।")) }
            finally { loading = false }
        }
    }

    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Bg, surface = Panel, onSurface = TextMain)) {
        Scaffold(containerColor = Bg, topBar = {
            TopAppBar(
                title = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(38.dp).background(Accent, CircleShape), contentAlignment = Alignment.Center) { Text("S", color = Color.White, fontWeight = FontWeight.Black, fontSize = 22.sp) }
                    Column { Text("SHADOW AI", fontWeight = FontWeight.Bold, color = TextMain, letterSpacing = 1.5.sp); Text("Your friend • Mentor • Growth partner", color = Muted, fontSize = 10.sp) }
                } },
                actions = { IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, "Settings", tint = TextMain) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Bg)
            )
        }, bottomBar = {
            Row(Modifier.fillMaxWidth().background(Panel).padding(10.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicTextField(value = draft, onValueChange = { draft = it }, modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp).background(Color(0xFF202735), RoundedCornerShape(22.dp)).padding(horizontal = 16.dp, vertical = 14.dp), textStyle = androidx.compose.ui.text.TextStyle(color = TextMain, fontSize = 15.sp), cursorBrush = androidx.compose.ui.graphics.SolidColor(Accent), decorationBox = { inner -> Box { if (draft.isEmpty()) Text("Shadow-কে কিছু বলো...", color = Muted); inner() } }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, keyboardType = KeyboardType.Text), keyboardActions = KeyboardActions(onSend = { sendMessage() }))
                IconButton(onClick = { sendMessage() }, enabled = !loading && draft.isNotBlank(), modifier = Modifier.size(48.dp).background(Accent, CircleShape)) { Icon(Icons.Default.Send, "Send", tint = Color.White) }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if (messages.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(28.dp)) {
                            Box(Modifier.size(92.dp).background(Color(0xFF28151C), CircleShape), contentAlignment = Alignment.Center) { Text("S", color = Color(0xFFFF6478), fontSize = 54.sp, fontWeight = FontWeight.Black) }
                            Spacer(Modifier.height(18.dp)); Text("আমি Shadow.", color = TextMain, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp)); Text("বল, কী চলছে তোমার মাথায়? আমি শুনছি।", color = Muted, fontSize = 14.sp)
                            Spacer(Modifier.height(20.dp)); Text("তোমার গল্প, সিদ্ধান্ত, পড়াশোনা, কাজ আর growth — আমরা একসঙ্গে গুছিয়ে নেব।", color = Muted, fontSize = 13.sp)
                        }
                    }
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), state = listState, contentPadding = PaddingValues(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(messages) { m -> MessageBubble(m) }
                        if (loading) item { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { CircularProgressIndicator(Modifier.size(17.dp), color = Accent, strokeWidth = 2.dp); Text("Shadow ভাবছে...", color = Muted, fontSize = 12.sp) } }
                    }
                    LaunchedEffect(messages.size, loading) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1) }
                }
                if (error.isNotBlank()) Text(error, color = Color(0xFFFF8A8A), fontSize = 11.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                Text("SHADOW AI • Gemini-powered • Personal knowledge base", color = Color(0xFF687386), fontSize = 9.sp, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp))
            }
        }
    }

    if (showSettings) {
        AlertDialog(onDismissRequest = { showSettings = false }, containerColor = Panel,
            title = { Text("SHADOW Settings", color = TextMain) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Backend URL", color = Muted, fontSize = 12.sp)
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, singleLine = true, placeholder = { Text("https://your-service.onrender.com") })
                Text("App access token", color = Muted, fontSize = 12.sp)
                OutlinedTextField(value = token, onValueChange = { token = it }, singleLine = true, placeholder = { Text("Same secret configured on backend") })
                Text("Gemini API key এখানে দেবে না। এটি backend-এর environment variable-এ থাকবে।", color = Muted, fontSize = 11.sp)
            } },
            confirmButton = { TextButton(onClick = { prefs.save(baseUrl, token); baseUrl = baseUrl.trim().trimEnd('/'); showSettings = false; error = "Settings saved. এখন একটি message পাঠাও।" }) { Text("Save", color = Color(0xFFFF8292)) } },
            dismissButton = { TextButton(onClick = { showSettings = false }) { Text("Cancel", color = Muted) } }
        )
    }
}

@Composable
fun MessageBubble(message: ChatMessage) {
    val isUser = message.role == "user"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start) {
        Column(Modifier.widthIn(max = 330.dp).background(if (isUser) Color(0xFF44202A) else Panel, RoundedCornerShape(18.dp)).padding(13.dp)) {
            Text(if (isUser) "YOU" else "SHADOW", color = if (isUser) Color(0xFFFFA0AC) else Color(0xFFDA6979), fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Spacer(Modifier.height(5.dp)); Text(message.text, color = TextMain, fontSize = 14.sp, lineHeight = 21.sp)
        }
    }
}
