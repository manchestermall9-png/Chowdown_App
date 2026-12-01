private boolean handleExternalUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.US);
        boolean isExternalAppUrl = lower.startsWith("whatsapp://")
                || lower.startsWith("https://wa.me/")
                || lower.startsWith("http://wa.me/")
                || lower.startsWith("https://api.whatsapp.com/")
                || lower.startsWith("rawbt:");

        if (!isExternalAppUrl) {
            return false;
        }

        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            String msg = lower.startsWith("rawbt:")
                    ? "RawBT is not installed on this device."
                    : "WhatsApp is not installed on this device.";
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        }
        return true;
    }

    private void launchPosApp() {
        startPythonServer();

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                String targetUrl = request != null && request.getUrl() != null ? request.getUrl().toString() : "";
                return handleExternalUrl(targetUrl);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleExternalUrl(url);
            }

            @Override
            public void onReceivedError(WebView view, android.webkit.WebResourceRequest request, android.webkit.WebResourceError error) {
                String failingUrl = request != null && request.getUrl() != null ? request.getUrl().toString() : "";
                if (handleExternalUrl(failingUrl)) {
                    return;
                }
                super.onReceivedError(view, request, error);
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
        setContentView(webView);

        webView.postDelayed(() -> webView.loadUrl("http://127.0.0.1:8080/"), 900);
    }
