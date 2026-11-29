package com.keepmusic.playing;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int PADDING_DP = 20;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<AppInfo> allApps = new ArrayList<>();
    private final List<AppInfo> visibleApps = new ArrayList<>();

    private ModuleConfig config;
    private AppAdapter appAdapter;
    private TextView attenuationValue;
    private TextView selectedCount;
    private TextView statusView;
    private String query = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ConfigPublisher.register();
        config = ModuleConfig.load(this);

        ListView listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(0);
        LinearLayout header = buildHeader();
        listView.addHeaderView(header, null, false);
        appAdapter = new AppAdapter();
        listView.setAdapter(appAdapter);
        setContentView(listView);

        executor.execute(this::loadApps);
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private LinearLayout buildHeader() {
        LinearLayout root = vertical();
        root.setPadding(dp(8), dp(12), dp(8), dp(16));

        TextView title = text("Keep-Music-Playing", 26, true);
        title.setTextColor(Color.WHITE);
        root.addView(title);

        TextView subtitle = text("目标应用优先保护 · Android 16 / LSPosed", 14, false);
        subtitle.setAlpha(0.75f);
        root.addView(subtitle);
        root.addView(space(12));

        TextView warning = text(
                "先在 LSPosed 中勾选目标应用和“系统框架”。共存模式会启用系统多音频焦点；极限实验会静音其他媒体应用；0% 表示不降低目标音量。",
                14, false);
        warning.setBackgroundColor(0x22FFB74D);
        warning.setPadding(dp(12), dp(10), dp(12), dp(10));
        root.addView(warning);
        root.addView(space(16));

        root.addView(section("基础策略"));
        root.addView(switchRow("启用模块保护", config.enabled, (button, checked) -> {
            config.enabled = checked;
            persist();
        }));

        root.addView(spinnerRow("媒体竞争模式",
                new String[]{"共存模式（推荐）", "独占保护模式", "极限实验（静音非目标应用）"},
                config.mode, (parent, view, position, id) -> {
                    config.mode = position;
                    persist();
                }));

        root.addView(spinnerRow("电话策略",
                new String[]{"通话优先，结束自动恢复", "VoIP 增强", "极限实验（可能无效）"},
                config.callPolicy, (parent, view, position, id) -> {
                    config.callPolicy = position;
                    persist();
                }));

        root.addView(space(8));
        root.addView(section("竞争音量"));
        root.addView(switchRow("其他应用播放时降低目标音量",
                config.lowerOnOtherPlayback, (button, checked) -> {
                    config.lowerOnOtherPlayback = checked;
                    persist();
                }));
        root.addView(switchRow("其他应用录音时降低目标音量",
                config.lowerOnOtherRecording, (button, checked) -> {
                    config.lowerOnOtherRecording = checked;
                    persist();
                }));

        attenuationValue = text("", 15, true);
        updateAttenuationLabel();
        root.addView(attenuationValue);
        SeekBar seekBar = new SeekBar(this);
        seekBar.setMax(100);
        seekBar.setProgress(config.attenuationPercent);
        seekBar.setContentDescription("音量降低幅度");
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                config.attenuationPercent = progress;
                updateAttenuationLabel();
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                persist();
            }
        });
        root.addView(seekBar);

        root.addView(switchRow("其他受保护应用也算竞争源",
                config.countOtherProtected, (button, checked) -> {
                    config.countOtherProtected = checked;
                    persist();
                }));

        TextView attenuationHint = text(
                "30% 表示降至原音量的 70%。多个竞争源只衰减一次，不会叠加。",
                13, false);
        attenuationHint.setAlpha(0.72f);
        root.addView(attenuationHint);

        root.addView(space(12));
        root.addView(section("目标应用"));
        selectedCount = text("已选择 0 个应用", 14, true);
        root.addView(selectedCount);

        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("搜索应用名称或包名");
        search.setContentDescription("搜索目标应用");
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                applyFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        root.addView(search);

        statusView = text("正在读取已安装应用…", 13, false);
        statusView.setAlpha(0.7f);
        root.addView(statusView);

        Button saveButton = new Button(this);
        saveButton.setText("保存配置");
        saveButton.setOnClickListener(view -> {
            persist();
            statusView.setText("配置已保存。新勾选的目标应用请重启一次；已有 Hook 的设置约 2 秒生效。");
        });
        root.addView(saveButton);

        Button scopeButton = new Button(this);
        scopeButton.setText("同步已选应用到 LSPosed 作用域");
        scopeButton.setOnClickListener(view -> {
            if (config.packages.isEmpty()) {
                statusView.setText("请先勾选至少一个目标应用。");
                return;
            }
            ConfigPublisher.requestScope(config.packages,
                    new io.github.libxposed.service.XposedService.OnScopeEventListener() {
                        @Override
                        public void onScopeRequestApproved(
                                java.util.List<String> approved) {
                            runOnUiThread(() -> statusView.setText(
                                    "作用域已同步：" + approved.size() + " 个应用。"));
                        }

                        @Override
                        public void onScopeRequestFailed(String message) {
                            runOnUiThread(() -> statusView.setText(message));
                        }
                    });
        });
        root.addView(scopeButton);

        TextView testHint = text(
                "测试顺序：先只勾选一个音乐应用，验证其他音乐/视频共存；再开启 20% 竞争降音量；最后测试来电恢复。",
                13, false);
        testHint.setAlpha(0.72f);
        root.addView(testHint);
        return root;
    }

    private void loadApps() {
        PackageManager packageManager = getPackageManager();
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);

        List<AppInfo> loaded = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (android.content.pm.ResolveInfo info : packageManager.queryIntentActivities(
                launcherIntent, 0)) {
            if (info.activityInfo == null) {
                continue;
            }
            String packageName = info.activityInfo.packageName;
            if (packageName == null || packageName.equals(getPackageName())
                    || !seen.add(packageName)) {
                continue;
            }
            CharSequence label = info.loadLabel(packageManager);
            loaded.add(new AppInfo(packageName,
                    label == null || label.length() == 0 ? packageName : label));
        }
        Collections.sort(loaded, (left, right) ->
                left.label.toString().compareToIgnoreCase(right.label.toString()));

        runOnUiThread(() -> {
            allApps.clear();
            allApps.addAll(loaded);
            statusView.setText("共 " + loaded.size() + " 个可启动应用");
            applyFilter();
        });
    }

    private void applyFilter() {
        visibleApps.clear();
        for (AppInfo app : allApps) {
            if (query.isEmpty()
                    || app.label.toString().toLowerCase(Locale.ROOT).contains(query)
                    || app.packageName.toLowerCase(Locale.ROOT).contains(query)) {
                visibleApps.add(app);
            }
        }
        if (appAdapter != null) {
            appAdapter.notifyDataSetChanged();
        }
        updateSelectedCount();
    }

    private void updateSelectedCount() {
        if (selectedCount != null) {
            selectedCount.setText("已选择 " + config.packages.size() + " 个应用");
        }
    }

    private void updateAttenuationLabel() {
        if (attenuationValue != null) {
            attenuationValue.setText("降低幅度：" + config.attenuationPercent
                    + "%（剩余 " + (100 - config.attenuationPercent) + "%）");
        }
    }

    private void persist() {
        ConfigPublisher.publish(this, config);
        updateSelectedCount();
    }

    private LinearLayout vertical() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView section(String value) {
        TextView textView = text(value, 18, true);
        textView.setTextColor(0xFF4C9AFF);
        textView.setPadding(0, dp(8), 0, dp(6));
        return textView;
    }

    private TextView text(String value, int sizeSp, boolean bold) {
        TextView textView = new TextView(this);
        textView.setText(value);
        textView.setTextSize(sizeSp);
        if (bold) {
            textView.setTypeface(textView.getTypeface(), android.graphics.Typeface.BOLD);
        }
        textView.setPadding(0, dp(5), 0, dp(5));
        return textView;
    }

    private View space(int heightDp) {
        View view = new View(this);
        view.setLayoutParams(new LinearLayout.LayoutParams(1, dp(heightDp)));
        return view;
    }

    private LinearLayout switchRow(String label, boolean checked,
                                    CompoundButtonChange listener) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(52));
        TextView textView = text(label, 15, false);
        textView.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(textView);

        CheckBox checkBox = new CheckBox(this);
        checkBox.setChecked(checked);
        checkBox.setOnCheckedChangeListener((button, value) -> listener.onChanged(button, value));
        row.addView(checkBox);
        return row;
    }

    private LinearLayout spinnerRow(String label, String[] entries, int selected,
                                     ItemSelected listener) {
        LinearLayout row = vertical();
        row.addView(text(label, 15, true));
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, entries);
        spinner.setAdapter(adapter);
        spinner.setSelection(Math.max(0, Math.min(selected, entries.length - 1)));
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                listener.onSelected(parent, view, position, id);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        row.addView(spinner);
        return row;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private interface CompoundButtonChange {
        void onChanged(android.widget.CompoundButton button, boolean checked);
    }

    private interface ItemSelected {
        void onSelected(AdapterView<?> parent, View view, int position, long id);
    }

    private final class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return visibleApps.size();
        }

        @Override
        public AppInfo getItem(int position) {
            return visibleApps.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            AppInfo app = getItem(position);
            LinearLayout row;
            CheckBox checkBox;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
                checkBox = row.findViewById(R.id.app_check);
            } else {
                row = vertical();
                row.setPadding(dp(8), dp(4), dp(8), dp(4));
                checkBox = new CheckBox(MainActivity.this);
                checkBox.setId(R.id.app_check);
                row.addView(checkBox);
            }

            checkBox.setOnCheckedChangeListener(null);
            checkBox.setText(app.label + "\n" + app.packageName);
            checkBox.setTextSize(15);
            checkBox.setChecked(config.packages.contains(app.packageName));
            checkBox.setOnCheckedChangeListener((button, checked) -> {
                if (checked) {
                    config.packages.add(app.packageName);
                } else {
                    config.packages.remove(app.packageName);
                }
                persist();
            });
            return row;
        }
    }
}
