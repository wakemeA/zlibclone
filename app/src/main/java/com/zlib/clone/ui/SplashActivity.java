package com.zlib.clone.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

import com.zlib.clone.data.Prefs;
import com.zlib.clone.data.Task;
import com.zlib.clone.net.Api;
import com.zlib.clone.net.Hosts;

import java.util.List;
import com.zlib.clone.R;

/**
 * 启动页：探活服务器（先试上次的 host，再逐个内置域名），成功后按登录态分流；
 * 全部失败时提供重试与「手动设置服务器地址」。
 */
public class SplashActivity extends Activity {


    private ProgressBar progressBar;
    private TextView statusView;
    private View errorBox;
    private TextView errorView;
    private EditText serverInput;
    private View retryButton;
    private View manualButton;

    private boolean probing = false;
    private boolean navigated = false;
    private int mirrorFillIndex = 0;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(Ui.wrapThemeContext(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.init(this);
        setContentView(R.layout.activity_splash);

        progressBar = (ProgressBar) findViewById(R.id.pb_splash);
        statusView = (TextView) findViewById(R.id.tv_splash_status);
        errorBox = findViewById(R.id.ll_splash_error);
        errorView = (TextView) findViewById(R.id.tv_splash_error);
        serverInput = (EditText) findViewById(R.id.et_splash_server);
        retryButton = findViewById(R.id.btn_splash_retry);
        manualButton = findViewById(R.id.btn_splash_manual);
        View fillMirrorButton = findViewById(R.id.btn_splash_fill_mirror);

        if (serverInput != null) {
            serverInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
                @Override
                public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                    if (actionId == EditorInfo.IME_ACTION_DONE
                            || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            && event.getAction() == KeyEvent.ACTION_DOWN)) {
                        manualProbe();
                        return true;
                    }
                    return false;
                }
            });
        }
        if (fillMirrorButton != null) {
            fillMirrorButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    List<String> candidates = Hosts.startupCandidates();
                    if (candidates.isEmpty() || serverInput == null) {
                        return;
                    }
                    String next = candidates.get(mirrorFillIndex % candidates.size());
                    mirrorFillIndex++;
                    serverInput.setText(next);
                    serverInput.setSelection(next.length());
                }
            });
        }

        retryButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startProbe();
            }
        });
        manualButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                manualProbe();
            }
        });

        startProbe();
    }

    private void startProbe() {
        if (probing || navigated) {
            return;
        }
        probing = true;
        showLoading();

        // 候选 = 上次成功的地址 → 官方域名列表缓存 → 内置域名（Hosts 内部按 host 去重）。
        final List<String> candidates = Hosts.startupCandidates();
        try {
            statusView.setText(getString(R.string.splash_probing,
                    Integer.valueOf(candidates.size())));
        } catch (Throwable ignored) {
            // 文案设置失败不影响探活。
        }

        Task.run(new Task.Job<String>() {
            @Override
            public String run() throws Exception {
                // 并行探活 + 书库级校验；总预算 15s，深度校验全失败时回落到仅探活通过的地址。
                String base = Hosts.probeFirst(candidates, Hosts.STARTUP_BUDGET_MS);
                if (base != null && base.length() > 0) {
                    try {
                        Api.get().setBase(base);
                    } catch (Throwable ignored) {
                        // 写 Prefs 失败不影响本次使用。
                    }
                    // 启动成功后异步刷新官方域名列表，供下次启动/故障切换优先使用。
                    try {
                        Hosts.refreshDynamicAsync();
                    } catch (Throwable ignored) {
                        // 静默失败。
                    }
                }
                return base;
            }
        }, new Task.Ok<String>() {
            @Override
            public void ok(String base) {
                probing = false;
                if (isFinishing() || navigated) {
                    return;
                }
                if (base == null || base.length() == 0) {
                    showError();
                } else {
                    goNext();
                }
            }
        }, new Task.Err() {
            @Override
            public void err(Exception e) {
                probing = false;
                if (isFinishing()) {
                    return;
                }
                showError();
            }
        });
    }

    private void manualProbe() {
        final String raw = serverInput.getText() == null ? "" : serverInput.getText().toString().trim();
        if (raw.length() == 0) {
            Ui.toast(this, "请填写服务器地址");
            return;
        }
        if (probing || navigated) {
            return;
        }
        probing = true;
        showLoading();

        Task.run(new Task.Job<String>() {
            @Override
            public String run() throws Exception {
                String base = null;
                try {
                    base = Api.get().probeHost(raw);
                } catch (Throwable ignored) {
                    base = null;
                }
                if (base != null && base.length() > 0) {
                    try {
                        Api.get().setBase(base);
                    } catch (Throwable ignored) {
                        // 忽略写 Prefs 失败。
                    }
                }
                return base;
            }
        }, new Task.Ok<String>() {
            @Override
            public void ok(String base) {
                probing = false;
                if (isFinishing() || navigated) {
                    return;
                }
                if (base == null || base.length() == 0) {
                    Ui.toast(SplashActivity.this, "该地址不可用，请换一个试试");
                    showError();
                } else {
                    goNext();
                }
            }
        }, new Task.Err() {
            @Override
            public void err(Exception e) {
                probing = false;
                if (isFinishing()) {
                    return;
                }
                Ui.toast(SplashActivity.this, Ui.errorText(e));
                showError();
            }
        });
    }

    private void goNext() {
        if (navigated || isFinishing()) {
            return;
        }
        navigated = true;
        boolean loggedIn;
        try {
            loggedIn = Prefs.isLoggedIn();
        } catch (Throwable t) {
            loggedIn = false;
        }
        Intent intent;
        if (loggedIn) {
            intent = new Intent(this, MainActivity.class);
        } else {
            intent = new Intent(this, LoginActivity.class);
        }
        startActivity(intent);
        finish();
    }

    private void showLoading() {
        Ui.display(progressBar, true);
        Ui.display(statusView, true);
        statusView.setText(R.string.splash_connecting);
        Ui.display(errorBox, false);
    }

    private void showError() {
        Ui.display(progressBar, false);
        Ui.display(statusView, false);
        Ui.display(errorBox, true);
        if (errorView != null) {
            errorView.setText(R.string.splash_failed);
        }
        if (serverInput.getText() != null && serverInput.getText().length() == 0) {
            serverInput.setText(safeHost());
        }
    }

    private String safeHost() {
        try {
            String host = Prefs.host();
            return host == null ? "" : host;
        } catch (Throwable t) {
            return "";
        }
    }
}
