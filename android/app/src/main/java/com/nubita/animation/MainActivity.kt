package com.nubita.animation

import android.content.ContentResolver
import android.net.Uri
import android.content.Context
import android.app.DownloadManager
import android.os.Environment
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); setContent { NubitaScreen(contentResolver) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NubitaScreen(resolver: ContentResolver) {
    val context = LocalContext.current
    var server by remember { mutableStateOf("http://192.168.1.100:8000") }
    var prompt by remember { mutableStateOf("The character slowly turns their head and raises one arm naturally.") }
    var duration by remember { mutableStateOf("3") }
    var format by remember { mutableStateOf("Horizontal") }
    var quality by remember { mutableStateOf("Ligera") }
    var steps by remember { mutableFloatStateOf(25f) }
    var seed by remember { mutableStateOf("42") }
    var start by remember { mutableStateOf<Uri?>(null) }
    var end by remember { mutableStateOf<Uri?>(null) }
    var status by remember { mutableStateOf("Conecta Nubita a un servidor GPU para generar videos.") }
    var busy by remember { mutableStateOf(false) }
    val pickerStart = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { start = it }
    val pickerEnd = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { end = it }
    val client = remember { OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }

    MaterialTheme(colorScheme = darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF9B8CFF))) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("NUBITA", style = MaterialTheme.typography.headlineLarge)
            Text("ANIMATION AI · PROTOTIPO 0.1", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(server, { server = it }, label = { Text("Servidor GPU (URL)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { pickerStart.launch("image/*") }, modifier = Modifier.weight(1f)) { Text(if (start == null) "Imagen inicial" else "Cambiar inicio") }
                OutlinedButton(onClick = { pickerEnd.launch("image/*") }, modifier = Modifier.weight(1f)) { Text(if (end == null) "Imagen final" else "Cambiar final") }
            }
            Text("La IA intentará conservar el diseño del personaje entre ambos fotogramas.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(prompt, { prompt = it }, label = { Text("Movimiento") }, modifier = Modifier.fillMaxWidth(), minLines = 3)
            Text("Duración")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) { listOf("2", "3", "5").forEachIndexed { i, v -> SegmentedButton(selected = duration == v, onClick = { duration = v }, shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text("${v}s") } } }
            Text("Formato")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) { listOf("Horizontal", "Vertical", "Cuadrado").forEachIndexed { i, v -> SegmentedButton(selected = format == v, onClick = { format = v }, shape = SegmentedButtonDefaults.itemShape(i, 3)) { Text(v) } } }
            Text("Calidad")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) { listOf("Ligera", "Media").forEachIndexed { i, v -> SegmentedButton(selected = quality == v, onClick = { quality = v }, shape = SegmentedButtonDefaults.itemShape(i, 2)) { Text(v) } } }
            Text("Pasos de inferencia: ${steps.toInt()}")
            Slider(value = steps, onValueChange = { steps = it }, valueRange = 20f..50f, steps = 5)
            OutlinedTextField(seed, { seed = it.filter(Char::isDigit).take(10) }, label = { Text("Semilla") }, singleLine = true)
            Button(onClick = {
                if (start == null || end == null) { status = "Selecciona las dos imágenes."; return@Button }
                if (!server.startsWith("http://") && !server.startsWith("https://")) { status = "Introduce una URL válida del servidor."; return@Button }
                busy = true; status = "Enviando imágenes al motor Nubita…"
                Thread {
                    try {
                        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                            .addFormDataPart("start_image", "inicio.jpg", resolver.openInputStream(start!! )!!.use { it.readBytes() }.toRequestBody("image/*".toMediaType()))
                            .addFormDataPart("end_image", "final.jpg", resolver.openInputStream(end!! )!!.use { it.readBytes() }.toRequestBody("image/*".toMediaType()))
                            .addFormDataPart("prompt", prompt).addFormDataPart("duration", duration)
                            .addFormDataPart("format", format).addFormDataPart("quality", quality)
                            .addFormDataPart("steps", steps.toInt().toString()).addFormDataPart("seed", seed.ifBlank { "42" }).build()
                        val request = Request.Builder().url(server.trimEnd('/') + "/generate").post(body).build()
                        client.newCall(request).execute().use { response ->
                            val result = response.body?.string().orEmpty()
                            if (!response.isSuccessful) throw IOException("Servidor ${response.code}: $result")
                            val json = JSONObject(result); val id = json.getString("job_id")
                            Handler(Looper.getMainLooper()).post { status = "Trabajo $id en cola. La IA está preparando la animación…" }
                            var finished = false
                            while (!finished) {
                                Thread.sleep(8000)
                                val check = Request.Builder().url(server.trimEnd('/') + "/jobs/$id").get().build()
                                client.newCall(check).execute().use { poll ->
                                    val data = JSONObject(poll.body?.string().orEmpty())
                                    when (data.optString("status")) {
                                        "completed" -> {
                                            val videoUrl = server.trimEnd('/') + data.getString("video")
                                            val request = DownloadManager.Request(Uri.parse(videoUrl)).setTitle("Nubita_$id.mp4").setDescription("Animación generada por Nubita").setMimeType("video/mp4").setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED).setDestinationInExternalPublicDir(Environment.DIRECTORY_MOVIES, "Nubita_$id.mp4")
                                            (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
                                            Handler(Looper.getMainLooper()).post { status = "¡Animación lista! Descargando MP4 en la carpeta Películas." }
                                            finished = true
                                        }
                                        "failed" -> { Handler(Looper.getMainLooper()).post { status = "Falló la generación: ${data.optString("error")}" }; finished = true }
                                        else -> Handler(Looper.getMainLooper()).post { status = "Nubita está generando… Estado: ${data.optString("status")}" }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) { Handler(Looper.getMainLooper()).post { status = "No se pudo conectar: ${e.message}" } }
                    finally { Handler(Looper.getMainLooper()).post { busy = false } }
                }.start()
            }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Enviando…" else "GENERAR ANIMACIÓN") }
            Text(status, style = MaterialTheme.typography.bodyMedium)
            Text("El procesamiento requiere una GPU con memoria suficiente. El teléfono controla el motor; no ejecuta el modelo localmente.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
