package online.hamlog.mobile

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(context, "HAMLOG Online обновлён.", Toast.LENGTH_LONG).show()
            return
        }
        if (status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
            val message = if (detail.isBlank()) "Установка обновления отменена или завершилась ошибкой." else "Не удалось установить обновление: $detail"
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            return
        }

        val confirmationIntent = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
        } ?: return
        confirmationIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(confirmationIntent)
    }
}
