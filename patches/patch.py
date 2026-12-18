import re, pathlib

project = pathlib.Path(__file__).resolve().parents[1]
root = pathlib.Path("src")

# ---- 1) 版本号提升（环境变量注入，不硬编码）----
import os
vc = os.environ.get("MODULE_VERSION_CODE", "").strip()
vn = os.environ.get("MODULE_VERSION_NAME", "").strip()
assert vc and vn, "MODULE_VERSION_CODE / MODULE_VERSION_NAME not set"
bg = root / "app/build.gradle"
t = bg.read_text()
t2, n = re.subn(r'versionCode\s+\d+', f'versionCode {vc}', t, count=1)
assert n == 1, "versionCode anchor not found"
t = t2
t2, n = re.subn(r'versionName\s+"[^"]*"', f'versionName "{vn}"', t, count=1)
assert n == 1, "versionName anchor not found"
bg.write_text(t2)
print(f"patched app/build.gradle: versionCode={vc} versionName={vn}")

# ---- 2) 重写 activity_main.xml（垂直布局，状态卡不可重叠）----
ly = root / "app/src/main/res/layout/activity_main.xml"
new_layout = (project / "resources/layout/activity_main.xml").read_text(encoding="utf-8")
ly.write_text(new_layout)
print("rewrote activity_main.xml (vertical header)")

# ---- 2b) 重写 app_item.xml（弹性布局 + CheckBox 点击透传修复）----
ai = root / "app/src/main/res/layout/app_item.xml"
ai.parent.mkdir(parents=True, exist_ok=True)
new_item = (project / "resources/layout/app_item.xml").read_text(encoding="utf-8")
ai.write_text(new_item)
print("rewrote app_item.xml (flexible layout + checkbox pass-through)")

# ---- 3) MainActivity：注入中文状态卡 + 系统侧观测显示 + 配置补丁 ----
p = root / "app/src/main/java/com/kooritea/fcmfix/MainActivity.java"
t = p.read_text()
assert t.count("package com.kooritea.fcmfix;") == 1
t = t.replace("package com.kooritea.fcmfix;",
              "package com.kooritea.fcmfix;\nimport android.provider.Settings;")

anchor1 = "JSONObject config = new JSONObject();"
assert t.count(anchor1) == 1, "field anchor not found"
idx = t.index(anchor1) + len(anchor1)
status_block = (project / "module/MainActivityStatus.java.inc").read_text(encoding="utf-8")
t = t[:idx] + status_block + t[idx:]

# 3b–3g：精确匹配单个修改点，避免缩进导致静默跳过。
def replace_once(old, new):
    global t
    if t.count(old) != 1:
        raise RuntimeError("MainActivity anchor changed: " + old[:90])
    t = t.replace(old, new, 1)

def change_block(start, end, new):
    if t.count(start) != 1 or t.count(end) != 1:
        raise RuntimeError("MainActivity block changed: " + start)
    i = t.index(start)
    replace_once(t[i:t.index(end, i)], new)

replace_once("private static XposedService xposedService;", "private static volatile XposedService xposedService;")
replace_once("setContentView(R.layout.activity_main);", '''setContentView(R.layout.activity_main);
        initHyperGmsStatusView();
        findViewById(R.id.retry_config).setOnClickListener(v -> startConfigLoad());''')
change_block("new Handler().postDelayed(() -> {", "}, 1000);", "")
replace_once("}, 1000);", "// onResume 负责启动有界重试。")
replace_once("public boolean onCreateOptionsMenu (Menu menu){", '''protected void onResume() {
        super.onResume();
        active = true;
        startConfigLoad();
    }

    @Override
    public boolean onCreateOptionsMenu (Menu menu){''')

# 服务回调与界面状态都在主线程处理。晚绑定不依赖轮询是否已结束。
change_block("xposedService = service;", "public void onServiceDied", '''runOnUiThread(() -> {
                        xposedService = service;
                        if (loadedService != service || !configLoaded) startConfigLoad();
                    });
                }

                @Override
                ''')
replace_once('''if (xposedService == service) {
                        xposedService = null;
                    }''', '''runOnUiThread(() -> {
                        if (xposedService == service) {
                            xposedService = null;
                            configLoaded = false;
                            startConfigLoad();
                        }
                    });''')

# 完整读取后再发布快照。保留 Patch I 的空名单保护，禁止未加载时写入。
change_block("private void loadConfigFromRemotePreferences()", "private class AppInfo", '''private boolean loadConfigFromRemotePreferences() throws JSONException {
        ensureDefaultConfigValues();
        SharedPreferences pref = getRemotePreferencesOrNull();
        if (pref == null) return false;
        Set<String> next = new HashSet<>(pref.getStringSet("allowList", new HashSet<>()));
        JSONObject snapshot = new JSONObject();
        snapshot.put("allowList", new JSONArray(next));
        snapshot.put("disableAutoCleanNotification", pref.getBoolean("disableAutoCleanNotification", false));
        snapshot.put("includeIceBoxDisableApp", pref.getBoolean("includeIceBoxDisableApp", false));
        snapshot.put("noResponseNotification", pref.getBoolean("noResponseNotification", false));
        allowList = next;
        config = snapshot;
        return true;
    }

    ''')

# 保存时只修改候选副本。失败保留上次确认的界面和配置，允许主动清空最后一项。
change_block("private void addAppInAllowList(", "boolean saved = pref.edit()", '''private boolean saveConfig(Set<String> selected, String toggle) {
        if (!canEdit()) return false;
        ensureDefaultConfigValues();
        try {
            SharedPreferences pref = getRemotePreferencesOrNull();
            if (pref == null) throw new IllegalStateException("配置服务未连接");
            JSONObject next = new JSONObject(config.toString());
            if (toggle != null) next.put(toggle, !next.getBoolean(toggle));
            next.put("allowList", new JSONArray(selected));
            ''')
replace_once('.putStringSet("allowList", new HashSet<>(this.allowList))',
             '.putStringSet("allowList", new HashSet<>(selected))')
for key in ("disableAutoCleanNotification", "includeIceBoxDisableApp", "noResponseNotification"):
    replace_once('.putBoolean("' + key + '", this.config.getBoolean("' + key + '"))',
                 '.putBoolean("' + key + '", next.getBoolean("' + key + '"))')
change_block('this.sendBroadcast(new Intent("com.kooritea.fcmfix.update.config"));', 'protected void onResume()', '''config = next;
            allowList = selected;
        } catch (Exception e) {
            Log.e("FCMFix", "保存失败", e);
            new AlertDialog.Builder(this).setTitle("保存失败，已保留原设置")
                    .setMessage(e.getMessage()).setPositiveButton("关闭", null).show();
            return false;
        }
        try {
            sendBroadcast(new Intent("com.kooritea.fcmfix.update.config"));
        } catch (RuntimeException e) {
            Log.e("FCMFix", "配置已保存，刷新通知发送失败", e);
            android.widget.Toast.makeText(this, "配置已保存，通知模块刷新失败", android.widget.Toast.LENGTH_LONG).show();
        }
        for (AppInfo app : appListAdapter.mAppList) app.isAllow = selected.contains(app.packageName);
        appListAdapter.notifyDataSetChanged();
        invalidateOptionsMenu();
        return true;
    }

    @Override
    ''')
change_block("AppInfo appInfo = mAppList.get(position);\n                if(appInfo.isAllow){", "return holder;", '''if (!canEdit() || position == RecyclerView.NO_POSITION || appListAdapter != this) return;
                AppInfo appInfo = mAppList.get(position);
                Set<String> selected = new HashSet<>(allowList);
                if (!selected.remove(appInfo.packageName)) selected.add(appInfo.packageName);
                saveConfig(selected, null);
            });
            ''')
replace_once("MenuItem item = menu.getItem(i);", '''MenuItem item = menu.getItem(i);
            if (item.isCheckable() || "全选包含 FCM 的应用".equals(item.getTitle())) {
                item.setEnabled(canEdit());
            }''')
change_block("for(AppInfo appInfo : appListAdapter.mAppList){", 'if("打开FCM Diagnostics".equals(item.getTitle()))', '''if (!canEdit()) return true;
                    Set<String> selected = new HashSet<>(allowList);
                    for (AppInfo app : appListAdapter.mAppList) {
                        if (app.includeFcm) selected.add(app.packageName);
                    }
                    if (!selected.equals(allowList)) saveConfig(selected, null);
                    return true;
                });
            }
            ''')
for key in ("disableAutoCleanNotification", "includeIceBoxDisableApp", "noResponseNotification"):
    replace_once('''try {
                this.config.put("''' + key + '''", !menuItem.isChecked());
                this.updateConfig();
            } catch (JSONException e) {
                Log.e("onOptionsItemSelected",e.toString());
            }''', 'saveConfig(new HashSet<>(allowList), "' + key + '");')
assert t.count("boolean saved = pref.edit()") == 1
assert t.count("configLoaded = true;") == 1
assert "this.updateConfig();" not in t

p.write_text(t)
print("patched MainActivity.java")

# ---- 4) PowerkeeperFix 上游空指针补丁（部分 ROM 无 Millet 类）----
pp = root / "app/src/main/java/com/kooritea/fcmfix/xposed/PowerkeeperFix.java"
t = pp.read_text()
def guard(m):
    var = m.group(1)
    return m.group(0) + '\n            if (' + var + ' == null) { printLog("PowerkeeperFix: class not found, skip"); return; }'
t2 = re.sub(r'Class<\?>\s+(\w+)\s*=\s*XposedHelpers\.findClassIfExists\([^;]+;', guard, t)
assert t2 != t, "PowerkeeperFix findClassIfExists not found"
pp.write_text(t2)
print("patched PowerkeeperFix.java (null guard)")

# ---- 5) ReconnectManagerFix$7 诊断按钮（GMS Chimera 化后 getWindow 失效，静默化）----
rm = root / "app/src/main/java/com/kooritea/fcmfix/xposed/ReconnectManagerFix.java"
t = rm.read_text()
pat = re.compile(r'(\s*)ViewGroup viewGroup = \(\(Window\)XposedHelpers\.callMethod\(param\.thisObject, "getWindow"\)\)\.getDecorView\(\)\.findViewById\(android\.R\.id\.content\);')
def repl(m):
    ind = m.group(1)
    return '\n'.join([
        ind + 'ViewGroup viewGroup = null;',
        ind + 'try {',
        ind + '    viewGroup = ((Window)XposedHelpers.callMethod(param.thisObject, "getWindow")).getDecorView().findViewById(android.R.id.content);',
        ind + '} catch (Throwable ignored) {',
        ind + '    return;',
        ind + '}',
    ])
t2, n = pat.subn(repl, t, count=1)
assert n == 1, "ReconnectManagerFix getWindow anchor not found"
rm.write_text(t2)
print("patched ReconnectManagerFix.java (diagnostics button guard)")

# ---- 6) AutoStartFix：checkReceiverIfRestricted 外层 setResult(false) 会跳过
#         isRestrictReceiver 内部的 thawUidAsync → 冻结应用拿到“已放行”但投递不进去。
#         在放行前主动解冻目标 UID（thawUid(IILjava/lang/String;)Z）。----
asf = root / "app/src/main/java/com/kooritea/fcmfix/xposed/AutoStartFix.java"
t = asf.read_text()
anchor = 'printLog("BroadcastQueueModernStubImpl.checkReceiverIfRestricted'
idx = t.find(anchor)
assert idx > 0, "AutoStartFix checkReceiverIfRestricted anchor not found"
line_end = t.find('\n', idx)
thaw_lines = [
    'try {',
    '    Object appRec = methodHookParam.args[2];',
    '    int calleeUid = ((Integer) XposedHelpers.getObjectField(appRec, "uid")).intValue();',
    '    Class<?> gmiCls = XposedHelpers.findClass("com.miui.server.greeze.GreezeManagerInternal", classLoader);',
    '    Object gmiInst = XposedHelpers.callStaticMethod(gmiCls, "getInstance");',
    '    if (gmiInst != null) {',
    '        XposedHelpers.callMethod(gmiInst, "thawUid", calleeUid, 1000, "broadcast");',
    '        printLog("[thaw] " + target + " uid=" + calleeUid, false);',
    '    }',
    '} catch (Throwable ignored) {',
    '}',
]
thaw_block = ''.join('\n' + ' ' * 20 + ln for ln in thaw_lines)
t = t[:line_end] + thaw_block + t[line_end:]
asf.write_text(t)
print("patched AutoStartFix.java (thaw uid before setResult(false))")

# 7) Remove two high-volume success logs only. Keep error and thaw diagnostics.
t = asf.read_text()
for line in (
    'printLog("[" + intent.getAction() + "]AutoStartManagerServiceStubImpl.isAllowStartService package_name: " + target, true);',
    'printLog("[" + intent.getAction() + "]checkApplicationAutoStart package_name: " + target, true);',
):
    assert t.count(line) == 1, line
    t = t.replace(line, '// No per-start diagnostic log in system_server.')
asf.write_text(t)

# 8) No GMS diagnostics receiver in this scope. Keep one logcat record, no
# nested log broadcast and no duplicate XposedBridge.log (also logcat).
mod = asf.with_name("XposedModule.java")
t = mod.read_text()
anchor = 'Log.d(TAG, text);'
assert t.count(anchor) == 1
mod.write_text(t.replace(anchor, anchor + '\n        if ("android".equals(getSelfPackageName())) return;'))

# 9) Single-entry cache for repeated BroadcastRecord.intent lookup.
# Always resolve other fields and inherited or shadowed fields as before.
helpers = asf.parent.parent / "libxposed/XposedHelpers.java"
t = helpers.read_text()
anchor = '''public static Object getObjectField(Object obj, String fieldName) {
        try {
            Field field = findField(obj.getClass(), fieldName);'''
assert t.count(anchor) == 1
helpers.write_text(t.replace(anchor, '''private static volatile Field cachedIntentField;

    public static Object getObjectField(Object obj, String fieldName) {
        try {
            Class<?> owner = obj.getClass();
            Field field;
            if ("intent".equals(fieldName)) {
                field = cachedIntentField;
                if (field == null || field.getDeclaringClass() != owner) {
                    field = findField(owner, fieldName);
                    if (field.getDeclaringClass() == owner) cachedIntentField = field;
                }
            } else {
                field = findField(owner, fieldName);
            }'''))
