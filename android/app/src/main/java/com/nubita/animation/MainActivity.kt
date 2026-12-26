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
    var mode by remember { mutableStateOf("two_images") }
    var style by remember { mutableStateOf("3D") }

    var status by remember { mutableStateOf("Conecta Nubita a un servidor GPU para generar videos.") }
    var busy by remember { mutableStateOf(false) }
    val pickerStart = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { start = it }
    val pickerEnd = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { end = it }
    val client = remember { OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }

    MaterialTheme(colorScheme = darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFF9B8CFF))) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("NUBITA", style = MaterialTheme.typography.headlineLarge)
            Text("ANIMATION AI · PROTOTIPO 0.1", style = MaterialTheme.typography.labelLarge)
            Text("MODO DE GENERACIÓN")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("text", "image", "two_images").forEachIndexed { i, v ->
                    val label = listOf("Texto", "1 imagen", "2 imágenes")[i]
                    SegmentedButton(
                        selected = mode == v,
                        onClick = { mode = v },
                        shape = SegmentedButtonDefaults.itemShape(i, 3)
                    ) { Text(label) }
                }
            }
            Text("ESTILO VISUAL")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("2D", "3D").forEachIndexed { i, v ->
                    SegmentedButton(
                        selected = style == v,
                        onClick = { style = v },
                        shape = SegmentedButtonDefaults.itemShape(i, 2)
                    ) { Text(v) }
                }
            }

            OutlinedTextField(server, { server = it }, label = { Text("Servidor GPU (URL)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            if (mode == "image") {
                OutlinedButton(
                    onClick = { pickerStart.launch("image/*") },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (start == null) "Seleccionar imagen" else "Cambiar imagen")
                }
            }
            if (mode == "two_images") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { pickerStart.launch("image/*") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (start == null) "Imagen inicial" else "Cambiar inicio")
                    }
                    OutlinedButton(
                        onClick = { pickerEnd.launch("image/*") },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (end == null) "Imagen final" else "Cambiar final")
                    }
                }
                Text(
                    "La IA intentará conservar el diseño del personaje entre ambos fotogramas.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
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
                if (mode != "text" && start == null) {
                    status = "Selecciona una imagen inicial."
                    return@Button
                }
                if (mode == "two_images" && end == null) {
                    status = "Selecciona también la imagen final."
                    return@Button
                }
                if (!server.startsWith("http://") && !server.startsWith("https://")) {
                    status = "Introduce una URL válida del servidor."
                    return@Button
                }

                val requestMode = mode
                val requestStyle = style
                val selectedStart = start
                val selectedEnd = end
                val requestPrompt = prompt
                val requestDuration = duration
                val requestFormat = format
                val requestQuality = quality
                val requestSteps = steps.toInt().toString()
                val requestSeed = seed.ifBlank { "42" }
                val requestServer = server.trimEnd('/')

                busy = true
                status = "Enviando solicitud al motor Nubita…"

                Thread {
                    try {
                        val multipart = MultipartBody.Builder()
                            .setType(MultipartBody.FORM)
                            .addFormDataPart("mode", requestMode)
                            .addFormDataPart("style", requestStyle)

                        if (requestMode == "image" || requestMode == "two_images") {
                            val imageBytes = resolver.openInputStream(selectedStart!!)!!.use { it.readBytes() }
                            multipart.addFormDataPart(
                                "start_image",
                                "inicio.jpg",
                                imageBytes.toRequestBody("image/*".toMediaType())
                            )
                        }

                        if (requestMode == "two_images") {
                            val imageBytes = resolver.openInputStream(selectedEnd!!)!!.use { it.readBytes() }
                            multipart.addFormDataPart(
                                "end_image",
                                "final.jpg",
                                imageBytes.toRequestBody("image/*".toMediaType())
                            )
                        }

                        val body = multipart
                            .addFormDataPart("prompt", requestPrompt)
                            .addFormDataPart("duration", requestDuration)
                            .addFormDataPart("format", requestFormat)
                            .addFormDataPart("quality", requestQuality)
                            .addFormDataPart("steps", requestSteps)
                            .addFormDataPart("seed", requestSeed)
                            .build()

                        val request = Request.Builder()
                            .url(requestServer + "/generate")
                            .post(body)
                            .build()

                        client.newCall(request).execute().use { response ->
                            val result = response.body?.string().orEmpty()
                            if (!response.isSuccessful) {
                                throw IOException("Servidor ${response.code}: $result")
                            }

                            val json = JSONObject(result)
                            val id = json.getString("job_id")

                            Handler(Looper.getMainLooper()).post {
                                status = "Trabajo $id en cola. Nubita está preparando la animación…"
                            }

                            var finished = false
                            while (!finished) {
                                Thread.sleep(8000)

                                val check = Request.Builder()
                                    .url(requestServer + "/jobs/$id")
                                    .get()
                                    .build()

                                client.newCall(check).execute().use { poll ->
                                    val data = JSONObject(poll.body?.string().orEmpty())

                                    when (data.optString("status")) {
                                        "completed" -> {
                                            val videoUrl = requestServer + data.getString("video")
                                            val download = DownloadManager.Request(Uri.parse(videoUrl))
                                                .setTitle("Nubita_$id.mp4")
                                                .setDescription("Animación generada por Nubita")
                                                .setMimeType("video/mp4")
                                                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                                                .setDestinationInExternalPublicDir(
                                                    Environment.DIRECTORY_MOVIES,
                                                    "Nubita_$id.mp4"
                                                )

                                            (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager)
                                                .enqueue(download)

                                            Handler(Looper.getMainLooper()).post {
                                                status = "¡Animación lista! Descargando MP4 en la carpeta Películas."
                                            }
                                            finished = true
                                        }
                                        "failed" -> {
                                            Handler(Looper.getMainLooper()).post {
                                                status = "Falló la generación: ${data.optString("error")}"
                                            }
                                            finished = true
                                        }
                                        else -> {
                                            Handler(Looper.getMainLooper()).post {
                                                status = "Nubita está generando… Estado: ${data.optString("status")}"
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Handler(Looper.getMainLooper()).post {
                            status = "No se pudo conectar: ${e.message}"
                        }
                    } finally {
                        Handler(Looper.getMainLooper()).post {
                            busy = false
                        }
                    }
                }.start()
            }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (busy) "Enviando…" else "GENERAR ANIMACIÓN")
            }
            Text(status, style = MaterialTheme.typography.bodyMedium)
            Text("El procesamiento requiere una GPU con memoria suficiente. El teléfono controla el motor; no ejecuta el modelo localmente.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
