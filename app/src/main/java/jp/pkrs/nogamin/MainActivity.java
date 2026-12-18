package jp.pkrs.nogamin;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Base64;
import android.util.Rational;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.URLUtil;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.util.TypedValue;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class MainActivity extends AppCompatActivity {
    private static final String GAS_URL = "https://script.google.com/macros/s/AKfycbxbmPrZK023jUlRAZEHBR8r-XPN-aN7xzK5JCaybxSU_aNWW0Kn4qgxLI8dx-TsSdfe/exec";
    private WebView webView;
    private FrameLayout rootLayout;
    private View customVideoView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ValueCallback<Uri[]> filePathCallback;
    private long lastBackPressMs = 0L;
    private boolean isSoundRoomOpenForPip = false;
    private String pendingShortcutTarget = "";
    private String pendingSharedFileJson = "";
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        if (intent.hasExtra("shortcut")) {
            pendingShortcutTarget = String.valueOf(intent.getStringExtra("shortcut"));
            if (webView != null) {
                webView.evaluateJavascript("if(typeof window.handleApkShortcutLaunch==='function')window.handleApkShortcutLaunch();", null);
            }
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            try {
                Uri streamUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
                String mime = intent.getType() != null ? intent.getType() : "";
                if (streamUri != null) {
                    try (InputStream in = getContentResolver().openInputStream(streamUri)) {
                        if (in != null) {
                            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = in.read(buf)) > 0 && baos.size() < 24 * 1024 * 1024) {
                                baos.write(buf, 0, n);
                            }
                            String b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP);
                            String name = streamUri.getLastPathSegment() != null ? streamUri.getLastPathSegment() : "shared_media";
                            JSONObject obj = new JSONObject();
                            obj.put("mime", mime);
                            obj.put("name", name);
                            obj.put("dataUrl", "data:" + (mime.isEmpty() ? "application/octet-stream" : mime) + ";base64," + b64);
                            pendingSharedFileJson = obj.toString();
                            if (webView != null) {
                                webView.evaluateJavascript("if(typeof window.handleApkSharedMedia==='function')window.handleApkSharedMedia();", null);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private Runnable volDownResetRunnable = null;
    private static final String ACTION_PIP_CTRL = "jp.pkrs.nogamin.PIP_CONTROL";
    private final BroadcastReceiver pipControlReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || !ACTION_PIP_CTRL.equals(intent.getAction()) || webView == null) return;
            String cmd = intent.getStringExtra("cmd");
            if ("prev".equals(cmd)) {
                webView.evaluateJavascript("document.getElementById('srPrevTrackBtn')?.click();", null);
            } else if ("toggle".equals(cmd)) {
                webView.evaluateJavascript("(function(){var p=document.getElementById('srPauseResumeBtn')||document.getElementById('srPlayStopBtn');if(p)p.click();})();", null);
            } else if ("next".equals(cmd)) {
                webView.evaluateJavascript("document.getElementById('srNextTrackBtn')?.click();", null);
            }
        }
    };

    private PictureInPictureParams buildSoundRoomPipParams(boolean autoEnter) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null;
        java.util.ArrayList<RemoteAction> actions = new java.util.ArrayList<>();
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);

        Intent prevIt = new Intent(ACTION_PIP_CTRL).setPackage(getPackageName()).putExtra("cmd", "prev");
        actions.add(new RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_media_previous), "前へ", "前の曲", PendingIntent.getBroadcast(this, 101, prevIt, flags)));

        Intent togIt = new Intent(ACTION_PIP_CTRL).setPackage(getPackageName()).putExtra("cmd", "toggle");
        actions.add(new RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_media_play), "再生/停止", "再生または一時停止", PendingIntent.getBroadcast(this, 102, togIt, flags)));

        Intent nextIt = new Intent(ACTION_PIP_CTRL).setPackage(getPackageName()).putExtra("cmd", "next");
        actions.add(new RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_media_next), "次へ", "次の曲", PendingIntent.getBroadcast(this, 103, nextIt, flags)));

        PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(16, 10))
                .setActions(actions);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter);
        }
        return builder.build();
    }

    public class NogaminBridge {
        @JavascriptInterface
        public void saveBase64File(String base64Data, String fileName, String mimeType) {
            try {
                String pure = base64Data.contains(",") ? base64Data.substring(base64Data.indexOf(",") + 1) : base64Data;
                byte[] bytes = Base64.decode(pure, Base64.DEFAULT);
                File dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (!dlDir.exists()) dlDir.mkdirs();
                String safeName = (fileName == null || fileName.trim().isEmpty()) ? ("nogamin_" + System.currentTimeMillis() + ".dat") : fileName.replaceAll("[^a-zA-Z0-9._-]", "_");
                File outFile = new File(dlDir, safeName);
                try (FileOutputStream fos = new FileOutputStream(outFile)) { fos.write(bytes); }
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "📥 ダウンロード保存完了: " + safeName, Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "⚠️ ファイル保存に失敗しました", Toast.LENGTH_SHORT).show());
            }
        }

        @JavascriptInterface
        public void shareImageAndText(String base64Image, String shareText) {
            try {
                Intent sendIntent = new Intent(Intent.ACTION_SEND);
                if (shareText != null && !shareText.isEmpty()) {
                    sendIntent.putExtra(Intent.EXTRA_TEXT, shareText);
                }
                if (base64Image != null && base64Image.contains(",")) {
                    String pure = base64Image.substring(base64Image.indexOf(",") + 1);
                    byte[] imgBytes = Base64.decode(pure, Base64.DEFAULT);
                    File shareDir = new File(getCacheDir(), "shared_images");
                    if (!shareDir.exists()) shareDir.mkdirs();
                    File imgFile = new File(shareDir, "nogamin_share_" + System.currentTimeMillis() + ".png");
                    try (FileOutputStream fos = new FileOutputStream(imgFile)) { fos.write(imgBytes); }
                    Uri contentUri = FileProvider.getUriForFile(MainActivity.this, "jp.pkrs.nogamin.fileprovider", imgFile);
                    sendIntent.setType("image/png");
                    sendIntent.putExtra(Intent.EXTRA_STREAM, contentUri);
                    sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } else {
                    sendIntent.setType("text/plain");
                }
                Intent chooser = Intent.createChooser(sendIntent, "シェア先を選択");
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(chooser);
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "⚠️ 共有画面を開けませんでした", Toast.LENGTH_SHORT).show());
            }
        }

        @JavascriptInterface
        public void vibrate(int durationMs) {
            try {
                long ms = Math.max(10L, Math.min(1000L, durationMs));
                Vibrator vib = null;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    VibratorManager vm = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                    if (vm != null) vib = vm.getDefaultVibrator();
                } else {
                    vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                }
                if (vib != null && vib.hasVibrator()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
                    } else {
                        vib.vibrate(ms);
                    }
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void copyText(String text) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && text != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Nogamin", text));
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void setMaxBrightness(boolean enable) {
            runOnUiThread(() -> {
                try {
                    WindowManager.LayoutParams lp = getWindow().getAttributes();
                    lp.screenBrightness = enable ? 1.0f : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                    getWindow().setAttributes(lp);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void setSoundRoomActive(boolean active) {
            runOnUiThread(() -> {
                isSoundRoomOpenForPip = active;
                if (active) requestGameAudioFocus();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    try {
                        PictureInPictureParams params = buildSoundRoomPipParams(active);
                        if (params != null) setPictureInPictureParams(params);
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public String consumeLaunchShortcut() {
            String out = pendingShortcutTarget != null ? pendingShortcutTarget : "";
            pendingShortcutTarget = "";
            return out;
        }

        @JavascriptInterface
        public String consumeSharedMedia() {
            String out = pendingSharedFileJson != null ? pendingSharedFileJson : "";
            pendingSharedFileJson = "";
            return out;
        }

        @JavascriptInterface
        public void updateSoundRoomMediaNotification(boolean active, String trackTitle, boolean isPlaying) {
            runOnUiThread(() -> {
                try {
                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm == null) return;
                    if (!active || !isSoundRoomOpenForPip) {
                        nm.cancel(8080);
                        return;
                    }
                    String chId = "nogamin_soundroom_media";
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        NotificationChannel ch = new NotificationChannel(chId, "サウンドルーム再生コントロール", NotificationManager.IMPORTANCE_LOW);
                        nm.createNotificationChannel(ch);
                    }
                    int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
                    PendingIntent prevPi = PendingIntent.getBroadcast(MainActivity.this, 101, new Intent(ACTION_PIP_CTRL).setPackage(getPackageName()).putExtra("cmd", "prev"), pFlags);
                    PendingIntent togPi = PendingIntent.getBroadcast(MainActivity.this, 102, new Intent(ACTION_PIP_CTRL).setPackage(getPackageName()).putExtra("cmd", "toggle"), pFlags);
                    PendingIntent nextPi = PendingIntent.getBroadcast(MainActivity.this, 103, new Intent(ACTION_PIP_CTRL).setPackage(getPackageName()).putExtra("cmd", "next"), pFlags);

                    android.app.Notification.Builder nb = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                            ? new android.app.Notification.Builder(MainActivity.this, chId)
                            : new android.app.Notification.Builder(MainActivity.this);
                    nb.setSmallIcon(android.R.drawable.ic_media_play)
                      .setContentTitle("🎵 NG-808ES サウンドルーム")
                      .setContentText(trackTitle != null ? trackTitle : "再生中")
                      .setOngoing(isPlaying)
                      .addAction(android.R.drawable.ic_media_previous, "前へ", prevPi)
                      .addAction(isPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play, isPlaying ? "一時停止" : "再生", togPi)
                      .addAction(android.R.drawable.ic_media_next, "次へ", nextPi);
                    nm.notify(8080, nb.build());
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public String getAppVersionInfo() {

            try {
                SharedPreferences prefs = getSharedPreferences("nogamin_ota", MODE_PRIVATE);
                String sig = prefs.getString("bundle_sig", "bundled");
                return "{\"verCode\":" + 15 + ",\"verName\":\"6.2.15\",\"otaSig\":\"" + sig.replace("\"", "") + "\"}";
            } catch (Exception e) {
                return "{\"verCode\":" + 15 + ",\"verName\":\"6.2.15\",\"otaSig\":\"\"}";
            }
        }

        @JavascriptInterface
        public void downloadAndInstallLatestApk(String customUrl) {
            final String dlUrl = (customUrl != null && customUrl.startsWith("http"))
                    ? customUrl
                    : "https://github.com/BA7mix/nogamin-alchemy-apk/releases/latest/download/NOGAGEN_latest.apk";
            runOnUiThread(() -> Toast.makeText(MainActivity.this, "📲 最新APKをダウンロード中...（完了後自動で開きます）", Toast.LENGTH_LONG).show());
            new Thread(() -> {
                try {
                    File updDir = new File(getCacheDir(), "apk_updates");
                    if (!updDir.exists()) updDir.mkdirs();
                    File apkFile = new File(updDir, "NOGAGEN_latest.apk");
                    HttpURLConnection conn = (HttpURLConnection) new URL(dlUrl).openConnection();
                    conn.setInstanceFollowRedirects(true);
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(60000);
                    try (InputStream in = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(apkFile)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                    runOnUiThread(() -> {
                        try {
                            Uri apkUri = FileProvider.getUriForFile(MainActivity.this, "jp.pkrs.nogamin.fileprovider", apkFile);
                            Intent installIntent = new Intent(Intent.ACTION_VIEW);
                            installIntent.setDataAndType(apkUri, "application/vnd.android.package-archive");
                            installIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(installIntent);
                        } catch (Exception ex) {
                            Intent browserIt = new Intent(Intent.ACTION_VIEW, Uri.parse(dlUrl));
                            browserIt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(browserIt);
                        }
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        Toast.makeText(MainActivity.this, "⚠️ 直接DLに失敗したためブラウザで開きます", Toast.LENGTH_SHORT).show();
                        try {
                            Intent browserIt = new Intent(Intent.ACTION_VIEW, Uri.parse(dlUrl));
                            browserIt.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(browserIt);
                        } catch (Exception ignored) {}
                    });
                }
            }).start();
        }

        @JavascriptInterface
        public void forceCheckOta() {
            runOnUiThread(() -> {
                Toast.makeText(MainActivity.this, "🔄 最新データの更新を確認中...", Toast.LENGTH_SHORT).show();
                checkAndDownloadOtaUpdate(new File(getFilesDir(), "www"));
            });
        }

        @JavascriptInterface
        public void scheduleNotifications(long delay9amSec, long delayStaminaSec) {
            runOnUiThread(() -> {
                try {
                    mainHandler.removeCallbacksAndMessages("NOGAMIN_NOTIFY");
                    if (delay9amSec > 0) {
                        mainHandler.postAtTime(() -> showLocalNotification("🌅 朝9:00 デイリーリセット！", "無料錬成・ログボ・曜日レイドが更新されました！"), "NOGAMIN_NOTIFY", android.os.SystemClock.uptimeMillis() + Math.min(delay9amSec * 1000L, 86400000L));
                    }
                    if (delayStaminaSec > 0) {
                        mainHandler.postAtTime(() -> showLocalNotification("⚡ ストーリースタミナ全回復！", "探索スタミナが100/100に回復しました！"), "NOGAMIN_NOTIFY", android.os.SystemClock.uptimeMillis() + Math.min(delayStaminaSec * 1000L, 43200000L));
                    }
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void cancelScheduledNotifications() {
            runOnUiThread(() -> {
                try { mainHandler.removeCallbacksAndMessages("NOGAMIN_NOTIFY"); } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void showLocalNotification(String title, String body) {
            runOnUiThread(() -> {
                try {
                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm == null) return;
                    String chId = "nogamin_general";
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        NotificationChannel ch = new NotificationChannel(chId, "のがみん ALCHEMY 通知", NotificationManager.IMPORTANCE_DEFAULT);
                        nm.createNotificationChannel(ch);
                    }
                    Intent launchIt = new Intent(MainActivity.this, MainActivity.class);
                    launchIt.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    int pFlags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_IMMUTABLE : 0);
                    PendingIntent pi = PendingIntent.getActivity(MainActivity.this, 201, launchIt, pFlags);

                    android.app.Notification.Builder nb = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                            ? new android.app.Notification.Builder(MainActivity.this, chId)
                            : new android.app.Notification.Builder(MainActivity.this);
                    nb.setSmallIcon(android.R.drawable.ic_dialog_info)
                      .setContentTitle(title != null ? title : "のがみん ALCHEMY VI")
                      .setContentText(body != null ? body : "")
                      .setContentIntent(pi)
                      .setAutoCancel(true);
                    nm.notify((int) (System.currentTimeMillis() & 0x7FFFFFFF), nb.build());
                } catch (Exception ignored) {}
            });
        }
    }

    private void requestGameAudioFocus() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            AudioManager.OnAudioFocusChangeListener listener = focusChange -> {
                if (webView == null) return;
                if (focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    webView.evaluateJavascript("if(typeof window.stopAllNogaminTestAudio==='function')window.stopAllNogaminTestAudio();", null);
                }
            };
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build();
                AudioFocusRequest req = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(listener)
                        .build();
                am.requestAudioFocus(req);
            } else {
                am.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
        } catch (Exception ignored) {}
    }

    private final ActivityResultLauncher<Intent> fileChooserLauncher = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (filePathCallback == null) return;
        Uri[] results = null;
        if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
            Intent data = result.getData();
            if (data.getClipData() != null) {
                int count = data.getClipData().getItemCount();
                results = new Uri[count];
                for (int i = 0; i < count; i++) results[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data.getData() != null) { results = new Uri[]{data.getData()}; }
        }
        filePathCallback.onReceiveValue(results);
        filePathCallback = null;
    });

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleIncomingIntent(getIntent());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);


        getWindow().setStatusBarColor(Color.parseColor("#070614"));
        getWindow().setNavigationBarColor(Color.parseColor("#070614"));
        applyImmersiveSystemBars();

        File wwwDir = new File(getFilesDir(), "www");
        ensureInitialAssetsCopied(wwwDir);
        final WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/www/", new WebViewAssetLoader.InternalStoragePathHandler(this, wwwDir))
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.parseColor("#070614"));
        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#070614"));
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            webView.setForceDarkAllowed(false);
        }
        rootLayout.addView(webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);
        ViewCompat.setOnApplyWindowInsetsListener(webView, (v, windowInsets) -> {
            Insets insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
            if (lp != null && (lp.leftMargin != insets.left || lp.topMargin != insets.top || lp.rightMargin != insets.right || lp.bottomMargin != insets.bottom)) {
                lp.leftMargin = insets.left; lp.topMargin = insets.top; lp.rightMargin = insets.right; lp.bottomMargin = insets.bottom;
                v.setLayoutParams(lp); v.requestLayout();
            }
            return WindowInsetsCompat.CONSUMED;
        });
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        IntentFilter pipFilter = new IntentFilter(ACTION_PIP_CTRL);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipControlReceiver, pipFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(pipControlReceiver, pipFilter);
        }
        webView.addJavascriptInterface(new NogaminBridge(), "NogaminAndroidBridge");
        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            try {
                if (url != null && (url.startsWith("data:") || url.startsWith("blob:"))) {
                    String guessName = URLUtil.guessFileName(url, contentDisposition, mimeType);
                    String js = "(async function(){try{var r=await fetch('" + url.replace("'", "\\'") + "');var b=await r.blob();var fr=new FileReader();fr.onload=function(){window.NogaminAndroidBridge.saveBase64File(fr.result,'" + guessName.replace("'", "\\'") + "','" + String.valueOf(mimeType).replace("'", "\\'") + "');};fr.readAsDataURL(b);}catch(e){}})();";
                    webView.evaluateJavascript(js, null);
                } else if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                    req.setMimeType(mimeType);
                    req.addRequestHeader("User-Agent", userAgent);
                    String fname = URLUtil.guessFileName(url, contentDisposition, mimeType);
                    req.setTitle(fname);
                    req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fname);
                    DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                    if (dm != null) dm.enqueue(req);
                    Toast.makeText(MainActivity.this, "📥 ダウンロードを開始しました: " + fname, Toast.LENGTH_SHORT).show();
                }
            } catch (Exception ignored) {
                Toast.makeText(MainActivity.this, "⚠️ ダウンロードを開始できませんでした", Toast.LENGTH_SHORT).show();
            }
        });
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true); s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false); s.setUserAgentString(s.getUserAgentString() + " NogaminAPK/6.2.15");
        s.setAllowFileAccess(false); s.setAllowContentAccess(true); s.setLoadWithOverviewMode(true); s.setUseWideViewPort(true);
        s.setSupportZoom(true); s.setBuiltInZoomControls(true); s.setDisplayZoomControls(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        webView.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) { return assetLoader.shouldInterceptRequest(request.getUrl()); }
            @Override public void onPageFinished(WebView view, String url) {
                applyImmersiveSystemBars();
                if (webView != null) {
                    ViewCompat.requestApplyInsets(webView);
                    String hookJs = "document.documentElement.classList.add('is-android-apk');" +
                        "(function(){var sr=document.getElementById('soundRoomModal');" +
                        "if(sr&&!sr.dataset.apkPipBound){sr.dataset.apkPipBound='1';" +
                        "var sync=function(){if(window.NogaminAndroidBridge&&window.NogaminAndroidBridge.setSoundRoomActive)window.NogaminAndroidBridge.setSoundRoomActive(sr.classList.contains('open'));};" +
                        "new MutationObserver(sync).observe(sr,{attributes:true,attributeFilter:['class']});sync();}})();";
                    webView.evaluateJavascript(hookJs, null);
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (!request.isForMainFrame()) return false;
                Uri uri = request.getUrl();
                String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase() : "";
                String host = uri.getHost() != null ? uri.getHost() : "";
                if (host.equals("appassets.androidplatform.net")) return false;
                if (host.endsWith("script.google.com") || host.endsWith("googleusercontent.com")) { view.loadUrl("https://appassets.androidplatform.net/www/index.html"); return true; }
                if (scheme.equals("http") || scheme.equals("https") || scheme.equals("mailto")) {
                    try { Intent intent = new Intent(Intent.ACTION_VIEW, uri); intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(intent); }
                    catch (Exception ignored) {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("URL", uri.toString()));
                        Toast.makeText(MainActivity.this, "📋 対応アプリがないためURLをコピーしました", Toast.LENGTH_LONG).show();
                    }
                }
                return true;
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customVideoView != null) { if (callback != null) callback.onCustomViewHidden(); return; }
                customVideoView = view; customViewCallback = callback;
                webView.setVisibility(View.GONE);
                rootLayout.addView(customVideoView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
            @Override public void onHideCustomView() {
                if (customVideoView == null) return;
                rootLayout.removeView(customVideoView); customVideoView = null;
                if (customViewCallback != null) { customViewCallback.onCustomViewHidden(); customViewCallback = null; }
                webView.setVisibility(View.VISIBLE);
            }
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = cb;
                Intent intent;
                try { intent = params.createIntent(); } catch (Exception e) { intent = new Intent(Intent.ACTION_GET_CONTENT); intent.addCategory(Intent.CATEGORY_OPENABLE); intent.setType("*/*"); }
                try { fileChooserLauncher.launch(intent); } catch (Exception e) { filePathCallback = null; return false; }
                return true;
            }
            @Override public boolean onJsAlert(WebView v, String u, String m, JsResult r) { new AlertDialog.Builder(MainActivity.this).setMessage(m).setPositiveButton("OK", (d, w) -> r.confirm()).setOnCancelListener(d -> r.cancel()).show(); return true; }
            @Override public boolean onJsConfirm(WebView v, String u, String m, JsResult r) { new AlertDialog.Builder(MainActivity.this).setMessage(m).setPositiveButton("OK", (d, w) -> r.confirm()).setNegativeButton("キャンセル", (d, w) -> r.cancel()).setOnCancelListener(d -> r.cancel()).show(); return true; }
            @Override public boolean onJsPrompt(WebView v, String u, String m, String def, JsPromptResult r) { r.cancel(); return true; }
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (customVideoView != null && webView != null) {
                    webView.getWebChromeClient().onHideCustomView();
                    return;
                }
                if (webView != null) {
                    String closeModalJs = "(function(){try{if(document.body&&(document.body.classList.contains('story-modal-active')||document.body.classList.contains('high-reach-active')))return 'LOCKED';var list=Array.from(document.querySelectorAll('.modal-overlay.open,.slide-modal-overlay.open')).filter(function(el){return el.id!=='storyModal'&&el.id!=='storyBattleModal'&&el.id!=='pvpArenaModal'&&el.id!=='raidBattleModal'&&el.id!=='rtBattleModal'&&el.id!=='arcadePlayPopup';});if(list.length>0){var top=list[list.length-1];var btn=top.querySelector('[id^=\"close\"],.btn-cancel,.shotengai-exit-btn');if(btn)btn.click();else top.classList.remove('open');return 'CLOSED';}return 'NONE';}catch(e){return 'NONE';}})();";
                    webView.evaluateJavascript(closeModalJs, res -> {
                        if (res != null && (res.contains("CLOSED") || res.contains("LOCKED"))) return;
                        long now = System.currentTimeMillis();
                        if (now - lastBackPressMs < 2000L) finish();
                        else { lastBackPressMs = now; Toast.makeText(MainActivity.this, "もう一度戻るを押すとアプリを終了します", Toast.LENGTH_SHORT).show(); }
                    });
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastBackPressMs < 2000L) finish();
                else { lastBackPressMs = now; Toast.makeText(MainActivity.this, "もう一度戻るを押すとアプリを終了します", Toast.LENGTH_SHORT).show(); }
            }
        });
        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        } else {
            webView.loadUrl("https://appassets.androidplatform.net/www/index.html");
        }
        checkAndDownloadOtaUpdate(wwwDir);
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && event.getRepeatCount() == 0) {
            volDownResetRunnable = () -> { getSharedPreferences("nogamin_ota", MODE_PRIVATE).edit().clear().apply(); File wwwDir = new File(getFilesDir(), "www"); ensureInitialAssetsCopied(wwwDir); Toast.makeText(MainActivity.this, "🔄 キャッシュを強制初期化して再起動します", Toast.LENGTH_LONG).show(); if (webView != null) webView.loadUrl("https://appassets.androidplatform.net/www/index.html"); };
            mainHandler.postDelayed(volDownResetRunnable, 3000L);
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override public boolean onKeyUp(int keyCode, KeyEvent event) { if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && volDownResetRunnable != null) { mainHandler.removeCallbacks(volDownResetRunnable); volDownResetRunnable = null; } return super.onKeyUp(keyCode, event); }
    private void ensureInitialAssetsCopied(File wwwDir) {
        if (!wwwDir.exists()) wwwDir.mkdirs();
        SharedPreferences prefs = getSharedPreferences("nogamin_ota", MODE_PRIVATE);
        int savedVer = prefs.getInt("apk_ver_code", 0); int curVer = 15;
        File idxFile = new File(wwwDir, "index.html");
        if (savedVer == curVer && idxFile.exists() && idxFile.length() > 1000) return;
        prefs.edit().putInt("apk_ver_code", curVer).remove("bundle_sig").apply();
        if (webView != null) {
            try { webView.clearCache(true); } catch (Exception ignored) {}
        }


        for (String name : new String[]{"index.html", "fishing_shader.html", "fishing_webgpu_pc.html", "Download.html"}) {
            try (InputStream in = getAssets().open(name); FileOutputStream out = new FileOutputStream(new File(wwwDir, name))) { byte[] buf = new byte[8192]; int len; while ((len = in.read(buf)) > 0) out.write(buf, 0, len); } catch (Exception ignored) {}
        }
    }
    private void checkAndDownloadOtaUpdate(File wwwDir) {
        new Thread(() -> {
            try {
                SharedPreferences prefs = getSharedPreferences("nogamin_ota", MODE_PRIVATE); String curSig = prefs.getString("bundle_sig", "");
                JSONObject reqBody = new JSONObject(); reqBody.put("fn", "getLatestAppBundle"); reqBody.put("args", new org.json.JSONArray().put(curSig));
                HttpURLConnection conn = (HttpURLConnection) new URL(GAS_URL).openConnection(); conn.setRequestMethod("POST"); conn.setInstanceFollowRedirects(true); conn.setConnectTimeout(15000); conn.setReadTimeout(30000); conn.setRequestProperty("Content-Type", "text/plain;charset=UTF-8"); conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream()) { os.write(reqBody.toString().getBytes(StandardCharsets.UTF_8)); }
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) { String line; while ((line = br.readLine()) != null) sb.append(line); }
                JSONObject root = new JSONObject(sb.toString()); if (!root.optBoolean("ok", false)) return;
                JSONObject res = root.getJSONObject("result"); if (res.optBoolean("unchanged", true)) return;
                String newSig = res.optString("sig", ""); String indexHtml = res.optString("indexHtml", ""); if (newSig.isEmpty() || indexHtml.length() < 10000) return;
                writeUtf8File(new File(wwwDir, "index.html"), indexHtml);
                String sp = res.optString("fishingShaderHtml", ""); if (!sp.isEmpty()) writeUtf8File(new File(wwwDir, "fishing_shader.html"), sp);
                String pc = res.optString("fishingWebgpuPcHtml", ""); if (!pc.isEmpty()) writeUtf8File(new File(wwwDir, "fishing_webgpu_pc.html"), pc);
                String dl = res.optString("downloadHtml", ""); if (!dl.isEmpty()) writeUtf8File(new File(wwwDir, "Download.html"), dl);
                prefs.edit().putString("bundle_sig", newSig).apply();
                runOnUiThread(() -> {
                    if (webView == null) return;
                    String checkSafeJs = "(function(){try{var bl=document.getElementById('alchemyBootLoader');if(bl&&!bl.classList.contains('is-hidden-completely'))return 'BUSY';if(typeof saveData!=='undefined'&&(!saveData.playerName||!saveData.playerName.trim()))return 'BUSY';if((typeof busy!=='undefined'&&busy)||(typeof isAutoRolling!=='undefined'&&isAutoRolling))return 'BUSY';if(document.body&&(document.body.classList.contains('story-modal-active')||document.body.classList.contains('high-reach-active')))return 'BUSY';if(document.querySelector('.modal-overlay.open'))return 'BUSY';return 'SAFE';}catch(e){return 'BUSY';}})();";
                    webView.evaluateJavascript(checkSafeJs, stateVal -> {
                        if (webView == null) return;
                        if (stateVal != null && stateVal.contains("SAFE")) { Toast.makeText(MainActivity.this, "✨ 最新データを取得しました！自動再起動します...", Toast.LENGTH_SHORT).show(); webView.postDelayed(() -> { if (webView != null) webView.loadUrl("https://appassets.androidplatform.net/www/index.html"); }, 650L); }
                        else { Toast.makeText(MainActivity.this, "✨ 最新データを取得しました（現在の操作後にリロードで反映）", Toast.LENGTH_LONG).show(); webView.evaluateJavascript("document.getElementById('forceReloadModal')?.classList.add('open');", null); }
                    });

                });
            } catch (Exception ignored) {}

        }).start();
    }
    private void writeUtf8File(File target, String text) throws Exception { try (FileOutputStream fos = new FileOutputStream(target)) { fos.write(text.getBytes(StandardCharsets.UTF_8)); } }
    private void applyImmersiveSystemBars() { WindowCompat.setDecorFitsSystemWindows(getWindow(), false); WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView()); if (c != null) { c.hide(WindowInsetsCompat.Type.statusBars()); c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); } }
    @Override public void onConfigurationChanged(Configuration newConfig) { super.onConfigurationChanged(newConfig); applyImmersiveSystemBars(); if (webView != null) { ViewCompat.requestApplyInsets(webView); webView.postDelayed(() -> { if (webView != null) ViewCompat.requestApplyInsets(webView); }, 150L); webView.postDelayed(() -> { if (webView != null) ViewCompat.requestApplyInsets(webView); }, 400L); } }
    @Override public void onWindowFocusChanged(boolean h) { super.onWindowFocusChanged(h); if (h) applyImmersiveSystemBars(); }
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && webView != null) {
            if (isSoundRoomOpenForPip) {
                try {
                    PictureInPictureParams params = buildSoundRoomPipParams(true);
                    if (params != null) enterPictureInPictureMode(params);
                } catch (Exception ignored) {}
                return;
            }
            webView.evaluateJavascript("(function(){var sr=document.getElementById('soundRoomModal');return (sr&&sr.classList.contains('open'))?'1':'0';})();", val -> {
                if (val != null && val.contains("1")) {
                    try {
                        PictureInPictureParams params = buildSoundRoomPipParams(true);
                        if (params != null) enterPictureInPictureMode(params);
                    } catch (Exception ignored) {}
                }
            });
        }
    }
    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (webView != null) {
            if (isInPictureInPictureMode) {
                webView.evaluateJavascript("document.body.classList.add('is-apk-pip-mode');", null);
            } else {
                webView.evaluateJavascript("document.body.classList.remove('is-apk-pip-mode');", null);
                applyImmersiveSystemBars();
                ViewCompat.requestApplyInsets(webView);
            }
        }
    }
    @Override protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); if (webView != null) webView.saveState(o); }
    @Override protected void onPause() {
        try { CookieManager.getInstance().flush(); } catch (Exception ignored) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode()) {
            super.onPause();
            return;
        }
        if (webView != null) webView.onPause();
        super.onPause();
    }
    @Override protected void onResume() { super.onResume(); if (webView != null) webView.onResume(); }
    @Override protected void onDestroy() {
        try { unregisterReceiver(pipControlReceiver); } catch (Exception ignored) {}
        if (webView != null) {
            try { webView.destroy(); } catch (Exception ignored) {}
            webView = null;
        }
        super.onDestroy();
    }
}