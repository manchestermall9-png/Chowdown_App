private boolean isLocalServerListening() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 8080), 300);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void launchPosApp() {
        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String targetUrl = (request != null && request.getUrl() != null)
                        ? request.getUrl().toString()
                        : "";
                return handleExternalUrl(targetUrl);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleExternalUrl(url);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                String failingUrl = (request != null && request.getUrl() != null)
                        ? request.getUrl().toString()
                        : "";
                if (handleExternalUrl(failingUrl)) {
                    return;
                }
                super.onReceivedError(view, request, error);
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
        setContentView(webView);

        startPythonServer();
    }

    private void startPythonServer() {
        new Thread(() -> {
            try {
                if (!Python.isStarted()) {
                    Python.start(new AndroidPlatform(this));
                }
                Python py = Python.getInstance();
                PyObject osModule = py.getModule("os");
                PyObject environ = osModule.get("environ");
                environ.callAttr("__setitem__", "POS_DATA_DIR", dataDir.getAbsolutePath());
                environ.callAttr("__setitem__", "POS_APP_VERSION", "v" + BuildConfig.VERSION_NAME);
                environ.callAttr("__setitem__", "POS_DEVICE_ID", getChowdownDeviceId());
                environ.callAttr("__setitem__", "POS_LICENSE_PEPPER", BuildConfig.LICENSE_PEPPER);

                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                int periodDays = prefs.getInt(KEY_PERIOD_DAYS, 30);
                String expiresAt = prefs.getString(KEY_EXPIRES_AT, "");
                if (periodDays > 0) {
                    environ.callAttr("__setitem__", "POS_PERIOD_DAYS", String.valueOf(periodDays));
                }
                if (expiresAt != null && !expiresAt.isEmpty()) {
                    environ.callAttr("__setitem__", "POS_EXPIRY_DATE", expiresAt);
                }

                if (!isLocalServerListening()) {
                    new Thread(() -> {
                        try {
                            PyObject serverMod = py.getModule("pos_server");
                            serverMod.callAttr("start_server");
                        } catch (Exception e) {
                            e.printStackTrace();
                        }
                    }, "ChowdownHttpServer").start();
                }

                for (int i = 0; i < 40; i++) {
                    if (isLocalServerListening()) {
                        break;
                    }
                    Thread.sleep(250);
                }

                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed() && webView != null) {
                        webView.loadUrl("http://127.0.0.1:8080/");
                    }
                });
            } catch (Exception e) {
                e.printStackTrace();
            }
        }, "ChowdownPyInit").start();
    }
