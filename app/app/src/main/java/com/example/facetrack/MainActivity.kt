package com.example.facetrack

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { AppRoot() } }
    }
}

// Точка в относительных координатах кадра (0..1)
data class TrackPoint(val x: Float, val y: Float)

enum class Mode { MANUAL, NOSE }

@Composable
fun AppRoot() {
    var started by remember { mutableStateOf(false) }
    val permissions = if (Build.VERSION.SDK_INT >= 33)
        arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
    else
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result -> started = result.values.all { it } }

    if (!started) {
        StartScreen(onStart = { permLauncher.launch(permissions) })
    } else {
        EditorScreen()
    }
}

@Composable
fun StartScreen(onStart: () -> Unit) {
    Column(
        Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Button(onClick = onStart) { Text("Начать работу") }
    }
}

@Composable
fun EditorScreen() {
    val context = LocalContext.current
    var frame by remember { mutableStateOf<Bitmap?>(null) }
    var videoUri by remember { mutableStateOf<Uri?>(null) }
    val points = remember { mutableStateListOf<TrackPoint>() }
    var mode by remember { mutableStateOf(Mode.MANUAL) }
    var status by remember { mutableStateOf("") }

    val detector = remember {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .build()
        )
    }
    DisposableEffect(Unit) { onDispose { detector.close() } }

    val pickVideo = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            videoUri = uri
            frame = extractFirstFrame(context, uri)
            points.clear()
            status = ""
        }
    }

    Scaffold(
        floatingActionButton = {
            FloatingActionButton(onClick = { pickVideo.launch("video/*") }) {
                Text("+", fontSize = 24.sp)
            }
        }
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val bmp = frame
            if (bmp == null) {
                Spacer(Modifier.height(80.dp))
                Text("Нажмите «+», чтобы выбрать клип")
            } else {
                // Кадр с точками
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(bmp.width.toFloat() / bmp.height)
                        .pointerInput(mode) {
                            detectTapGestures { offset ->
                                if (mode == Mode.MANUAL) {
                                    points.add(
                                        TrackPoint(offset.x / size.width, offset.y / size.height)
                                    )
                                }
                            }
                        }
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.FillBounds
                    )
                    Canvas(Modifier.fillMaxSize()) {
                        points.forEach { p ->
                            drawCircle(
                                color = Color.Green,
                                radius = 10.dp.toPx(),
                                center = Offset(p.x * size.width, p.y * size.height)
                            )
                        }
                    }
                }

                // Выбор режима
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = mode == Mode.MANUAL,
                        onClick = { mode = Mode.MANUAL },
                        label = { Text("Вручную") }
                    )
                    FilterChip(
                        selected = mode == Mode.NOSE,
                        onClick = { mode = Mode.NOSE },
                        label = { Text("Авто: нос") }
                    )
                }

                if (mode == Mode.NOSE) {
                    Button(onClick = {
                        detector.process(InputImage.fromBitmap(bmp, 0))
                            .addOnSuccessListener { faces ->
                                var added = 0
                                faces.forEach { face ->
                                    face.getLandmark(FaceLandmark.NOSE_BASE)?.let { lm ->
                                        val nx = lm.position.x / bmp.width
                                        val ny = lm.position.y / bmp.height
                                        val exists = points.any {
                                            abs(it.x - nx) < 0.01f && abs(it.y - ny) < 0.01f
                                        }
                                        if (!exists) {
                                            points.add(TrackPoint(nx, ny))
                                            added++
                                        }
                                    }
                                }
                                status = if (added == 0) "Нос не найден"
                                         else "Добавлено носов: $added"
                            }
                            .addOnFailureListener { status = "Ошибка детекции" }
                    }) { Text("Найти нос") }
                }

                // Список точек
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    points.forEachIndexed { i, _ ->
                        AssistChip(
                            onClick = { points.removeAt(i) },
                            label = { Text("Точка ${i + 1} ✕") },
                            modifier = Modifier.padding(end = 6.dp)
                        )
                    }
                }

                Text(status)

                Button(
                    onClick = {
                        status = "Точек: ${points.size}. Обработка — следующий шаг"
                    },
                    enabled = points.isNotEmpty()
                ) { Text("Готово") }
            }
        }
    }
}

// Первый кадр клипа для показа и выбора точек
fun extractFirstFrame(context: Context, uri: Uri): Bitmap? {
    val mmr = MediaMetadataRetriever()
    return try {
        mmr.setDataSource(context, uri)
        mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    } catch (e: Exception) {
        null
    } finally {
        mmr.release()
    }
} 
