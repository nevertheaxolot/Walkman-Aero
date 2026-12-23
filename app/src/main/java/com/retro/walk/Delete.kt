package com.retro.walk

import android.app.RecoverableSecurityException
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog

object DeleteAsk {
    var song by mutableStateOf<Song?>(null)
}

@Composable
fun DeleteHost(onDeleted: (Song) -> Unit) {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<Song?>(null) }
    fun done(s: Song) { pending = null; toast(ctx, "Canción borrada"); onDeleted(s) }
    val system = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val s = pending ?: return@rememberLauncherForActivityResult
        if (r.resultCode != android.app.Activity.RESULT_OK) { pending = null; return@rememberLauncherForActivityResult }
        // En Android 10 el permiso se concede y después hay que borrar
        if (Build.VERSION.SDK_INT == 29) runCatching { ctx.contentResolver.delete(Uri.parse(s.uri), null, null) }
            .onSuccess { done(s) }.onFailure { toast(ctx, "No se pudo borrar") }
        else done(s)
    }
    fun delete(s: Song) {
        pending = s
        val uri = Uri.parse(s.uri)
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val request = MediaStore.createDeleteRequest(ctx.contentResolver, listOf(uri))
                system.launch(IntentSenderRequest.Builder(request.intentSender).build())
            } else {
                ctx.contentResolver.delete(uri, null, null)
                done(s)
            }
        } catch (e: SecurityException) {
            if (e is RecoverableSecurityException)
                system.launch(IntentSenderRequest.Builder(e.userAction.actionIntent.intentSender).build())
            else toast(ctx, "No se pudo borrar")
        }
    }
    DeleteAsk.song?.let { s ->
        Dialog(onDismissRequest = { DeleteAsk.song = null }) {
            Column(Modifier.fillMaxWidth().glass().padding(20.dp)) {
                Text("¿Borrar del teléfono?", fontSize = 22.sp, color = Color.White)
                Text(s.title, Modifier.padding(vertical = 14.dp), color = Color.LightGray, maxLines = 2)
                Row(Modifier.fillMaxWidth(), Arrangement.End) {
                    Text("Cancelar", Modifier.clickable { DeleteAsk.song = null }.padding(14.dp), color = Color.White)
                    Text("Borrar", Modifier.clickable { DeleteAsk.song = null; delete(s) }.padding(14.dp), color = Color(0xFFFF6B5E))
                }
            }
        }
    }
}
