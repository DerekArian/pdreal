package com.example.peerdropdev

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayList
import java.util.Locale

private const val DEFAULT_TRANSFER_PORT = 8989
private const val STREAM_BUFFER_SIZE = 65536

data class UserAccount(
    val username: String,
    val passwordHash: String,
    val salt: String
)

data class SelectedFileItem(
    val uri: Uri,
    val name: String,
    val sizeText: String,
    val sizeBytes: Long
)

fun getFileMetaFromUri(context: Context, uri: Uri): SelectedFileItem {
    var name = "archivo_sin_nombre"
    var sizeBytes = -1L

    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (cursor.moveToFirst()) {
            if (nameIndex != -1 && !cursor.isNull(nameIndex)) {
                name = cursor.getString(nameIndex)
            }
            if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                sizeBytes = cursor.getLong(sizeIndex)
            }
        }
    }

    if (sizeBytes < 0) {
        try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length > 0) sizeBytes = afd.length
            }
        } catch (_: Exception) {
        }
    }

    val sizeText = when {
        sizeBytes < 0 -> "Tamaño desconocido"
        sizeBytes < 1024 -> "$sizeBytes B"
        sizeBytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", sizeBytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0))
    }

    return SelectedFileItem(uri = uri, name = name, sizeText = sizeText, sizeBytes = sizeBytes)
}

// Abre el menú nativo de Android para mandar archivos a cualquier dispositivo (tenga o no PeerDrop)
fun shareFilesUniversally(context: Context, files: List<SelectedFileItem>) {
    if (files.isEmpty()) return

    val uris = ArrayList<Uri>(files.map { it.uri })
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = context.contentResolver.getType(uris.first()) ?: "*/*"
            putExtra(Intent.EXTRA_STREAM, uris.first())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    val chooser = Intent.createChooser(intent, "Enviar archivos a otro dispositivo")
    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}

// Envío P2P directo por TCP hacia un receptor activo en hostIp:port
suspend fun sendFileOverTcp(
    context: Context,
    fileItem: SelectedFileItem,
    hostIp: String,
    port: Int,
    onProgress: (Float) -> Unit
): Result<Unit> = withContext(Dispatchers.IO) {
    try {
        val rawInput = context.contentResolver.openInputStream(fileItem.uri)
            ?: return@withContext Result.failure(Exception("No se pudo abrir el archivo"))

        BufferedInputStream(rawInput, STREAM_BUFFER_SIZE).use { input ->
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.sendBufferSize = STREAM_BUFFER_SIZE * 2
                socket.connect(InetSocketAddress(hostIp.trim(), port), 4000)
                socket.soTimeout = 10000

                BufferedOutputStream(socket.getOutputStream(), STREAM_BUFFER_SIZE).use { out ->
                    val totalBytes = if (fileItem.sizeBytes > 0) {
                        fileItem.sizeBytes
                    } else {
                        input.available().toLong().coerceAtLeast(1L)
                    }

                    val safeName = fileItem.name.replace("|", "_")
                    val header = "$safeName|$totalBytes\n".toByteArray(Charsets.UTF_8)
                    out.write(header)

                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    var sentBytes = 0L
                    var lastReportedProgress = 0f
                    var bytesRead = input.read(buffer)

                    while (bytesRead != -1) {
                        out.write(buffer, 0, bytesRead)
                        sentBytes += bytesRead

                        val fraction = (sentBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        if (fraction - lastReportedProgress >= 0.02f || fraction >= 1f) {
                            lastReportedProgress = fraction
                            withContext(Dispatchers.Main) {
                                onProgress(fraction)
                            }
                        }

                        bytesRead = input.read(buffer)
                    }

                    out.flush()
                    withContext(Dispatchers.Main) {
                        onProgress(1f)
                    }
                }
            }
        }
        Result.success(Unit)
    } catch (e: Exception) {
        Log.e("PeerDropTCP", "Error enviando ${fileItem.name}: ${e.message}", e)
        Result.failure(e)
    }
}

@Composable
fun MainScreen() {
    val context = LocalContext.current
    var isLoggedIn by remember { mutableStateOf(false) }

    val userAccounts = remember {
        mutableStateListOf<UserAccount>().apply {
            val loaded = loadUsersFromJsonFile(context)
            if (loaded.isNotEmpty()) {
                addAll(loaded)
            } else {
                val defaultSalt = "a4f8c2e19b3d7f6e"
                val defaultPass = "1234"
                val combined = defaultSalt + defaultPass
                val bytes = MessageDigest.getInstance("SHA-256").digest(combined.toByteArray())
                val defaultHash = bytes.joinToString("") { "%02x".format(it) }

                val defaultUsers = listOf(
                    UserAccount(username = "derek", passwordHash = defaultHash, salt = defaultSalt),
                    UserAccount(username = "admin", passwordHash = defaultHash, salt = defaultSalt)
                )
                addAll(defaultUsers)
                saveUsersToJsonFile(context, defaultUsers)
            }
        }
    }

    if (!isLoggedIn) {
        AuthScreen(
            accountsList = userAccounts,
            context = context,
            onLoginSuccess = { isLoggedIn = true }
        )
    } else {
        PeerDropDashboard(onLogout = { isLoggedIn = false })
    }
}

fun saveUsersToJsonFile(context: Context, accounts: List<UserAccount>) {
    try {
        val jsonArray = JSONArray()
        for (acc in accounts) {
            val jsonObj = JSONObject().apply {
                put("username", acc.username)
                put("passwordHash", acc.passwordHash)
                put("salt", acc.salt)
            }
            jsonArray.put(jsonObj)
        }
        val file = File(context.filesDir, "users.json")
        file.writeText(jsonArray.toString())
    } catch (e: Exception) {
        Log.e("PeerDropJSON", "Error al guardar el archivo JSON: ${e.message}")
    }
}

fun loadUsersFromJsonFile(context: Context): List<UserAccount> {
    val file = File(context.filesDir, "users.json")
    if (!file.exists()) return emptyList()

    return try {
        val jsonStr = file.readText()
        val jsonArray = JSONArray(jsonStr)
        val list = mutableListOf<UserAccount>()

        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            list.add(
                UserAccount(
                    username = obj.getString("username"),
                    passwordHash = obj.getString("passwordHash"),
                    salt = obj.getString("salt")
                )
            )
        }
        list
    } catch (e: Exception) {
        Log.e("PeerDropJSON", "Error al leer el archivo JSON: ${e.message}")
        emptyList()
    }
}

fun hashWithRandomSalt(password: String): Pair<String, String> {
    val random = SecureRandom()
    val saltBytes = ByteArray(16)
    random.nextBytes(saltBytes)
    val saltHex = saltBytes.joinToString("") { "%02x".format(it) }

    val combined = saltHex + password
    val bytes = MessageDigest.getInstance("SHA-256").digest(combined.toByteArray())
    val hashHex = bytes.joinToString("") { "%02x".format(it) }

    return Pair(hashHex, saltHex)
}

fun verifyPassword(enteredPassword: String, storedHash: String, storedSalt: String): Boolean {
    val combined = storedSalt + enteredPassword
    val bytes = MessageDigest.getInstance("SHA-256").digest(combined.toByteArray())
    val computedHash = bytes.joinToString("") { "%02x".format(it) }
    return computedHash == storedHash
}

@Composable
fun AuthScreen(
    accountsList: MutableList<UserAccount>,
    context: Context,
    onLoginSuccess: () -> Unit
) {
    var isRegisterMode by remember { mutableStateOf(false) }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var successMessage by remember { mutableStateOf<String?>(null) }

    fun handleLogin() {
        val userTrimmed = username.trim()
        val passTrimmed = password.trim()

        if (userTrimmed.isEmpty() || passTrimmed.isEmpty()) {
            errorMessage = "Por favor completa todos los campos."
            return
        }

        val foundUser = accountsList.find { it.username.equals(userTrimmed, ignoreCase = true) }

        if (foundUser != null && verifyPassword(passTrimmed, foundUser.passwordHash, foundUser.salt)) {
            errorMessage = null
            onLoginSuccess()
        } else {
            errorMessage = "Usuario o contraseña incorrectos."
        }
    }

    fun handleRegister() {
        val userTrimmed = username.trim()
        val passTrimmed = password.trim()

        if (userTrimmed.isEmpty() || passTrimmed.isEmpty()) {
            errorMessage = "Por favor completa todos los campos para registrarte."
            return
        }

        val userExists = accountsList.any { it.username.equals(userTrimmed, ignoreCase = true) }
        if (userExists) {
            errorMessage = "El usuario '$userTrimmed' ya existe. Elige otro."
            return
        }

        val (hash, salt) = hashWithRandomSalt(passTrimmed)
        val newAccount = UserAccount(username = userTrimmed, passwordHash = hash, salt = salt)

        accountsList.add(newAccount)
        saveUsersToJsonFile(context, accountsList)

        successMessage = "¡Cuenta creada y guardada en JSON con éxito!"
        errorMessage = null
        username = ""
        password = ""
        isRegisterMode = false
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xFFF8F9FA)),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier.size(60.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xFF2563EB)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(imageVector = Icons.Default.Share, contentDescription = null, tint = Color.White, modifier = Modifier.size(32.dp))
                }

                Text(
                    text = if (isRegisterMode) "Crear Cuenta (JSON)" else "Iniciar Sesión",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1E293B)
                )

                Text(
                    text = if (isRegisterMode) "Se guardará en un archivo JSON seguro" else "Accede a PeerDrop",
                    fontSize = 12.sp,
                    color = Color(0xFF64748B)
                )

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(text = "Usuario:", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF1E293B), modifier = Modifier.width(90.dp))
                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it; errorMessage = null; successMessage = null },
                        placeholder = { Text("Tu usuario") },
                        leadingIcon = { Icon(imageVector = Icons.Default.Person, contentDescription = null, tint = Color(0xFF2563EB)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(text = "Contraseña:", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF1E293B), modifier = Modifier.width(90.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it; errorMessage = null; successMessage = null },
                        placeholder = { Text("Tu contraseña") },
                        leadingIcon = { Icon(imageVector = Icons.Default.Lock, contentDescription = null, tint = Color(0xFF2563EB)) },
                        trailingIcon = {
                            val icon = if (passwordVisible) Icons.Default.Visibility else Icons.Default.VisibilityOff
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(imageVector = icon, contentDescription = null)
                            }
                        },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    )
                }

                AnimatedVisibility(visible = errorMessage != null) {
                    errorMessage?.let { msg ->
                        Surface(shape = RoundedCornerShape(8.dp), color = Color(0xFFFEE2E2), modifier = Modifier.fillMaxWidth()) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(imageVector = Icons.Default.ErrorOutline, contentDescription = null, tint = Color(0xFFDC2626), modifier = Modifier.size(18.dp))
                                Text(text = msg, fontSize = 12.sp, color = Color(0xFFDC2626), fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = successMessage != null) {
                    successMessage?.let { msg ->
                        Surface(shape = RoundedCornerShape(8.dp), color = Color(0xFFDCFCE7), modifier = Modifier.fillMaxWidth()) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(imageVector = Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF16A34A), modifier = Modifier.size(18.dp))
                                Text(text = msg, fontSize = 12.sp, color = Color(0xFF16A34A), fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }

                Button(
                    onClick = { if (isRegisterMode) handleRegister() else handleLogin() },
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                ) {
                    Text(text = if (isRegisterMode) "Registrar Cuenta en JSON" else "Ingresar", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }

                TextButton(
                    onClick = { isRegisterMode = !isRegisterMode; errorMessage = null; successMessage = null }
                ) {
                    Text(
                        text = if (isRegisterMode) "¿Ya tienes cuenta? Inicia sesión" else "¿No tienes cuenta? Regístrate aquí",
                        fontSize = 12.sp,
                        color = Color(0xFF2563EB),
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
fun PeerDropDashboard(onLogout: () -> Unit) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()

    var radarActive by remember { mutableStateOf(true) }
    var targetIp by remember { mutableStateOf("") }
    var targetPortText by remember { mutableStateOf(DEFAULT_TRANSFER_PORT.toString()) }

    val selectedFiles = remember { mutableStateListOf<SelectedFileItem>() }
    var isSending by remember { mutableStateOf(false) }
    var currentProgress by remember { mutableFloatStateOf(0f) }
    var currentFileName by remember { mutableStateOf<String?>(null) }
    var transferStatusText by remember { mutableStateOf<String?>(null) }
    var transferIsError by remember { mutableStateOf(false) }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val existingUris = selectedFiles.map { it.uri }.toSet()
            uris.forEach { uri ->
                if (uri !in existingUris) {
                    selectedFiles.add(getFileMetaFromUri(context, uri))
                }
            }
            transferStatusText = null
            transferIsError = false
        }
    }

    val portNumber = targetPortText.toIntOrNull() ?: -1
    val canSendDirectP2P = !isSending && selectedFiles.isNotEmpty() && targetIp.isNotBlank() && portNumber in 1..65535
    val canShareUniversal = !isSending && selectedFiles.isNotEmpty()

    Scaffold(containerColor = Color(0xFFF8F9FA)) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(scrollState)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            TopBarSection(onLogout = onLogout)

            ScannerRadarCard(
                isActive = radarActive,
                onToggleActive = { radarActive = !radarActive }
            )

            ShareCategoriesSection(
                onPickImages = { filePickerLauncher.launch("image/*") },
                onPickDocuments = { filePickerLauncher.launch("application/*") },
                onPickAnyFile = { filePickerLauncher.launch("*/*") }
            )

            SelectedFilesSection(
                files = selectedFiles,
                onRemoveFile = { item ->
                    selectedFiles.remove(item)
                    transferStatusText = null
                },
                onClearAll = {
                    selectedFiles.clear()
                    transferStatusText = null
                }
            )

            SendOptionsSection(
                selectedFilesCount = selectedFiles.size,
                canShareUniversal = canShareUniversal,
                onShareUniversalClick = {
                    shareFilesUniversally(context, selectedFiles.toList())
                },
                targetIp = targetIp,
                onTargetIpChange = { targetIp = it; transferStatusText = null },
                targetPortText = targetPortText,
                onTargetPortChange = { targetPortText = it; transferStatusText = null },
                isSending = isSending,
                currentFileName = currentFileName,
                progress = currentProgress,
                canSendDirectP2P = canSendDirectP2P,
                statusMessage = transferStatusText,
                isError = transferIsError,
                onDirectP2PClick = {
                    val filesSnapshot = selectedFiles.toList()
                    isSending = true
                    transferIsError = false
                    transferStatusText = null

                    coroutineScope.launch {
                        var successCount = 0
                        var lastError: String? = null

                        for (file in filesSnapshot) {
                            currentFileName = file.name
                            currentProgress = 0f

                            val result = sendFileOverTcp(
                                context = context,
                                fileItem = file,
                                hostIp = targetIp,
                                port = portNumber,
                                onProgress = { p -> currentProgress = p }
                            )

                            if (result.isSuccess) {
                                successCount++
                            } else {
                                lastError = result.exceptionOrNull()?.message ?: "Error de red"
                            }
                        }

                        isSending = false
                        currentFileName = null

                        if (lastError == null) {
                            transferIsError = false
                            transferStatusText = "Enviados $successCount de ${filesSnapshot.size} archivo(s) por P2P a $targetIp:$portNumber"
                        } else {
                            transferIsError = true
                            transferStatusText = "Enviados $successCount de ${filesSnapshot.size}. Fallo: $lastError"
                        }
                    }
                }
            )

            FooterInfo()
        }
    }
}

@Composable
fun TopBarSection(onLogout: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(modifier = Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF2563EB)), contentAlignment = Alignment.Center) {
                Icon(imageVector = Icons.Default.Share, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
            Text(text = "PeerDrop", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color(0xFF1E293B))
        }
        IconButton(
            onClick = onLogout,
            modifier = Modifier.size(40.dp).background(Color.White, CircleShape).border(1.dp, Color(0xFFE2E8F0), CircleShape)
        ) {
            Icon(imageVector = Icons.Default.ExitToApp, contentDescription = null, tint = Color(0xFFDC2626), modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
fun ScannerRadarCard(
    isActive: Boolean,
    onToggleActive: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "radarPulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.45f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulseScale"
    )

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = Color.White)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(text = "MODO ENVÍO RÁPIDO", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF64748B))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isActive) Color(0xFFEFF6FF) else Color(0xFFF1F5F9),
                    modifier = Modifier.clickable { onToggleActive() }
                ) {
                    Row(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(modifier = Modifier.size(6.dp).background(if (isActive) Color(0xFF2563EB) else Color(0xFF94A3B8), CircleShape))
                        Text(text = if (isActive) "Activo" else "Pausado", fontSize = 12.sp, color = if (isActive) Color(0xFF2563EB) else Color(0xFF64748B))
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFFF1F5F9))
                    .clickable { onToggleActive() },
                contentAlignment = Alignment.Center
            ) {
                if (isActive) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .scale(pulseScale)
                            .background(Color(0xFF2563EB).copy(alpha = 0.2f), CircleShape)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .background(if (isActive) Color(0xFF2563EB) else Color(0xFF94A3B8), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isActive) Icons.Default.Share else Icons.Default.Pause,
                        contentDescription = null,
                        tint = Color.White
                    )
                }
                Text(
                    text = "Selecciona archivos y envíalos a cualquier dispositivo",
                    fontSize = 11.sp,
                    color = Color(0xFF64748B),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 10.dp)
                )
            }
        }
    }
}

@Composable
fun ShareCategoriesSection(
    onPickImages: () -> Unit,
    onPickDocuments: () -> Unit,
    onPickAnyFile: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = "Seleccionar archivos", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color(0xFF1E293B))
            TextButton(onClick = onPickAnyFile) {
                Icon(imageVector = Icons.Default.FolderOpen, contentDescription = null, tint = Color(0xFF2563EB), modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(text = "Explorar todo", fontSize = 12.sp, color = Color(0xFF2563EB), fontWeight = FontWeight.SemiBold)
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CategoryCard(
                modifier = Modifier.weight(1f),
                title = "Imágenes",
                subtitle = "Abrir galería",
                icon = Icons.Default.Image,
                onClick = onPickImages
            )
            CategoryCard(
                modifier = Modifier.weight(1f),
                title = "Documentos",
                subtitle = "PDF, ZIP, etc.",
                icon = Icons.Default.Description,
                onClick = onPickDocuments
            )
        }
    }
}

@Composable
fun CategoryCard(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier.clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFEFF6FF)),
                contentAlignment = Alignment.Center
            ) {
                Icon(imageVector = icon, contentDescription = null, tint = Color(0xFF2563EB))
            }
            Column {
                Text(text = title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFF1E293B))
                Text(text = subtitle, fontSize = 11.sp, color = Color(0xFF94A3B8))
            }
        }
    }
}

@Composable
fun SelectedFilesSection(
    files: List<SelectedFileItem>,
    onRemoveFile: (SelectedFileItem) -> Unit,
    onClearAll: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Archivos seleccionados (${files.size})",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF1E293B)
            )
            if (files.isNotEmpty()) {
                TextButton(onClick = onClearAll) {
                    Text(text = "Limpiar", fontSize = 12.sp, color = Color(0xFFDC2626))
                }
            }
        }

        if (files.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.InsertDriveFile,
                        contentDescription = null,
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = "Aún no has seleccionado archivos",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF64748B)
                    )
                    Text(
                        text = "Toca Imágenes, Documentos o Explorar todo",
                        fontSize = 11.sp,
                        color = Color(0xFF94A3B8)
                    )
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                files.forEach { fileItem ->
                    SelectedFileRow(
                        fileItem = fileItem,
                        onRemove = { onRemoveFile(fileItem) }
                    )
                }
            }
        }
    }
}

@Composable
fun SelectedFileRow(fileItem: SelectedFileItem, onRemove: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFFEFF6FF)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(imageVector = Icons.Default.InsertDriveFile, contentDescription = null, tint = Color(0xFF2563EB))
                }
                Column {
                    Text(
                        text = fileItem.name,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF1E293B),
                        maxLines = 1
                    )
                    Text(
                        text = fileItem.sizeText,
                        fontSize = 11.sp,
                        color = Color(0xFF94A3B8)
                    )
                }
            }
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Quitar archivo",
                    tint = Color(0xFF64748B),
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun SendOptionsSection(
    selectedFilesCount: Int,
    canShareUniversal: Boolean,
    onShareUniversalClick: () -> Unit,
    targetIp: String,
    onTargetIpChange: (String) -> Unit,
    targetPortText: String,
    onTargetPortChange: (String) -> Unit,
    isSending: Boolean,
    currentFileName: String?,
    progress: Float,
    canSendDirectP2P: Boolean,
    statusMessage: String?,
    isError: Boolean,
    onDirectP2PClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Envío universal a cualquier dispositivo (tenga o no la app)
            Button(
                onClick = onShareUniversalClick,
                enabled = canShareUniversal,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
            ) {
                Icon(imageVector = Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Enviar a cualquier dispositivo ($selectedFilesCount)",
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = "O enviar directo por IP/Puerto (P2P):",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF64748B)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = targetIp,
                    onValueChange = onTargetIpChange,
                    label = { Text("IP destino") },
                    placeholder = { Text("192.168.1.84") },
                    singleLine = true,
                    enabled = !isSending,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1.7f),
                    shape = RoundedCornerShape(12.dp)
                )
                OutlinedTextField(
                    value = targetPortText,
                    onValueChange = onTargetPortChange,
                    label = { Text("Puerto") },
                    singleLine = true,
                    enabled = !isSending,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                )
            }

            if (isSending && currentFileName != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Enviando: $currentFileName",
                            fontSize = 12.sp,
                            color = Color(0xFF1E293B),
                            maxLines = 1
                        )
                        Text(
                            text = "${(progress * 100).toInt()}%",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF2563EB)
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)),
                        color = Color(0xFF2563EB)
                    )
                }
            }

            OutlinedButton(
                onClick = onDirectP2PClick,
                enabled = canSendDirectP2P,
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(imageVector = Icons.Default.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isSending) "Enviando por P2P..." else "Envío directo P2P ($selectedFilesCount)",
                    fontWeight = FontWeight.Bold
                )
            }

            if (statusMessage != null) {
                Text(
                    text = statusMessage,
                    fontSize = 12.sp,
                    color = if (isError) Color(0xFFDC2626) else Color(0xFF16A34A),
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
fun FooterInfo() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(imageVector = Icons.Default.Lock, contentDescription = null, tint = Color(0xFF64748B), modifier = Modifier.size(12.dp))
        Spacer(modifier = Modifier.width(4.dp))
        Text(text = "Envío directo · Sin pasar por la nube", fontSize = 11.sp, color = Color(0xFF64748B))
    }
}

@Preview(showBackground = true, showSystemUi = true)
@Composable
fun MainScreenPreview() {
    MainScreen()
}