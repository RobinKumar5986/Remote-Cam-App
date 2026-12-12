package com.kgjr.remotecam

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.kgjr.remotecam.ui.RemoteCamViewModel
import com.kgjr.remotecam.ui.screens.PermissionScreen
import com.kgjr.remotecam.ui.screens.RemoteCamScreen
import com.kgjr.remotecam.ui.theme.RemoteCamTheme

class MainActivity : ComponentActivity() {

    private val viewModel: RemoteCamViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RemoteCamTheme {
                var granted by remember { mutableStateOf(hasRequiredPermissions()) }
                var denied by remember { mutableStateOf(false) }

                val permissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    granted = hasRequiredPermissions()
                    denied = !granted
                }
                val enableBluetoothLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult()
                ) { viewModel.onAppForeground() }

                LaunchedEffect(granted) {
                    if (granted) viewModel.onAppForeground()
                }

                if (granted) {
                    RemoteCamScreen(
                        viewModel = viewModel,
                        onEnableBluetooth = {
                            enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                        },
                    )
                } else {
                    PermissionScreen(
                        denied = denied,
                        onRequest = { permissionLauncher.launch(requestedPermissions()) },
                        onOpenSettings = ::openAppSettings,
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (hasRequiredPermissions()) viewModel.onAppForeground()
    }

    override fun onResume() {
        super.onResume()
        if (hasRequiredPermissions()) viewModel.refreshBluetooth()
    }

    // Leaving the app ends the video and BLE link, so the camera never streams to a phone that isn't watching.
    override fun onStop() {
        if (!isChangingConfigurations && hasRequiredPermissions()) viewModel.onAppBackground()
        super.onStop()
    }

    private fun requestedPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.ACCESS_FINE_LOCATION,
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun requiredPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    private fun hasRequiredPermissions(): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
        )
    }
}
