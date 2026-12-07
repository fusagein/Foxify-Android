package app.foxify.vpn.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import app.foxify.vpn.network.FirefoxAccountsClient
import app.foxify.vpn.network.FxACrypto
import app.foxify.vpn.ui.AuthSheetStep
import app.foxify.vpn.ui.AuthUiState
import app.foxify.vpn.ui.components.TablerIcon
import app.foxify.vpn.ui.components.TablerIcons
import app.foxify.vpn.ui.i18n.FoxifyStrings
import app.foxify.vpn.ui.theme.FoxifyColors
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

private const val WEBCHANNEL_HOOK_JS = """
(function() {
  if (window.__foxifyHooked) return;
  window.__foxifyHooked = true;
  function sendToContent(id, command, messageId, data) {
    window.dispatchEvent(new CustomEvent('WebChannelMessageToContent', {
      detail: { id: id, message: { command: command, messageId: messageId, data: data } }
    }));
  }
  window.addEventListener('WebChannelMessageToChrome', function(e) {
    var detail = e.detail;
    if (typeof detail === 'string') {
      try { detail = JSON.parse(detail); } catch (_) { return; }
    }
    var id = (detail && detail.id) || 'account_updates';
    var msg = (detail && detail.message) || {};
    var cmd = msg.command || '';
    var msgId = msg.messageId || '';
    try {
      if (window.FoxifyBridge) {
        window.FoxifyBridge.onWebChannelMessage(JSON.stringify(detail));
      }
    } catch (_) {}
    if (cmd === 'fxaccounts:fxa_status') {
      sendToContent(id, cmd, msgId, {
        signedInUser: null,
        clientAsyncCapabilities: { choose_what_to_sync: true, multiService: true },
        capabilities: { engines: [], pairing: false, multiService: true }
      });
    } else if (cmd === 'fxaccounts:can_link_account') {
      sendToContent(id, cmd, msgId, { ok: true });
    } else if (cmd === 'fxaccounts:login' || cmd === 'fxaccounts:oauth_login') {
      sendToContent(id, cmd, msgId, { ok: true });
    }
  }, true);
})();
"""

private const val AUTO_CLICK_GOOGLE_JS = """
(function() {
  if (window.__foxifyGoogleClicked) return;
  if (!/accounts\.firefox\.com$/i.test(window.location.hostname || '')) return;
  if ((window.location.href || '').indexOf('_fs-ch-') !== -1) return;
  if ((window.location.pathname || '').indexOf('/oauth/success/') !== -1) return;
  if ((window.location.pathname || '').indexOf('/post_verify/') !== -1) return;
  function findGoogleButton() {
    var direct = document.querySelector(
      'button[data-provider="google"], button[name="provider"][value="google"], form[action*="google"] button'
    );
    if (direct) return direct;
    var providerInputs = document.querySelectorAll('form input[name="provider"][value="google"]');
    for (var j = 0; j < providerInputs.length; j++) {
      var form = providerInputs[j].form;
      if (form) {
        var submitBtn = form.querySelector('button[type="submit"], button');
        if (submitBtn) return submitBtn;
      }
    }
    var btns = document.querySelectorAll('button, a[role="button"]');
    for (var i = 0; i < btns.length; i++) {
      var txt = (btns[i].innerText || btns[i].textContent || '').trim().toLowerCase();
      var aria = (btns[i].getAttribute('aria-label') || '').trim().toLowerCase();
      if (txt.indexOf('google') !== -1 || aria.indexOf('google') !== -1) {
        return btns[i];
      }
    }
    return null;
  }
  function tryClick() {
    if (window.__foxifyGoogleClicked) return true;
    var btn = findGoogleButton();
    if (btn && !btn.disabled) {
      window.__foxifyGoogleClicked = true;
      btn.click();
      return true;
    }
    return false;
  }
  if (tryClick()) return;
  var observer = new MutationObserver(function() {
    if (tryClick()) {
      observer.disconnect();
    }
  });
  if (document.documentElement) {
    observer.observe(document.documentElement, { childList: true, subtree: true });
  }
  setTimeout(function() { observer.disconnect(); }, 10000);
})();
"""

private fun cleanChromeMobileUserAgent(defaultUa: String): String =
    defaultUa
        .replace("; wv)", ")")
        .replace("; wv;", ";")
        .replace(Regex("""\bVersion/\d+(?:\.\d+)*\s*"""), "")
        .replace(Regex("""\s{2,}"""), " ")
        .trim()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountSignInSheet(
    authUi: AuthUiState,
    strings: FoxifyStrings,
    onDismiss: () -> Unit,
    onOpenGmailSignIn: () -> Unit,
    onOpenBrowserSignIn: () -> Unit,
    onBackToCredentials: () -> Unit,
    onSubmitBrowserOAuthCode: (
        code: String,
        returnedState: String,
        expectedState: String,
        codeVerifier: String,
        emailHint: String
    ) -> Unit,
    onSubmitBrowserSession: (sessionToken: String, emailHint: String) -> Unit,
    onSubmitCredentials: (email: String, password: String) -> Unit,
    onSubmitCode: (code: String) -> Unit,
    onResendEmailCode: () -> Unit
) {
    if (authUi.step == AuthSheetStep.HIDDEN) return

    if (authUi.step == AuthSheetStep.BROWSER_WEBVIEW) {
        BrowserSignInDialog(
            busy = authUi.busy,
            autoGoogle = authUi.autoGoogleMode,
            strings = strings,
            onBack = onBackToCredentials,
            onDismiss = onDismiss,
            onOAuthCodeCaptured = onSubmitBrowserOAuthCode,
            onSessionCaptured = onSubmitBrowserSession
        )
        return
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var email by remember(authUi.step) { mutableStateOf(authUi.emailInput) }
    var password by remember(authUi.step) { mutableStateOf("") }
    var code by remember(authUi.step) { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = { if (!authUi.busy) onDismiss() },
        sheetState = sheetState,
        containerColor = FoxifyColors.BgSurface,
        contentColor = FoxifyColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 22.dp, vertical = 8.dp)
        ) {
            when (authUi.step) {
                AuthSheetStep.CREDENTIALS -> {
                    Text(
                        text = strings.signInSheetTitle,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = strings.signInSheetSub,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(14.dp))

                    Button(
                        onClick = onOpenGmailSignIn,
                        enabled = !authUi.busy,
                        colors = ButtonDefaults.buttonColors(containerColor = FoxifyColors.Accent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                    ) {
                        TablerIcon(
                            icon = TablerIcons.BrandGoogle,
                            tint = FoxifyColors.TextPrimary,
                            size = 18.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = strings.continueWithGmailBtn,
                            color = FoxifyColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedButton(
                        onClick = onOpenBrowserSignIn,
                        enabled = !authUi.busy,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                    ) {
                        TablerIcon(
                            icon = TablerIcons.World,
                            tint = FoxifyColors.TextPrimary,
                            size = 18.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = strings.browserSignInBtn,
                            color = FoxifyColors.TextPrimary,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HorizontalDivider(
                            modifier = Modifier.weight(1f),
                            color = FoxifyColors.BorderSubtle
                        )
                        Text(
                            text = strings.orCredentialsDivider,
                            style = MaterialTheme.typography.labelMedium.copy(color = FoxifyColors.TextMuted)
                        )
                        HorizontalDivider(
                            modifier = Modifier.weight(1f),
                            color = FoxifyColors.BorderSubtle
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text(strings.emailLabel) },
                        leadingIcon = {
                            TablerIcon(
                                icon = TablerIcons.Mail,
                                tint = FoxifyColors.TextSecondary,
                                size = 18.dp
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        colors = foxifyFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(strings.passwordLabel) },
                        leadingIcon = {
                            TablerIcon(
                                icon = TablerIcons.Lock,
                                tint = FoxifyColors.TextSecondary,
                                size = 18.dp
                            )
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        colors = foxifyFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    AuthMessages(authUi)

                    Spacer(modifier = Modifier.height(16.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            enabled = !authUi.busy,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(strings.cancelBtn, color = FoxifyColors.TextSecondary)
                        }
                        Button(
                            onClick = { onSubmitCredentials(email, password) },
                            enabled = !authUi.busy && email.isNotBlank() && password.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(containerColor = FoxifyColors.BgElevated),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = if (authUi.busy) "…" else strings.continueBtn,
                                color = FoxifyColors.TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                AuthSheetStep.EMAIL_CODE, AuthSheetStep.TOTP_CODE -> {
                    val isTotp = authUi.step == AuthSheetStep.TOTP_CODE
                    Text(
                        text = if (isTotp) strings.totpCodeTitle else strings.emailCodeTitle,
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = if (isTotp) strings.totpCodeDesc else strings.emailCodeDesc,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(16.dp))

                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it.filter { ch -> ch.isDigit() }.take(8) },
                        label = { Text(strings.verificationCodeLabel) },
                        leadingIcon = {
                            TablerIcon(
                                icon = TablerIcons.Key,
                                tint = FoxifyColors.TextSecondary,
                                size = 18.dp
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = foxifyFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (!isTotp) {
                        TextButton(
                            onClick = onResendEmailCode,
                            enabled = !authUi.busy
                        ) {
                            Text(strings.resendCodeBtn, color = FoxifyColors.Accent)
                        }
                    }

                    AuthMessages(authUi)

                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            enabled = !authUi.busy,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(strings.cancelBtn, color = FoxifyColors.TextSecondary)
                        }
                        Button(
                            onClick = { onSubmitCode(code) },
                            enabled = !authUi.busy && code.length >= 6,
                            colors = ButtonDefaults.buttonColors(containerColor = FoxifyColors.Accent),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = if (authUi.busy) "…" else strings.verifyBtn,
                                color = FoxifyColors.TextPrimary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                AuthSheetStep.HIDDEN, AuthSheetStep.BROWSER_WEBVIEW -> Unit
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun BrowserSignInDialog(
    busy: Boolean,
    autoGoogle: Boolean,
    strings: FoxifyStrings,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
    onOAuthCodeCaptured: (
        code: String,
        returnedState: String,
        expectedState: String,
        codeVerifier: String,
        emailHint: String
    ) -> Unit,
    onSessionCaptured: (sessionToken: String, emailHint: String) -> Unit
) {
    var progress by remember { mutableIntStateOf(15) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val pkce = remember { FxACrypto.generatePkcePair() }
    val authUrl = remember(pkce) { FirefoxAccountsClient.buildBrowserAuthUrl(pkce) }
    val authCaptured = remember { AtomicBoolean(false) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
            }
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(FoxifyColors.Bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(FoxifyColors.BgSurface)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { if (!busy) onBack() }, enabled = !busy) {
                    TablerIcon(
                        icon = TablerIcons.ChevronLeft,
                        tint = FoxifyColors.TextPrimary,
                        size = 22.dp
                    )
                }
                Text(
                    text = if (autoGoogle) strings.googleSignInTitle else strings.browserSignInTitle,
                    style = MaterialTheme.typography.titleMedium.copy(
                        color = FoxifyColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    ),
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { if (!busy) onDismiss() }, enabled = !busy) {
                    TablerIcon(
                        icon = TablerIcons.X,
                        tint = FoxifyColors.TextSecondary,
                        size = 20.dp
                    )
                }
            }

            if (progress < 100) {
                LinearProgressIndicator(
                    progress = { (progress / 100f).coerceIn(0.05f, 1f) },
                    color = FoxifyColors.Accent,
                    trackColor = FoxifyColors.BgElevated,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        val chromeUa = runCatching {
                            cleanChromeMobileUserAgent(WebSettings.getDefaultUserAgent(ctx))
                        }.getOrNull()

                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.setSupportMultipleWindows(true)
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            if (!chromeUa.isNullOrBlank()) {
                                settings.userAgentString = chromeUa
                            }
                            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                                runCatching {
                                    WebSettingsCompat.setRequestedWithHeaderOriginAllowList(
                                        settings,
                                        emptySet()
                                    )
                                }
                            }
                            cookieManager.setAcceptThirdPartyCookies(this, true)

                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onWebChannelMessage(rawJson: String) {
                                        runCatching {
                                            val detail = JSONObject(rawJson)
                                            val message = detail.optJSONObject("message") ?: return
                                            val cmd = message.optString("command", "")
                                            val data = message.optJSONObject("data") ?: return
                                            if (cmd == "fxaccounts:oauth_login") {
                                                val code = data.optString("code", "").trim()
                                                val state = data.optString("state", "").trim()
                                                val emailHint = data.optString("email", "").trim()
                                                if (code.isNotEmpty() && authCaptured.compareAndSet(false, true)) {
                                                    runCatching { cookieManager.flush() }
                                                    mainHandler.post {
                                                        onOAuthCodeCaptured(
                                                            code,
                                                            state,
                                                            pkce.state,
                                                            pkce.verifier,
                                                            emailHint
                                                        )
                                                    }
                                                }
                                            } else if (cmd == "fxaccounts:login") {
                                                val sessionToken = data.optString("sessionToken", "").trim()
                                                val emailHint = data.optString("email", "").trim()
                                                if (sessionToken.length == 64 &&
                                                    authCaptured.compareAndSet(false, true)
                                                ) {
                                                    runCatching { cookieManager.flush() }
                                                    mainHandler.post {
                                                        onSessionCaptured(sessionToken, emailHint)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                },
                                "FoxifyBridge"
                            )

                            val mainWebView = this
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    progress = newProgress
                                }

                                override fun onCreateWindow(
                                    view: WebView?,
                                    isDialog: Boolean,
                                    isUserGesture: Boolean,
                                    resultMsg: Message?
                                ): Boolean {
                                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                    val popup = WebView(ctx).apply {
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                v: WebView?,
                                                req: WebResourceRequest?
                                            ): Boolean {
                                                val target = req?.url?.toString().orEmpty()
                                                if (target.startsWith("https://") || target.startsWith("http://")) {
                                                    mainWebView.loadUrl(target)
                                                }
                                                runCatching { destroy() }
                                                return true
                                            }
                                        }
                                    }
                                    transport.webView = popup
                                    resultMsg.sendToTarget()
                                    return true
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                private fun maybeCaptureSuccessRedirect(rawUrl: String?): Boolean {
                                    if (rawUrl.isNullOrBlank()) return false
                                    val uri = runCatching { android.net.Uri.parse(rawUrl) }.getOrNull() ?: return false
                                    if (!uri.scheme.equals("https", ignoreCase = true) ||
                                        !uri.host.equals("accounts.firefox.com", ignoreCase = true) ||
                                        uri.path?.startsWith("/oauth/success/") != true
                                    ) {
                                        return false
                                    }
                                    if (!uri.getQueryParameter("error").isNullOrBlank()) {
                                        return false
                                    }
                                    val code = uri.getQueryParameter("code").orEmpty().trim()
                                    val state = uri.getQueryParameter("state").orEmpty().trim()
                                    if (code.isNotEmpty() && authCaptured.compareAndSet(false, true)) {
                                        runCatching { cookieManager.flush() }
                                        mainHandler.post {
                                            onOAuthCodeCaptured(code, state, pkce.state, pkce.verifier, "")
                                        }
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    if (maybeCaptureSuccessRedirect(url)) {
                                        view?.stopLoading()
                                        return
                                    }
                                    view?.evaluateJavascript(WEBCHANNEL_HOOK_JS, null)
                                }

                                override fun doUpdateVisitedHistory(
                                    view: WebView?,
                                    url: String?,
                                    isReload: Boolean
                                ) {
                                    super.doUpdateVisitedHistory(view, url, isReload)
                                    maybeCaptureSuccessRedirect(url)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (maybeCaptureSuccessRedirect(url)) return
                                    view?.evaluateJavascript(WEBCHANNEL_HOOK_JS, null)
                                    if (autoGoogle &&
                                        url?.contains("accounts.firefox.com") == true &&
                                        !url.contains("_fs-ch-") &&
                                        !url.contains("/oauth/success/")
                                    ) {
                                        view?.evaluateJavascript(AUTO_CLICK_GOOGLE_JS, null)
                                    }
                                    runCatching { cookieManager.flush() }
                                }

                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val uri = request?.url ?: return false
                                    val scheme = uri.scheme?.lowercase() ?: ""
                                    if (scheme != "https" && scheme != "http") {
                                        return true
                                    }
                                    if (maybeCaptureSuccessRedirect(uri.toString())) {
                                        return true
                                    }
                                    return false
                                }
                            }

                            loadUrl(authUrl)
                            webViewRef = this
                        }
                    }
                )

                if (busy) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(FoxifyColors.Bg.copy(alpha = 0.84f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = FoxifyColors.Accent,
                                modifier = Modifier.size(36.dp)
                            )
                            Text(
                                text = strings.browserCompletingMsg,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    color = FoxifyColors.TextPrimary,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InteractiveVerificationDialog(
    url: String?,
    strings: FoxifyStrings,
    onDismiss: () -> Unit,
    onComplete: () -> Unit
) {
    if (url.isNullOrBlank()) return

    var progress by remember { mutableIntStateOf(15) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var sawChallenge by remember { mutableStateOf(false) }
    val completedOnce = remember { AtomicBoolean(false) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
            }
        }
    }

    fun finishSuccess() {
        if (completedOnce.compareAndSet(false, true)) {
            runCatching { CookieManager.getInstance().flush() }
            onComplete()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(FoxifyColors.Bg)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(FoxifyColors.BgSurface)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    TablerIcon(
                        icon = TablerIcons.X,
                        tint = FoxifyColors.TextSecondary,
                        size = 20.dp
                    )
                }
                Text(
                    text = strings.verifySheetTitle,
                    style = MaterialTheme.typography.titleMedium.copy(
                        color = FoxifyColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    ),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { finishSuccess() },
                    colors = ButtonDefaults.buttonColors(containerColor = FoxifyColors.Accent),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.padding(end = 6.dp)
                ) {
                    Text(
                        text = strings.verifyDoneBtn,
                        color = FoxifyColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Text(
                text = strings.verifySheetHint,
                style = MaterialTheme.typography.bodySmall.copy(color = FoxifyColors.TextSecondary),
                modifier = Modifier
                    .fillMaxWidth()
                    .background(FoxifyColors.BgElevated)
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            )

            if (progress < 100) {
                LinearProgressIndicator(
                    progress = { (progress / 100f).coerceIn(0.05f, 1f) },
                    color = FoxifyColors.Accent,
                    trackColor = FoxifyColors.BgElevated,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            // Native Chromium UA (NO spoofing!) so Fastly CAPTCHA/Turnstile passes cleanly
                            cookieManager.setAcceptThirdPartyCookies(this, true)

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    progress = newProgress
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                                    if (pageUrl?.contains("_fs-ch-") == true) {
                                        sawChallenge = true
                                    }
                                }

                                override fun onPageFinished(view: WebView?, pageUrl: String?) {
                                    val viewRef = view ?: return
                                    runCatching { cookieManager.flush() }
                                    mainHandler.postDelayed(
                                        {
                                            runCatching {
                                                viewRef.evaluateJavascript(
                                                    "(function(){ return (document.title || '') + '\\n' + (document.documentElement ? document.documentElement.innerHTML.slice(0,4096) : ''); })()"
                                                ) { raw ->
                                                    val clean = raw.orEmpty()
                                                    val stillChallenge = pageUrl?.contains("_fs-ch-") == true ||
                                                        clean.contains("Client Challenge", ignoreCase = true) ||
                                                        clean.contains("_fs-ch-", ignoreCase = true)
                                                    if (stillChallenge) {
                                                        sawChallenge = true
                                                    } else if (sawChallenge) {
                                                        val cookies = runCatching { cookieManager.getCookie(pageUrl) }
                                                            .getOrNull().orEmpty()
                                                        if (cookies.isNotBlank()) {
                                                            mainHandler.postDelayed({ finishSuccess() }, 450L)
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        350L
                                    )
                                }

                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase() ?: ""
                                    return scheme != "https" && scheme != "http"
                                }
                            }

                            loadUrl(url)
                            webViewRef = this
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun AuthMessages(authUi: AuthUiState) {
    if (!authUi.errorMessage.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(FoxifyColors.DangerSubtle)
                .border(1.dp, FoxifyColors.Danger.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                .padding(10.dp)
        ) {
            Text(
                text = authUi.errorMessage.trimEnd('.'),
                style = MaterialTheme.typography.bodyMedium.copy(color = FoxifyColors.Danger)
            )
        }
    }
    if (!authUi.infoMessage.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = authUi.infoMessage.trimEnd('.'),
            style = MaterialTheme.typography.bodyMedium.copy(color = FoxifyColors.Success)
        )
    }
}

@Composable
private fun foxifyFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = FoxifyColors.TextPrimary,
    unfocusedTextColor = FoxifyColors.TextPrimary,
    focusedBorderColor = FoxifyColors.Accent,
    unfocusedBorderColor = FoxifyColors.BorderStrong,
    focusedLabelColor = FoxifyColors.Accent,
    unfocusedLabelColor = FoxifyColors.TextSecondary,
    cursorColor = FoxifyColors.Accent
)
