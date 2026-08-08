package com.pycher.ui.components

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/**
 * Returns a GATE: call it with an [title]/[subtitle] prompt and an action to run ONLY AFTER the user passes a
 * fingerprint / face / device-PIN check. This is an APP-LEVEL gate (NOT bound to the Keystore key), so a biometric
 * re-enrollment can never orphan the encrypted seed — it just defends against instant access on a stolen unlocked
 * phone (or a malicious foreground action).
 *
 * Fail-OPEN by design when the device has NO biometric AND no device credential set up: the action runs directly,
 * because locking a user out of their own funds on a device with no auth configured would be worse than the gate.
 * On user cancel / error / failure the action does NOT run (the user can retry).
 */
@Composable
fun rememberBiometricGate(): (title: String, subtitle: String, onAuthenticated: () -> Unit) -> Unit {
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val executor = remember(context) { ContextCompat.getMainExecutor(context) }
    return remember(activity) {
        gate@{ title: String, subtitle: String, onAuthenticated: () -> Unit ->
            val act = activity
            val manager = BiometricManager.from(context)
            // Prefer biometric-OR-device-credential (API 30+ for the combo); fall back to biometric-only; else none.
            val authenticators = when {
                act == null -> 0
                manager.canAuthenticate(BIOMETRIC_STRONG or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS ->
                    BIOMETRIC_STRONG or DEVICE_CREDENTIAL
                manager.canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS -> BIOMETRIC_STRONG
                else -> 0
            }
            // A secure lock (PIN / pattern / password) counts as auth even when NO strong biometric is enrolled AND
            // the combined-authenticator query isn't supported (API < 30, where the biometric-only branch yields 0).
            // Only fail OPEN when the device has genuinely no auth configured — otherwise a stolen UNLOCKED phone
            // could move funds / reveal keys without ever hitting the gate.
            val deviceSecure = act?.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
            if (act == null || (authenticators == 0 && !deviceSecure)) {
                onAuthenticated() // no auth configured at all — don't lock the owner out of their own funds
                return@gate
            }
            val prompt = BiometricPrompt(
                act,
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        onAuthenticated()
                    }
                    // onAuthenticationError (cancel / lockout) and onAuthenticationFailed (retryable) -> do nothing.
                },
            )
            val info = BiometricPrompt.PromptInfo.Builder().setTitle(title).setSubtitle(subtitle)
            when {
                // An enrolled biometric (± device credential): use the resolved authenticator set.
                authenticators != 0 -> {
                    info.setAllowedAuthenticators(authenticators)
                    // A negative button is REQUIRED iff DEVICE_CREDENTIAL is NOT among the allowed authenticators.
                    if (authenticators and DEVICE_CREDENTIAL == 0) info.setNegativeButtonText("Cancel")
                }
                // No biometric enrolled but the device HAS a secure lock — gate on the device credential (PIN/pattern).
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> info.setAllowedAuthenticators(DEVICE_CREDENTIAL)
                else -> @Suppress("DEPRECATION") info.setDeviceCredentialAllowed(true)
            }
            prompt.authenticate(info.build())
        }
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
