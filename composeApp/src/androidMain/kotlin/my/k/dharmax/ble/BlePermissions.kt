package my.k.dharmax.ble

import android.Manifest
import android.os.Build

object BlePermissions {
    fun getRequiredPermissions(): Array<String> {
        val permissions = mutableListOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        // Опционально: без него события календаря не попадут на часы.
        permissions.add(Manifest.permission.READ_CALENDAR)

        // Опционально: без него сигнал в "Статусе телефона" отображается как "неизвестно".
        permissions.add(Manifest.permission.READ_PHONE_STATE)

        return permissions.toTypedArray()
    }
}
