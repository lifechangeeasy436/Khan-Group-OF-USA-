package com.meriapp.website;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

// Khan Group OF USA — asal mobile push notification (FCM) wala service.
// App band ho ya user kisi aur app mein ho, yeh service notification
// upar banner + shade mein dikhayegi. Click par app dashboard khulegi.
public class KhanMessagingService extends FirebaseMessagingService {

    public static final String CHANNEL_ID = "khan_group_alerts_custom_v1";
    public static final String CHANNEL_NAME = "Khan Group OF USA Alerts";

    // Naya token mile to save kar do — website isay user ke account mein likhegi
    @Override
    public void onNewToken(String token) {
        super.onNewToken(token);
        try {
            SharedPreferences prefs = getSharedPreferences("push_prefs", MODE_PRIVATE);
            prefs.edit().putString("fcm_token", token).apply();
        } catch (Exception ignored) {}
    }

    @Override
    public void onMessageReceived(RemoteMessage message) {
        super.onMessageReceived(message);
        try {
            String title = message.getNotification() != null ? message.getNotification().getTitle() : null;
            String body = message.getNotification() != null ? message.getNotification().getBody() : null;
            if (title == null || title.isEmpty()) title = message.getData().get("title");
            if (body == null || body.isEmpty()) body = message.getData().get("body");
            if (title == null || title.isEmpty()) title = "Khan Group OF USA";
            if (body == null) body = "";

            createChannel(this);

            Intent intent = new Intent(this, MainActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int flags = Build.VERSION.SDK_INT >= 23
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pendingIntent = PendingIntent.getActivity(this, 0, intent, flags);

            NotificationCompat.Builder builder = new NotificationCompat.Builder(this, CHANNEL_ID)
                    .setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .setSound(notificationSoundUri(this))
                    .setAutoCancel(true)
                    .setContentIntent(pendingIntent);

            NotificationManagerCompat manager = NotificationManagerCompat.from(this);
            int notifId = (int) (System.currentTimeMillis() % 100000);
            try {
                manager.notify(notifId, builder.build());
            } catch (SecurityException ignored) {
                // Android 13+ par bina permission notification nahi dikhti — permission
                // MainActivity onCreate mein maangi jati hai, user Allow kare to chalegi.
            }
        } catch (Exception ignored) {}
    }

    private static Uri notificationSoundUri(Context context) {
        return Uri.parse("android.resource://" + context.getPackageName() + "/" + R.raw.khan_notification_bell);
    }

    public static void createChannel(Context context) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager manager =
                        (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
                if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                    NotificationChannel channel = new NotificationChannel(
                            CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH);
                    channel.setDescription("Level approve, withdrawal aur offers ki notifications");
                    channel.enableVibration(true);
                    channel.setSound(notificationSoundUri(context), new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build());
                    manager.createNotificationChannel(channel);
                }
            }
        } catch (Exception ignored) {}
    }
}
