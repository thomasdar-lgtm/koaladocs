package com.koala.docs

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** Verrouillage facultatif de l'appli : verrouillée au lancement, puis après une minute en arrière-plan. */
class LockState(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("lock", Context.MODE_PRIVATE)
    var enabled by mutableStateOf(prefs.getBoolean("on", false))
        private set
    var locked by mutableStateOf(enabled)
        private set
    private var leftAt = 0L

    fun change(on: Boolean) { enabled = on; locked = false; prefs.edit().putBoolean("on", on).commit() }
    fun unlock() { locked = false; leftAt = 0L }
    fun left(now: Long = SystemClock.elapsedRealtime()) { leftAt = now }
    fun back(now: Long = SystemClock.elapsedRealtime()) {
        if (enabled && leftAt > 0 && now - leftAt >= GRACE) locked = true
        leftAt = 0L
    }

    companion object { const val GRACE = 60_000L }
}

private fun keyguard(ctx: Context) = ctx.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

/** Le téléphone a-t-il un code, un schéma ou une empreinte ? Sans cela, rien ne peut verrouiller l'appli. */
fun phoneSecure(ctx: Context) = keyguard(ctx).isDeviceSecure

/** Renvoie une fonction qui demande l'empreinte, le visage ou le code du téléphone, puis lance l'action si c'est bon. */
@Suppress("DEPRECATION")
@Composable
fun rememberAuth(activity: Activity, onError: (String) -> Unit): (String, () -> Unit) -> Unit {
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val p = pending; pending = null
        if (r.resultCode == Activity.RESULT_OK) p?.invoke()
    }
    return { title, onOk ->
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                BiometricPrompt.Builder(activity)
                    .setTitle(title)
                    .setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
                    .build()
                    .authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onOk()
                    })
            } else {
                pending = onOk
                legacy.launch(keyguard(activity).createConfirmDeviceCredentialIntent(title, null))
            }
        } catch (e: Exception) {
            onError("Déverrouillage indisponible : ${e.message}")
        }
    }
}

@Composable
fun LockScreen(ctx: Context, lock: LockState, auth: (String, () -> Unit) -> Unit) {
    var asked by remember { mutableStateOf(false) }
    fun ask() {
        // Code du téléphone retiré entre-temps : plus rien à vérifier, on ne bloque pas l'accès aux documents
        if (!phoneSecure(ctx)) lock.unlock() else auth("Déverrouiller Koaladocs") { lock.unlock() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (!asked) { asked = true; ask() } }
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Image(painterResource(R.drawable.logo), null, Modifier.size(120.dp).clip(RoundedCornerShape(28.dp)))
        Spacer(Modifier.height(24.dp))
        Text("Koaladocs est verrouillé", fontWeight = FontWeight.Black, fontSize = 20.sp)
        Spacer(Modifier.height(24.dp))
        Pill("Déverrouiller", primary = true, glyph = G.Lock) { ask() }
    }
}

@Composable
fun SettingsDialog(app: AppState, auth: (String, () -> Unit) -> Unit, onDismiss: () -> Unit) {
    val lock = app.lock
    fun toggle() {
        if (!phoneSecure(app.ctx)) {
            if (lock.enabled) lock.change(false)
            else app.msg("Ajoute d'abord un code ou une empreinte dans les réglages du téléphone")
        } else auth(if (lock.enabled) "Désactiver le verrouillage" else "Activer le verrouillage") { lock.change(!lock.enabled) }
    }
    KDialog("Réglages", onDismiss, buttons = { Pill("Fermer", primary = true, onClick = onDismiss) }) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { toggle() }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(G.Lock, Yellow, 24.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Verrouiller l'appli", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    "Empreinte, visage ou code du téléphone, à l'ouverture et après 1 minute hors de l'appli.",
                    color = Muted, fontSize = 13.sp, lineHeight = 18.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(lock.enabled, { toggle() }, colors = SwitchDefaults.colors(
                checkedThumbColor = Navy, checkedTrackColor = Yellow, uncheckedThumbColor = Muted, uncheckedTrackColor = Navy2, uncheckedBorderColor = Line,
            ))
        }
    }
}
