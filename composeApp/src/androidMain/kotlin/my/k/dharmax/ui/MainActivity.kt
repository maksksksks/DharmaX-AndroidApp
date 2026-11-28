package my.k.dharmax.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import my.k.dharmax.ble.WatchTimeSync
import my.k.dharmax.media.MediaControlHandler
import my.k.dharmax.phone.PhoneStatusProvider
import my.k.dharmax.ui.theme.DharmaXTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val watchSync = WatchTimeSync.getInstance(this)
        val mediaHandler = MediaControlHandler.getInstance(this)
        val phoneStatus = PhoneStatusProvider.getInstance(this)

        mediaHandler.start()
        mediaHandler.bindToWatch(watchSync)
        phoneStatus.start()

        setContent {
            DharmaXTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    DharmaXApp(watchSync = watchSync, mediaHandler = mediaHandler, phoneStatus = phoneStatus)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        MediaControlHandler.getInstance(this).stop()
        PhoneStatusProvider.getInstance(this).stop()
    }
}