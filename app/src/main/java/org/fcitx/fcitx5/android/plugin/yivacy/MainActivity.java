package org.fcitx.fcitx5.android.plugin.yivacy;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQ_PICK_DICTS = 1001;
    private static final int REQ_PICK_OCTAGRAM = 1002;
    private static final int REQ_PICK_FCITX_TREE = 1003;
    private static final int IO_BUFFER_SIZE = 64 * 1024;

    private static final String REMOTE_DICT_NAME = "dictionary.bin";
    private static final String REMOTE_OCTAGRAM_NAME = "octagram.gram";
    private static final String PREFS_NAME = "yivacy_plugin_prefs";
    private static final String PREF_DIRECT_BIN_NAME = "direct_bin_name";
    private static final String PREF_DIRECT_BIN_ROWS = "direct_bin_rows";
    private static final String PREF_OCTAGRAM_NAME = "octagram_name";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    private File dictsDir;
    private File buildDir;
    private File dictBinFile;
    private File manifestFile;
    private File octagramFile;

    private TextView dictSummaryText;
    private TextView syncStatusText;
    private LinearLayout dictListContainer;
    private LinearLayout zeroRowWarningCard;
    private TextView octagramStatusText;
    private Button rebuildBtn;
    private Button clearDictsBtn;
    private Button removeOctagramBtn;

    private AlertDialog progressDialog;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("字在输入法 · 词库与模型管理");

        dictsDir = new File(getFilesDir(), "dicts");
        buildDir = new File(getFilesDir(), "build");
        dictBinFile = new File(buildDir, REMOTE_DICT_NAME);
        manifestFile = new File(buildDir, "manifest.json");
        octagramFile = new File(getFilesDir(), REMOTE_OCTAGRAM_NAME);
        dictsDir.mkdirs();
        buildDir.mkdirs();

        buildUi();
        refreshUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi();
    }

    @Override
    protected void onDestroy() {
        dismissProgress();
        worker.shutdownNow();
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }

    private void buildUi() {
        ScrollView scrollView = new ScrollView(this);
        scrollView.setBackgroundColor(Color.parseColor("#F8FAFC"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        scrollView.addView(root);

        buildStatusCard(root);
        buildDictionaryCard(root);
        buildOctagramCard(root);

        setContentView(scrollView);
    }

    private void buildStatusCard(LinearLayout root) {
        LinearLayout statusCard = createCard(root);
        addSectionTitle(statusCard, "当前状态与 Fcitx5 同步");

        dictSummaryText = addBodyText(statusCard, "");
        dictSummaryText.setTextColor(Color.parseColor("#0F172A"));
        dictSummaryText.setTypeface(null, Typeface.BOLD);

        syncStatusText = addBodyText(statusCard, "");
        syncStatusText.setPadding(0, dp(6), 0, dp(12));

        LinearLayout syncRow = new LinearLayout(this);
        syncRow.setOrientation(LinearLayout.HORIZONTAL);
        statusCard.addView(syncRow);

        Button authBtn = createButton("授权 Fcitx5 数据目录", true);
        authBtn.setOnClickListener(v -> launchTreePicker());
        LinearLayout.LayoutParams authLp = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        authLp.setMarginEnd(dp(8));
        syncRow.addView(authBtn, authLp);

        Button openFcitxBtn = createButton("打开 Fcitx5", false);
        openFcitxBtn.setOnClickListener(v -> openMainFcitxApp());
        syncRow.addView(openFcitxBtn, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private void buildDictionaryCard(LinearLayout root) {
        LinearLayout dictCard = createCard(root);
        addSectionTitle(dictCard, "词库文件");
        TextView dictHint = addBodyText(
            dictCard,
            "本插件不内置词库。请点击下方按钮通过系统文件选择器单选或多选导入 .dict.yaml 词库（或已编译的 dictionary.bin），导入后将自动合并编译并同步到 Fcitx5。");
        dictHint.setPadding(0, 0, 0, dp(12));

        Button importDictBtn = createButton("导入词库（支持多选）", true);
        importDictBtn.setOnClickListener(v -> launchFilePicker(true, REQ_PICK_DICTS));
        dictCard.addView(importDictBtn, fullWidthParams(0, 0, 0, dp(8)));

        LinearLayout dictActionRow = new LinearLayout(this);
        dictActionRow.setOrientation(LinearLayout.HORIZONTAL);
        dictCard.addView(dictActionRow, fullWidthParams(0, 0, 0, dp(12)));

        rebuildBtn = createButton("重新生成", false);
        rebuildBtn.setOnClickListener(v -> confirmRebuildDictionaries());
        LinearLayout.LayoutParams rebuildLp = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        rebuildLp.setMarginEnd(dp(8));
        dictActionRow.addView(rebuildBtn, rebuildLp);

        clearDictsBtn = createDangerButton("清空词库");
        clearDictsBtn.setOnClickListener(v -> confirmClearDictionaries());
        dictActionRow.addView(clearDictsBtn, new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        dictListContainer = new LinearLayout(this);
        dictListContainer.setOrientation(LinearLayout.VERTICAL);
        dictCard.addView(dictListContainer);

        zeroRowWarningCard = new LinearLayout(this);
        zeroRowWarningCard.setOrientation(LinearLayout.VERTICAL);
        zeroRowWarningCard.setBackgroundResource(R.drawable.bg_warning_box);
        zeroRowWarningCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        zeroRowWarningCard.setVisibility(View.GONE);

        TextView warnTitle = new TextView(this);
        warnTitle.setText("部分词库尚未解析出词条（0 条）");
        warnTitle.setTextColor(Color.parseColor("#92400E"));
        warnTitle.setTypeface(null, Typeface.BOLD);
        warnTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        zeroRowWarningCard.addView(warnTitle);

        TextView warnBody = new TextView(this);
        warnBody.setText("如果该文件只是包含 import_tables 的索引入口，或使用了带分号辅助码的非纯全拼格式，请改为导入词库子目录（如 cn_dicts/、dicts/）下的纯全拼分表 .dict.yaml 文件。");
        warnBody.setTextColor(Color.parseColor("#92400E"));
        warnBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        warnBody.setPadding(0, dp(4), 0, 0);
        zeroRowWarningCard.addView(warnBody);
        dictCard.addView(zeroRowWarningCard, fullWidthParams(0, dp(8), 0, 0));

        TextView mergeTip = addBodyText(
            dictCard,
            "提示：所有 .dict.yaml 会合并为一个词库缓存，同码同词取最大权重。切换简繁转换、表情联想和符号联想可在 Fcitx5 键盘工具栏「⋯」中快捷调节。");
        mergeTip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        mergeTip.setPadding(0, dp(10), 0, 0);
    }

    private void buildOctagramCard(LinearLayout root) {
        LinearLayout octagramCard = createCard(root);
        addSectionTitle(octagramCard, "Octagram 搭配模型");
        TextView octHint = addBodyText(
            octagramCard,
            "导入 Rime::Grammar/1.0 格式的 .gram 搭配模型后，可在解码期提升长句召回；可在 Fcitx5「字在输入法」设置页中开启搭配上下文。");
        octHint.setPadding(0, 0, 0, dp(8));

        octagramStatusText = addBodyText(octagramCard, "");
        octagramStatusText.setTextColor(Color.parseColor("#0F172A"));
        octagramStatusText.setTypeface(null, Typeface.BOLD);
        octagramStatusText.setPadding(0, 0, 0, dp(10));

        LinearLayout octRow = new LinearLayout(this);
        octRow.setOrientation(LinearLayout.HORIZONTAL);
        octagramCard.addView(octRow);

        Button importOctBtn = createButton("导入 .gram 模型", false);
        importOctBtn.setOnClickListener(v -> launchFilePicker(false, REQ_PICK_OCTAGRAM));
        LinearLayout.LayoutParams octImportLp = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        octImportLp.setMarginEnd(dp(8));
        octRow.addView(importOctBtn, octImportLp);

        removeOctagramBtn = createDangerButton("移除模型");
        removeOctagramBtn.setOnClickListener(v -> confirmRemoveOctagram());
        octRow.addView(removeOctagramBtn, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout createCard(LinearLayout parent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_card);
        card.setPadding(dp(16), dp(14), dp(16), dp(16));
        parent.addView(card, fullWidthParams(0, 0, 0, dp(14)));
        return card;
    }

    private LinearLayout.LayoutParams fullWidthParams(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(left, top, right, bottom);
        return lp;
    }

    private void addSectionTitle(LinearLayout parent, String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(Color.parseColor("#0F172A"));
        tv.setPadding(0, 0, 0, dp(8));
        parent.addView(tv);
    }

    private TextView addBodyText(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTextColor(Color.parseColor("#475569"));
        tv.setLineSpacing(0f, 1.25f);
        parent.addView(tv);
        return tv;
    }

    private Button createButton(String text, boolean primary) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setPadding(dp(14), dp(10), dp(14), dp(10));
        if (primary) {
            btn.setBackgroundResource(R.drawable.bg_btn_primary);
            btn.setTextColor(Color.WHITE);
        } else {
            btn.setBackgroundResource(R.drawable.bg_btn_secondary);
            btn.setTextColor(Color.parseColor("#0F172A"));
        }
        return btn;
    }

    private Button createDangerButton(String text) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btn.setPadding(dp(12), dp(8), dp(12), dp(8));
        btn.setBackgroundResource(R.drawable.bg_btn_danger);
        btn.setTextColor(Color.parseColor("#DC2626"));
        return btn;
    }

    private void refreshUi() {
        File[] yamlFiles = listDictYamlFiles();
        JSONObject manifest = readManifest();
        String directBinName = getDirectBinName();
        long directBinRows = getDirectBinRows();
        boolean hasCompiledBin = dictBinFile.isFile();

        if (yamlFiles.length > 0 && manifest != null) {
            long totalRows = manifest.optLong("total_rows", 0);
            dictSummaryText.setText(String.format(
                Locale.CHINA, "已导入 %d 个词库文件 · 共 %,d 条词条", yamlFiles.length, totalRows));
        } else if (hasCompiledBin && directBinName != null) {
            dictSummaryText.setText(String.format(
                Locale.CHINA, "已导入预编译词库：%s · 共 %,d 条词条", directBinName, directBinRows));
        } else if (yamlFiles.length > 0) {
            dictSummaryText.setText(String.format(
                Locale.CHINA, "已选择 %d 个词库文件（待重新生成）", yamlFiles.length));
        } else {
            dictSummaryText.setText("尚未导入词库（当前词典为空）");
        }

        boolean authorized = FcitxSyncHelper.hasValidTreePermission(this);
        if (authorized) {
            syncStatusText.setText("Fcitx5 同步状态：已授权数据目录，导入或修改后会自动同步");
            syncStatusText.setTextColor(Color.parseColor("#15803D"));
        } else {
            syncStatusText.setText("Fcitx5 同步状态：尚未授权目录（请在弹窗中选择「Fcitx 5 for Android」根目录或 data 目录）");
            syncStatusText.setTextColor(Color.parseColor("#B45309"));
        }

        rebuildBtn.setEnabled(yamlFiles.length > 0);
        clearDictsBtn.setEnabled(yamlFiles.length > 0 || hasCompiledBin);

        dictListContainer.removeAllViews();
        boolean hasZeroRow = false;
        if (yamlFiles.length > 0) {
            JSONArray manifestFiles = manifest != null ? manifest.optJSONArray("files") : null;
            for (File f : yamlFiles) {
                String displayName = f.getName();
                long rows = -1;
                if (manifestFiles != null) {
                    for (int i = 0; i < manifestFiles.length(); i++) {
                        JSONObject entry = manifestFiles.optJSONObject(i);
                        if (entry != null && f.getName().equals(entry.optString("file"))) {
                            String n = entry.optString("name", "");
                            if (!n.isEmpty()) {
                                displayName = n;
                            }
                            rows = entry.optLong("rows", -1);
                            break;
                        }
                    }
                }
                if (rows == 0) {
                    hasZeroRow = true;
                }
                addDictionaryRow(f, displayName, rows);
            }
        } else if (hasCompiledBin && directBinName != null) {
            addDirectBinRow(directBinName, directBinRows, dictBinFile.length());
        } else {
            TextView empty = addBodyText(dictListContainer, "暂无已导入词库。请点击上方「导入词库（支持多选）」选择 .dict.yaml 文件。");
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(12), 0, dp(6));
        }
        zeroRowWarningCard.setVisibility(hasZeroRow ? View.VISIBLE : View.GONE);

        if (octagramFile.isFile()) {
            String octName = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString(PREF_OCTAGRAM_NAME, REMOTE_OCTAGRAM_NAME);
            octagramStatusText.setText(String.format(
                Locale.CHINA, "当前模型：%s（%s）", octName, formatFileSize(octagramFile.length())));
            removeOctagramBtn.setEnabled(true);
        } else {
            octagramStatusText.setText("当前模型：未导入");
            removeOctagramBtn.setEnabled(false);
        }
    }

    private void addDictionaryRow(File file, String displayName, long rows) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText(displayName);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(Color.parseColor("#0F172A"));
        info.addView(title);

        TextView sub = new TextView(this);
        String rowsText = rows < 0 ? "尚未生成" : String.format(Locale.CHINA, "%,d 条", rows);
        sub.setText(String.format(
            Locale.CHINA, "%s · %s · %s", file.getName(), rowsText, formatFileSize(file.length())));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setTextColor(Color.parseColor("#64748B"));
        info.addView(sub);

        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        infoLp.setMarginEnd(dp(8));
        row.addView(info, infoLp);

        Button removeBtn = createDangerButton("移除");
        removeBtn.setOnClickListener(v -> confirmRemoveSingleDictionary(file, displayName));
        row.addView(removeBtn);

        dictListContainer.addView(row);
    }

    private void addDirectBinRow(String name, long rows, long bytes) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        TextView title = new TextView(this);
        title.setText(name);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(Color.parseColor("#0F172A"));
        row.addView(title);

        TextView sub = new TextView(this);
        sub.setText(String.format(
            Locale.CHINA, "二进制词库 · %,d 条 · %s", rows, formatFileSize(bytes)));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setTextColor(Color.parseColor("#64748B"));
        row.addView(sub);

        dictListContainer.addView(row);
    }

    private void launchFilePicker(boolean allowMultiple, int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        if (allowMultiple) {
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        startActivityForResult(intent, requestCode);
    }

    private void launchTreePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        try {
            intent.putExtra(
                DocumentsContract.EXTRA_INITIAL_URI,
                FcitxSyncHelper.buildInitialFcitxTreeUri(BuildConfig.MAIN_APPLICATION_ID));
        } catch (Exception ignored) {
            // Optional initial URI hint
        }
        startActivityForResult(intent, REQ_PICK_FCITX_TREE);
    }

    private void openMainFcitxApp() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(BuildConfig.MAIN_APPLICATION_ID);
        if (launch != null) {
            startActivity(launch);
        } else {
            showErrorDialog("未找到 Fcitx5 主程序",
                "请先安装与当前插件匹配版本的 Fcitx5 for Android（包名：" + BuildConfig.MAIN_APPLICATION_ID + "）。");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) {
            return;
        }
        if (requestCode == REQ_PICK_DICTS) {
            List<Uri> uris = extractSelectedUris(data);
            if (!uris.isEmpty()) {
                handlePickedDictionaries(uris);
            }
        } else if (requestCode == REQ_PICK_OCTAGRAM) {
            Uri uri = data.getData();
            if (uri != null) {
                handlePickedOctagram(uri);
            }
        } else if (requestCode == REQ_PICK_FCITX_TREE) {
            try {
                FcitxSyncHelper.takePersistablePermission(this, data);
                refreshUi();
                syncPendingFilesAfterAuth();
            } catch (Exception e) {
                showErrorDialog("授权失败", "无法保存目录访问权限：" + e.getMessage());
            }
        }
    }

    private List<Uri> extractSelectedUris(Intent data) {
        List<Uri> uris = new ArrayList<>();
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                Uri u = clip.getItemAt(i).getUri();
                if (u != null) {
                    uris.add(u);
                }
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        return uris;
    }

    private void handlePickedDictionaries(List<Uri> uris) {
        List<String> names = new ArrayList<>();
        boolean anyYaml = false;
        boolean anyBin = false;
        for (Uri uri : uris) {
            String name = sanitizeFileName(queryUriDisplayName(uri));
            names.add(name);
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".dict.yaml")) {
                anyYaml = true;
            } else if (lower.endsWith(".bin")) {
                anyBin = true;
            } else {
                showErrorDialog("不支持的文件格式",
                    "文件「" + name + "」不是 .dict.yaml 词典或 .bin 二进制词库文件。");
                return;
            }
        }
        if (anyBin && (anyYaml || uris.size() > 1)) {
            showErrorDialog("选择方式无效",
                "预编译的 .bin 词库一次只能导入单个文件；如需多选合并，请全部选择 .dict.yaml 文件。");
            return;
        }

        if (anyBin) {
            importDirectBin(uris.get(0), names.get(0));
            return;
        }

        showProgress("正在导入并编译词库…");
        worker.execute(() -> {
            List<File> copiedFiles = new ArrayList<>();
            try {
                clearDirectBinMeta();
                for (int i = 0; i < uris.size(); i++) {
                    File dest = new File(dictsDir, names.get(i));
                    copyUriToFile(uris.get(i), dest);
                    copiedFiles.add(dest);
                }
                CompileOutcome outcome = compileAndSyncInternal();
                runOnUiThread(() -> {
                    dismissProgress();
                    refreshUi();
                    handleCompileOutcome(outcome, "词库已导入并编译完成");
                });
            } catch (Exception e) {
                for (File f : copiedFiles) {
                    if (!dictBinFile.exists()) {
                        f.delete();
                    }
                }
                runOnUiThread(() -> {
                    dismissProgress();
                    refreshUi();
                    showErrorDialog("导入词库失败", e.getMessage());
                });
            }
        });
    }

    private void importDirectBin(Uri uri, String name) {
        showProgress("正在校验并导入二进制词库…");
        worker.execute(() -> {
            File tmpBin = new File(buildDir, ".import-bin.tmp");
            try {
                copyUriToFile(uri, tmpBin);
                long rows = YivacyDictCompiler.validateBin(tmpBin);
                if (rows < 0) {
                    tmpBin.delete();
                    runOnUiThread(() -> {
                        dismissProgress();
                        showErrorDialog("词库校验失败", "「" + name + "」不是有效的字在 dictionary.bin 词库文件。");
                    });
                    return;
                }
                clearYamlDictsInternal();
                manifestFile.delete();
                moveFileReplacing(tmpBin, dictBinFile);
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                    .putString(PREF_DIRECT_BIN_NAME, name)
                    .putLong(PREF_DIRECT_BIN_ROWS, rows)
                    .apply();

                SyncResult sync = syncFileIfAuthorized(dictBinFile, REMOTE_DICT_NAME);
                runOnUiThread(() -> {
                    dismissProgress();
                    refreshUi();
                    notifyAfterSync(sync, String.format(Locale.CHINA, "已导入词库（%,d 条）", rows));
                });
            } catch (Exception e) {
                tmpBin.delete();
                runOnUiThread(() -> {
                    dismissProgress();
                    showErrorDialog("导入失败", e.getMessage());
                });
            }
        });
    }

    private void handlePickedOctagram(Uri uri) {
        String name = sanitizeFileName(queryUriDisplayName(uri));
        if (!name.toLowerCase(Locale.ROOT).endsWith(".gram")) {
            showErrorDialog("不支持的模型文件", "请选择 .gram 格式的 Octagram 搭配模型。");
            return;
        }
        showProgress("正在导入 Octagram 模型…");
        worker.execute(() -> {
            File tmp = new File(getFilesDir(), ".octagram.tmp");
            try {
                copyUriToFile(uri, tmp);
                if (tmp.length() == 0) {
                    tmp.delete();
                    runOnUiThread(() -> {
                        dismissProgress();
                        showErrorDialog("导入失败", "选择的模型文件为空。");
                    });
                    return;
                }
                moveFileReplacing(tmp, octagramFile);
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                    .putString(PREF_OCTAGRAM_NAME, name)
                    .apply();

                SyncResult sync = syncFileIfAuthorized(octagramFile, REMOTE_OCTAGRAM_NAME);
                runOnUiThread(() -> {
                    dismissProgress();
                    refreshUi();
                    notifyAfterSync(sync, "Octagram 模型已导入");
                });
            } catch (Exception e) {
                tmp.delete();
                runOnUiThread(() -> {
                    dismissProgress();
                    showErrorDialog("导入模型失败", e.getMessage());
                });
            }
        });
    }

    private void confirmRemoveSingleDictionary(File file, String displayName) {
        new AlertDialog.Builder(this)
            .setTitle("移除词库")
            .setMessage("确定移除「" + displayName + "」吗？剩余词库将自动重新编译并同步到 Fcitx5。")
            .setPositiveButton("移除", (d, w) -> removeSingleDictionary(file))
            .setNegativeButton("取消", null)
            .show();
    }

    private void removeSingleDictionary(File file) {
        showProgress("正在移除词库并重新生成…");
        worker.execute(() -> {
            file.delete();
            if (listDictYamlFiles().length == 0) {
                dictBinFile.delete();
                manifestFile.delete();
                deleteRemoteIfAuthorized(REMOTE_DICT_NAME);
                runOnUiThread(() -> {
                    dismissProgress();
                    refreshUi();
                    Toast.makeText(this, "已移除词库并清空缓存", Toast.LENGTH_SHORT).show();
                });
                return;
            }
            CompileOutcome outcome = compileAndSyncInternal();
            runOnUiThread(() -> {
                dismissProgress();
                refreshUi();
                handleCompileOutcome(outcome, "词库已移除并重新生成");
            });
        });
    }

    private void confirmRebuildDictionaries() {
        new AlertDialog.Builder(this)
            .setTitle("重新生成词库")
            .setMessage("将合并当前全部 .dict.yaml 文件并重新编译为 dictionary.bin，确定继续吗？")
            .setPositiveButton("重新生成", (d, w) -> {
                showProgress("正在编译词库…");
                worker.execute(() -> {
                    CompileOutcome outcome = compileAndSyncInternal();
                    runOnUiThread(() -> {
                        dismissProgress();
                        refreshUi();
                        handleCompileOutcome(outcome, "词库已重新生成");
                    });
                });
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void confirmClearDictionaries() {
        new AlertDialog.Builder(this)
            .setTitle("清空词库")
            .setMessage("确定删除全部已导入的词库并移除 Fcitx5 中的 dictionary.bin 吗？")
            .setPositiveButton("清空", (d, w) -> {
                showProgress("正在清空词库…");
                worker.execute(() -> {
                    clearYamlDictsInternal();
                    clearDirectBinMeta();
                    dictBinFile.delete();
                    manifestFile.delete();
                    deleteRemoteIfAuthorized(REMOTE_DICT_NAME);
                    runOnUiThread(() -> {
                        dismissProgress();
                        refreshUi();
                        Toast.makeText(this, "词库已清空", Toast.LENGTH_SHORT).show();
                    });
                });
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void confirmRemoveOctagram() {
        new AlertDialog.Builder(this)
            .setTitle("移除 Octagram 模型")
            .setMessage("确定删除已导入的 .gram 搭配模型吗？")
            .setPositiveButton("移除", (d, w) -> {
                showProgress("正在移除模型…");
                worker.execute(() -> {
                    octagramFile.delete();
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .remove(PREF_OCTAGRAM_NAME)
                        .apply();
                    deleteRemoteIfAuthorized(REMOTE_OCTAGRAM_NAME);
                    runOnUiThread(() -> {
                        dismissProgress();
                        refreshUi();
                        Toast.makeText(this, "Octagram 模型已移除", Toast.LENGTH_SHORT).show();
                    });
                });
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private CompileOutcome compileAndSyncInternal() {
        String raw = YivacyDictCompiler.compileDirectory(dictsDir, dictBinFile, manifestFile);
        CompileOutcome outcome = new CompileOutcome();
        try {
            JSONObject obj = new JSONObject(raw);
            outcome.ok = obj.optBoolean("ok", false);
            outcome.totalRows = obj.optLong("total_rows", 0);
            outcome.error = obj.optString("error", "词库编译失败");
            JSONArray diags = obj.optJSONArray("diagnostics");
            if (diags != null && diags.length() > 0) {
                StringBuilder sb = new StringBuilder(outcome.error).append("\n");
                for (int i = 0; i < diags.length(); i++) {
                    JSONObject item = diags.optJSONObject(i);
                    if (item != null) {
                        sb.append("• ")
                            .append(item.optString("file"))
                            .append(" 第 ")
                            .append(item.optInt("line"))
                            .append(" 行：")
                            .append(item.optString("message"))
                            .append("\n");
                    }
                }
                outcome.error = sb.toString().trim();
            }
        } catch (Exception e) {
            outcome.ok = false;
            outcome.error = "解析编译结果失败：" + e.getMessage();
        }
        if (outcome.ok) {
            outcome.sync = syncFileIfAuthorized(dictBinFile, REMOTE_DICT_NAME);
        }
        return outcome;
    }

    private void handleCompileOutcome(CompileOutcome outcome, String baseMsg) {
        if (!outcome.ok) {
            showErrorDialog("词库编译失败", outcome.error);
            return;
        }
        String msg = String.format(Locale.CHINA, "%s（共 %,d 条）", baseMsg, outcome.totalRows);
        notifyAfterSync(outcome.sync, msg);
    }

    private void notifyAfterSync(SyncResult sync, String baseMsg) {
        if (sync == SyncResult.SYNCED) {
            Toast.makeText(this, baseMsg + "，已同步到 Fcitx5（切回输入框即可生效）", Toast.LENGTH_LONG).show();
        } else if (sync == SyncResult.FAILED) {
            showErrorDialog("同步到 Fcitx5 失败",
                baseMsg + "，但写入 Fcitx5 目录时出错，请重新授权 Fcitx5 数据目录后重试。");
        } else {
            new AlertDialog.Builder(this)
                .setTitle("需要授权 Fcitx5 数据目录")
                .setMessage(baseMsg + "。\n\n为了将文件同步给 Fcitx5 for Android 使用，请在下一步系统目录选择器中打开「Fcitx 5 for Android」并点击「使用此文件夹」。")
                .setPositiveButton("立即授权同步", (d, w) -> launchTreePicker())
                .setNegativeButton("稍后", null)
                .show();
        }
    }

    private void syncPendingFilesAfterAuth() {
        boolean needDict = dictBinFile.isFile();
        boolean needOct = octagramFile.isFile();
        if (!needDict && !needOct) {
            Toast.makeText(this, "已授权 Fcitx5 数据目录", Toast.LENGTH_SHORT).show();
            return;
        }
        showProgress("正在同步到 Fcitx5…");
        worker.execute(() -> {
            Uri treeUri = FcitxSyncHelper.getSavedTreeUri(this);
            boolean ok = true;
            String errMsg = null;
            try {
                if (treeUri != null) {
                    if (needDict) {
                        FcitxSyncHelper.syncFileToFcitx(this, treeUri, dictBinFile, REMOTE_DICT_NAME);
                    }
                    if (needOct) {
                        FcitxSyncHelper.syncFileToFcitx(this, treeUri, octagramFile, REMOTE_OCTAGRAM_NAME);
                    }
                }
            } catch (Exception e) {
                ok = false;
                errMsg = e.getMessage();
            }
            final boolean finalOk = ok;
            final String finalErr = errMsg;
            runOnUiThread(() -> {
                dismissProgress();
                refreshUi();
                if (finalOk) {
                    Toast.makeText(this, "已同步到 Fcitx5，切回输入框即可生效", Toast.LENGTH_LONG).show();
                } else {
                    showErrorDialog("同步失败", finalErr);
                }
            });
        });
    }

    private SyncResult syncFileIfAuthorized(File localFile, String remoteName) {
        if (!FcitxSyncHelper.hasValidTreePermission(this)) {
            return SyncResult.NOT_AUTHORIZED;
        }
        Uri treeUri = FcitxSyncHelper.getSavedTreeUri(this);
        try {
            FcitxSyncHelper.syncFileToFcitx(this, treeUri, localFile, remoteName);
            return SyncResult.SYNCED;
        } catch (Exception e) {
            return SyncResult.FAILED;
        }
    }

    private void deleteRemoteIfAuthorized(String remoteName) {
        if (!FcitxSyncHelper.hasValidTreePermission(this)) {
            return;
        }
        Uri treeUri = FcitxSyncHelper.getSavedTreeUri(this);
        FcitxSyncHelper.deleteFileInFcitx(this, treeUri, remoteName);
    }

    private File[] listDictYamlFiles() {
        File[] files = dictsDir.listFiles(
            (dir, name) -> name.toLowerCase(Locale.ROOT).endsWith(".dict.yaml"));
        if (files == null) {
            return new File[0];
        }
        Arrays.sort(files, Comparator.comparing(File::getName));
        return files;
    }

    private void clearYamlDictsInternal() {
        for (File f : listDictYamlFiles()) {
            f.delete();
        }
    }

    private void clearDirectBinMeta() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
            .remove(PREF_DIRECT_BIN_NAME)
            .remove(PREF_DIRECT_BIN_ROWS)
            .apply();
    }

    private String getDirectBinName() {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(PREF_DIRECT_BIN_NAME, null);
    }

    private long getDirectBinRows() {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getLong(PREF_DIRECT_BIN_ROWS, 0);
    }

    private JSONObject readManifest() {
        if (!manifestFile.isFile()) {
            return null;
        }
        try (InputStream in = new FileInputStream(manifestFile)) {
            byte[] buf = new byte[(int) manifestFile.length()];
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            return new JSONObject(new String(buf, 0, off, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private String queryUriDisplayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(
            uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && !name.isEmpty()) {
                    return name;
                }
            }
        } catch (Exception ignored) {
            // Fallback to path segment
        }
        String last = uri.getLastPathSegment();
        if (last != null && !last.isEmpty()) {
            int slash = last.lastIndexOf('/');
            return slash >= 0 ? last.substring(slash + 1) : last;
        }
        return "dictionary.dict.yaml";
    }

    private static String sanitizeFileName(String raw) {
        String name = raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return "imported.dict.yaml";
        }
        return name;
    }

    private void copyUriToFile(Uri uri, File dest) throws IOException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(parent, "." + dest.getName() + ".tmp");
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(tmp)) {
            if (in == null) {
                throw new IOException("无法读取所选文件");
            }
            byte[] buf = new byte[IO_BUFFER_SIZE];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            out.flush();
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
        moveFileReplacing(tmp, dest);
    }

    private static void moveFileReplacing(File src, File dst) throws IOException {
        if (dst.exists()) {
            dst.delete();
        }
        if (!src.renameTo(dst)) {
            copyFile(src, dst);
            src.delete();
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[IO_BUFFER_SIZE];
            int read;
            while ((read = in.read(buf)) != -1) {
                out.write(buf, 0, read);
            }
            out.flush();
        }
    }

    private static String formatFileSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        String[] units = {"KB", "MB", "GB"};
        double size = bytes;
        int idx = -1;
        while (size >= 1024.0 && idx < units.length - 1) {
            size /= 1024.0;
            idx++;
        }
        return String.format(Locale.CHINA, "%.1f %s", size, units[idx]);
    }

    private void showProgress(String message) {
        dismissProgress();
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(18), dp(20), dp(18));

        ProgressBar spinner = new ProgressBar(this);
        LinearLayout.LayoutParams spinnerLp = new LinearLayout.LayoutParams(dp(28), dp(28));
        spinnerLp.setMarginEnd(dp(14));
        row.addView(spinner, spinnerLp);

        TextView msgView = new TextView(this);
        msgView.setText(message);
        msgView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        msgView.setTextColor(Color.parseColor("#0F172A"));
        row.addView(msgView);

        progressDialog = new AlertDialog.Builder(this)
            .setView(row)
            .setCancelable(false)
            .create();
        progressDialog.show();
    }

    private void dismissProgress() {
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.dismiss();
        }
        progressDialog = null;
    }

    private void showErrorDialog(String title, String message) {
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("确定", null)
            .show();
    }

    private enum SyncResult {
        SYNCED,
        NOT_AUTHORIZED,
        FAILED
    }

    private static final class CompileOutcome {
        boolean ok;
        long totalRows;
        String error;
        SyncResult sync = SyncResult.NOT_AUTHORIZED;
    }
}
