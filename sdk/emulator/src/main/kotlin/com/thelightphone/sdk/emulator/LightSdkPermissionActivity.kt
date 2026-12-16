package com.thelightphone.sdk.emulator

import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.thelightphone.sdk.server.LightSdkServer
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val TAG = "LightSdkPermissionActivity"

// TODO - eventually we should bring this down to the server module and make it the default for servers
class LightSdkPermissionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        window.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
        fun exit(message: String) {
            Log.e(TAG, message)
            finish()
        }

        val permission =
            intent.getStringExtra(LightServiceMethod.RequestPermissionComponent.PERMISSION_NAME_KEY)
                ?: return exit("Missing permission extra, exiting")
        // Prefer getCallingPackage() (set by startActivityForResult). Fall back to the explicit
        // extra and android.intent.extra.REFERRER — on API 34 the calling package is sometimes null
        // even for for-result launches, which used to finish this screen immediately.
        val requester = callingPackage
            ?: intent.getStringExtra(LightServiceMethod.RequestPermissionComponent.REQUESTER_PACKAGE_KEY)
            ?: referrer?.takeIf { it.scheme == "android-app" }?.host
            ?: return exit("Calling package was null, exiting")
        val requesterUid = packageManager.getPackageUid(
            requester,
            PackageManager.PackageInfoFlags.of(0)
        )

        val permissionAllowed = LightSdkServer.androidPermissionAllowed(requesterUid, permission)
        if (!permissionAllowed) {
            Log.w(TAG, "requested permission: $permission is not grantable by this server")
        }

        val toolName = LightSdkServer.getToolLabel(requester).toString()

        setContent {
            var loading by remember { mutableStateOf(true) }
            var packageAllowed by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) {
                    val context = this@LightSdkPermissionActivity
                    val clientFilterLevel =
                        LightSdkServer.provideSdkSettings(context).clientFilterLevel
                    packageAllowed = permissionAllowed && LightSdkServer.isPackageAllowed(
                        clientFilterLevel,
                        context,
                        requester
                    )
                    loading = false
                }
            }
            val themeColors by LightThemeController.colors.collectAsState()
            LightTheme(colors = themeColors) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (!permissionAllowed) {
                        LightText("Not allowed", LightTextVariant.Heading)
                        // TODO don't let them request it
                    } else if (loading) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            CircularProgressIndicator(Modifier.align(Alignment.Center))
                        }
                    } else if (packageAllowed) {
                        RequestPermission(toolName, permission, onDenied = { finish() }) {
                            LightSdkServer.grantPermission(this, requester, permission)
                                .onFailure { Log.e(TAG, "Error granting permission", it) }
                            finish()
                        }
                    } else {
                        LightText("Tool blocked", LightTextVariant.Heading)
                        // TODO Let user know an unacceptable app is requesting permission
                    }
                }
            }
        }
    }
}

/** Plain-language label and short reason for a runtime permission Android name. */
private fun describePermission(permission: String): Pair<String, String> = when (permission) {
    android.Manifest.permission.ACCESS_FINE_LOCATION,
    android.Manifest.permission.ACCESS_COARSE_LOCATION,
    -> "Your location" to "So it can suggest the station nearest to you. Your location stays on the phone."
    android.Manifest.permission.CAMERA -> "The camera" to "So it can take a photo when you ask it to."
    android.Manifest.permission.RECORD_AUDIO -> "The microphone" to "So it can record audio when you ask it to."
    android.Manifest.permission.READ_CONTACTS -> "Your contacts" to "So it can look up people when you ask it to."
    else -> "A phone feature" to "The tool needs this to work as designed."
}

@Composable
private fun RequestPermission(
    toolName: String,
    permission: String,
    onDenied: () -> Unit,
    onGranted: () -> Unit,
) {
    val (title, reason) = describePermission(permission)
    val icon = when (permission) {
        android.Manifest.permission.ACCESS_FINE_LOCATION,
        android.Manifest.permission.ACCESS_COARSE_LOCATION,
        -> LightIcons.CROSSHAIR
        android.Manifest.permission.CAMERA -> LightIcons.CAMERA
        android.Manifest.permission.RECORD_AUDIO -> LightIcons.MICROPHONE
        android.Manifest.permission.READ_CONTACTS -> LightIcons.CONTACTS
        else -> LightIcons.SETTINGS
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 2f.gridUnitsAsDp()),
        ) {
            LightIcon(icon, size = 3.2f, contentDescription = null)
            Spacer(Modifier.height(1.2f.gridUnitsAsDp()))
            LightText(toolName, LightTextVariant.Heading)
            Spacer(Modifier.height(0.6f.gridUnitsAsDp()))
            LightText("wants to use", LightTextVariant.Detail, lighten = true)
            Spacer(Modifier.height(0.4f.gridUnitsAsDp()))
            LightText(title, LightTextVariant.Subheading)
            Spacer(Modifier.height(1f.gridUnitsAsDp()))
            LightText(reason, LightTextVariant.Detail, lighten = true)
        }
        LightBottomBar(
            listOf(
                LightBarButton.Text("DENY") { onDenied() },
                LightBarButton.Text("ALLOW") { onGranted() },
            )
        )
    }
}

@Preview(widthDp = 1080 / 3, heightDp = 1240 / 3, showBackground = true)
@Composable
fun RequestPermissionPreview() {
    LightTheme(colors = LightThemeColors.Dark) {
        Surface {
            RequestPermission("LA Metro", android.Manifest.permission.ACCESS_FINE_LOCATION, onDenied = {}) { }
        }
    }
}
