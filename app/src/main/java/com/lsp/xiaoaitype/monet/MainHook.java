package com.lsp.xiaoaitype.monet;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * 超级小爱输入法莫奈取色（libxposed API 102，作用域 com.xiaomi.type）
 *
 * 原理（基于超级小爱输入法 0.2.1789 反编译）：
 * 键盘是 Compose 自绘，颜色集中在数据类 hq2（默认包，dex 描述符 Lhq2;，KeyboardColors，
 * 50 个 Compose Color long 字段 + 10 个子颜色对象）。
 * tr2（默认包，dex 描述符 Ltr2;；jadx 显示为 defpackage.tr2 仅为其默认包占位前缀，真实类名无包名）持有四套静态实例：d=浅色，e=深色，f=浅色材质(半透明)，g=深色材质。
 * 主题 Composable tr2.a(...) 按浅/深/材质从中选一套经 CompositionLocal 下发。
 *
 * 本模块在输入法 Service onCreate / onCreateInputView 时，
 * 用系统动态色（android.R.color.system_*，随壁纸变化）克隆四套实例并替换静态字段，
 * 因此键盘底/按键/功能键/候选栏/工具栏等全部跟随莫奈取色，浅深两套各自映射。
 * 每次打开键盘都会核对系统色是否变化（换壁纸后自动刷新）。
 */
public class MainHook extends XposedModule {

    private static final String TAG = "XiaoAiTypeMonet";
    private static final String TARGET = "com.xiaomi.type";
    // 剪贴板/常用语面板并非输入法自绘：输入法经框架隐藏接口
    // android.inputmethodservice.InputMethodServiceInjector#showSystemClipBoard
    // 拉起系统剪贴板，界面由 com.miui.phrase（剪切板与常用语）渲染；
    // 输入法仅通过 setMiuiPhraseThemeFollowInputMethod(1=浅/2=深) 同步浅深，
    // 无法传莫奈色。故模块同时作用于 com.miui.phrase 进程做资源色重映射。
    private static final String PHRASE = "com.miui.phrase";

    // hq2 字段顺序 a..z, A..X 对应的语义名（来自 hq2.toString()）
    private static final String[] FIELD_NAMES = {
            "keyboardBackground", "keyboardBackgroundTop", "keyBackgroundDefault",
            "keyBackgroundPressed", "keyBackgroundSpecial", "keyBackgroundEnter",
            "keyBackgroundEnterGradientEnd", "keyTextColor", "keyTextColorSecondary",
            "keyTextColorEnter", "keyHintColor", "phoneT9KeyHintColor",
            "modeSelectorTitleColor", "navBackIconColor", "modeSelectorIconBorderColor",
            "keyBorderDefault", "keyBorderSpecial", "keyBorderEnter", "keyShadowColor",
            "keySpecialShadowColor", "keyEnterShadowColor", "toolbarBackground",
            "toolbarEditItemBackground", "toolbarIconColor", "toolbarIconColorCollapse",
            "symbolLockIndicatorInactive", "bottomBarBackground", "bottomBarIconColor",
            "dividerColor", "topDividerColor", "kaomojiCellPressedBackground",
            "popupSelectorBackgroundColor", "candidateHighlightColor",
            "candidateSelectedBackground", "candidatePressedBackground",
            "candidateExpandIconColor", "candidateDividerColor",
            "candidatePageTabSelectedBackground", "candidatePageItemPressedBackground",
            "candidatePageCardBackground", "candidatePageRowDividerColor",
            "candidatePageTabContainerBackground", "candidatePageDeleteKeyBackground",
            "candidatePageDeleteKeyPressedBackground", "noticeCardPressedBackground",
            "noticeCardPressedOverlay", "modeSelectorAccentColor",
            "modeSelectorUnselectedIconColor", "modeSelectorUnselectedTextColor",
            "modeSelectorIconBackground"
    };
    // 字段名 -> 系统色角色（见 roleColor）
    private static final String[] FIELD_ROLES = {
            "container", "containerLow", "lowest",
            // v1.0.020：回车键与功能键一致（secondaryContainer 浅米黄），
            // 箭头/文字 onSurface 深色；其他 primary 高亮（候选/模式选择等）不动。
            // 注：发送键启用态与回车共用 keyBackgroundEnter 字段，颜色层无法区分，
            // 发送键将随回车一同变浅米黄（禁用态资源色映射不变）。
            "secondaryContainer", "secondaryContainer", "secondaryContainer",
            "secondaryContainer", "onSurface", "onSurface",
            "onSurface", "onSurface", "onSurface",
            "onSurface", "onSurface", "outline",
            "outlineVariant", "outlineVariant", "secondaryContainer", "keep",
            "keep", "keep", "container",
            "onSurface", "onSurfaceVariant", "onSurfaceVariant",
            "secondaryContainer", "container", "onSurface",
            "onSurface", "outlineVariant", "onSurface",
            "lowest", "primary",
            "secondaryContainer", "secondaryContainer",
            "onSurfaceVariant", "outlineVariant",
            "primary", "secondaryContainer",
            "lowest", "onSurface",
            "containerHigh", "secondaryContainer",
            "onSurface", "secondaryContainer",
            "containerHigh", "primary",
            "onSurfaceVariant", "onSurfaceVariant",
            "primary"
    };
    // 这些背景字段强制不透明（原值是半透明灰，叠在莫奈底色上会太淡）
    private static final boolean[] FORCE_OPAQUE = new boolean[FIELD_NAMES.length];
    // 键盘整体背景字段：材质版 f/g 中原值为 0（全透明，靠窗口/毛玻璃背板透出灰底），
    // v1.0.002 克隆时 orig==0 被原样保留，导致键盘底仍是灰色。必须即使为 0 也填莫奈色。
    private static final boolean[] BG_FIELDS = new boolean[FIELD_NAMES.length];
    // 工具栏等图标字段：原 alpha 偏低（0x99），在莫奈底色上发灰，提高不透明度下限
    private static final boolean[] ICON_FIELDS = new boolean[FIELD_NAMES.length];
    static {
        String[] opaque = {"keyBackgroundSpecial", "candidateSelectedBackground",
                "candidatePageDeleteKeyBackground", "candidatePageCardBackground",
                "candidatePageTabContainerBackground", "noticeCardPressedBackground",
                "keyBackgroundEnter", "keyBackgroundEnterGradientEnd", "keyBorderEnter"};
        String[] bg = {"keyboardBackground", "keyboardBackgroundTop", "toolbarBackground",
                "bottomBarBackground", "topDividerColor"};
        String[] icons = {"toolbarIconColor", "toolbarIconColorCollapse",
                "candidateExpandIconColor", "modeSelectorUnselectedIconColor",
                "modeSelectorUnselectedTextColor", "bottomBarIconColor", "navBackIconColor"};
        for (int i = 0; i < FIELD_NAMES.length; i++) {
            for (String s : opaque) if (s.equals(FIELD_NAMES[i])) FORCE_OPAQUE[i] = true;
            for (String s : bg) if (s.equals(FIELD_NAMES[i])) { BG_FIELDS[i] = true; FORCE_OPAQUE[i] = true; }
            for (String s : icons) if (s.equals(FIELD_NAMES[i])) ICON_FIELDS[i] = true;
        }
    }

    // 发送键禁用态资源色（key_bg_send_disabled_* / key_text_send_disabled_*）的拦截映射，
    // 在 apply() 时按当前系统色填充：资源 id -> 替换色
    private final Map<Integer, Integer> resourceColorOverrides = new HashMap<>();

    private ClassLoader hostLoader;
    private final Map<String, Object> originals = new HashMap<>();
    private String lastSignature = "";

    // com.miui.phrase 面板：当前系统色（浅/深各一套），后台线程初始化后填充
    private volatile int[] phraseLight;
    private volatile int[] phraseDark;
    private volatile Context phraseCtx;
    private volatile boolean phraseInitDone;
    private volatile boolean phraseInitRunning;
    private volatile long phraseInitLastTry;
    // 初始化线程标记：该线程内的 getColor 必须原样放行，防初始化递归（v1.0.006 事故）
    private final ThreadLocal<Boolean> phraseInitThread = new ThreadLocal<>();
    private final java.util.concurrent.atomic.AtomicInteger phraseResHits =
            new java.util.concurrent.atomic.AtomicInteger();
    private volatile ClassLoader phraseLoader;
    private final java.util.concurrent.atomic.AtomicInteger phrasePanelHits =
            new java.util.concurrent.atomic.AtomicInteger();
    // v1.0.009：PopupWindow 全局 show 触发只装一次（type 进程内 phrase/type
    // 两个 onPackageReady 都可能触发）；show 类名日志按类限流（每类只记首次）
    private final java.util.concurrent.atomic.AtomicBoolean popupShowHooked =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.Set<String> popupShowSeen =
            java.util.Collections.newSetFromMap(
                    new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    // v1.0.010 抗后刷：疑似第三方模块 HyperChanger 的剪贴板玻璃样式在重染后
    // 把面板刷回灰玻璃。给面板根 View 装监听（layout/attach/globalLayout），
    // 检测到原灰色值再染；已染莫奈色不在原色表内，幂等自然停止。
    private final java.util.Set<android.view.View> panelWatched =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private final java.util.concurrent.atomic.AtomicBoolean panelRecoloring =
            new java.util.concurrent.atomic.AtomicBoolean();
    private volatile long panelWatchLastRun;
    // v1.0.011：面板 View 树 dump 只打首次（诊断背景层 null 采样）
    private final java.util.concurrent.atomic.AtomicBoolean panelTreeDumped =
            new java.util.concurrent.atomic.AtomicBoolean();
    // v1.0.014：延迟 dump 只打首次。v1.0.013 真机 dump 在加载态触发
    // （recycler_view 0x0、clipboard_loading 可见、条目未加载），dump 里
    // 没有条目卡片节点，看不到白层在哪。改为面板打开后 1500ms 再 dump
    // 完整树（含已 attach 条目子树，含 foreground/elevation）。
    private final java.util.concurrent.atomic.AtomicBoolean panelTreeDelayedDumped =
            new java.util.concurrent.atomic.AtomicBoolean();
    // v1.0.012：卡片漏染修复。面板底/胶囊已生效但条目卡片有的奶白有的纯白：
    // 适配器类由框架另一 ClassLoader 加载进 type 进程，onBindViewHolder Hook
    // 装在另一份类拷贝上大概率从未触发（且旧代码 itemView 反射未
    // setAccessible，holder 类非 public 时静默失败）；遍历重染的时序又覆盖
    // 不了 bind 后被 Adapter 重置为 selector 白色的条目。改为在面板子树内
    // 给 RecyclerView/ListView 注册子 View attach 监听（框架类，与 ClassLoader
    // 无关），条目每次 attach/bind 后无条件强制卡片背景；watch 判定同步扩展
    // 到卡片层，滚动漏染也能被 layout 监听补上。
    private final java.util.Set<android.view.View> listWatched =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private final java.util.concurrent.atomic.AtomicInteger adapterBindHits =
            new java.util.concurrent.atomic.AtomicInteger();
    // v1.0.013：卡片染后回退修复。真机 v1.0.012：前面几条卡片闪一下奶白
    // 又变回纯白，后面条目奶白——attach 时机染得太早，Adapter 随后 bind/
    // 状态刷新把背景重置为白色 selector。对策三层：
    // 1) 条目 attach/bind 后延迟序列 post/100/300/800ms 多次强制（幂等，
    //    已是莫奈色跳过，不闪烁）；
    // 2) 标记实例拦截：已识别为面板条目卡片的 View 记入 WeakHashMap，
    //    Hook View.setBackground/setBackgroundResource/setBackgroundColor
    //    仅对标记实例生效——Adapter 再刷白色 selector 时当场替换为莫奈
    //    drawable。Hook 本身装在框架 View 类上（无法按实例装），但回调
    //    第一步只查标记集合，未标记一律原样放行；我们自己 setBackground
    //    时用 ThreadLocal 标记放行，防递归（v1.0.006 教训）；
    // 3) 面板 watch 持续检测卡片白回退并补染（既有，限流 250ms）。
    private final java.util.Set<android.view.View> cardMarked =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private final java.util.concurrent.atomic.AtomicBoolean cardBgHooked =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final ThreadLocal<Boolean> cardBgSelf = new ThreadLocal<>();
    private final java.util.concurrent.atomic.AtomicInteger cardRecolorHits =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger cardRevertHits =
            new java.util.concurrent.atomic.AtomicInteger();
    // v1.0.015：延迟 dump 实证卡片 clipboard_item_layout 1092x176，
    // bg=GradientDrawable color=#ffffffff、fg=null——白层就是卡片背景
    // drawable 本身被刷回白色。View.setBackground 等拦截挡不住 Adapter
    // 对已有 drawable 直接 setColor(int)/setColors(int[]) 改色（闪奶白
    // 后变白正是如此）。把我们给卡片设置的莫奈 drawable 实例记入
    // WeakHashMap（值=期望莫奈色），Hook GradientDrawable/ColorDrawable
    // 的 setColor/setColors，仅标记实例且目标色非期望色时改写参数；
    // 未标记一律原样放行（回调第一步查集合），自己设置 ThreadLocal 放行。
    private final java.util.Map<android.graphics.drawable.Drawable, Integer>
            cardDrawables = new java.util.WeakHashMap<>();
    private final java.util.concurrent.atomic.AtomicInteger cardDrawableRevertHits =
            new java.util.concurrent.atomic.AtomicInteger();
    // v1.0.016：真机 v1.0.015 仍闪奶白后变白。标记 View/drawable 拦截均未
    // 挡住，推测 Adapter 每次 bind 新建/克隆 drawable 或经未标记路径设置，
    // 拦截层追不上。改蛮力持续重染：面板显示期间主线程 Handler 每 400ms
    // 遍历面板子树强制卡片层背景为莫奈色（幂等，已是莫奈色跳过）；
    // dismiss/不可见/超时自停。既有拦截保留。遍历节点有限（面板子树
    // 数百节点），400ms 一次主线程开销可接受；全部 try/catch。
    private final android.os.Handler panelTimerHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile android.view.View panelTimerRoot;
    private volatile Object panelTimerPopup;
    private volatile android.graphics.drawable.Drawable panelTimerWinBg;
    private volatile Runnable panelTimerTask;
    private final java.util.concurrent.atomic.AtomicInteger panelTimerHits =
            new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger panelTimerRuns =
            new java.util.concurrent.atomic.AtomicInteger();
    // v1.0.026 探针第 1 步（只打日志）：工具栏 MI logo 三条路线
    // （getValue 改写/混淆 Composable Hook/getXml 替换解析器）均冷启动崩溃，
    // 新方案第一步只验证 Hook Resources.getXml 本身安全：命中
    // ic_toolbar_apps 只计数打日志、原样 proceed，绝不改返回值，图标不变。
    // 资源 id 首次命中拦截时用宿主 Resources.getIdentifier 解析并缓存
    // （getIdentifier 不经 getXml，无递归；ThreadLocal 标记再加一层保险；
    // 不读系统色、不做同步懒初始化，避开 v1.0.006 递归教训）。
    private final java.util.concurrent.atomic.AtomicBoolean probeGetXmlHooked =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicInteger probeGetXmlHits =
            new java.util.concurrent.atomic.AtomicInteger();
    private volatile int probeIconId = -1;
    private final ThreadLocal<Boolean> probeSelf = new ThreadLocal<>();
    // v1.0.027 探针第 2 步（同图替换）：实测 v1.0.026 强停冷启动
    // 不崩。本版命中 ic_toolbar_apps 时返回模块包内与原图完全相同的
    // vector（res/drawable/probe_toolbar_apps.xml，aapt2 编译）的
    // 二进制 XmlResourceParser，验证 parser 替换机制安全，图标外观
    // 应一模一样。模块 Resources 缓存复用，XmlResourceParser 不可
    // 复用、每次命中新建；模块资源 id 用 getIdentifier 查模块包。
    private volatile android.content.res.Resources probeModuleRes;
    private volatile int probeModuleIconId = -1;
    private final java.util.concurrent.atomic.AtomicInteger probeReplacedHits =
            new java.util.concurrent.atomic.AtomicInteger();

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (PHRASE.equals(param.getPackageName())) {
            phraseLoader = param.getClassLoader();
            hookPhrase();
            return;
        }
        if (!TARGET.equals(param.getPackageName())) return;
        hostLoader = param.getClassLoader();
        try {
            Class<?> svc = loadHostClass(false, "com.mi.ime.MiInputMethodService");
            hook(svc.getDeclaredMethod("onCreate")).intercept(chain -> {
                Object r = chain.proceed();
                try { apply((Context) chain.getThisObject()); }
                catch (Throwable ignored) {}
                return r;
            });
            hook(svc.getDeclaredMethod("onCreateInputView")).intercept(chain -> {
                try { apply((Context) chain.getThisObject()); }
                catch (Throwable ignored) {}
                return chain.proceed();
            });
            log(Log.INFO, TAG, "hooks installed");
        } catch (Throwable t) {
            log(Log.WARN, TAG, "hook MiInputMethodService failed", t);
        }
        // 发送键禁用态可能走资源色 key_bg_send_disabled_*（原值半透明灰 #335c6570），
        // 拦截 Resources.getColor 返回莫奈色（保留半透明禁用感）
        try {
            hook(android.content.res.Resources.class
                    .getDeclaredMethod("getColor", int.class, android.content.res.Resources.Theme.class))
                    .intercept(chain -> {
                        try {
                            Integer override = resourceColorOverrides.get((Integer) chain.getArg(0));
                            if (override != null) return override;
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            hook(android.content.res.Resources.class.getDeclaredMethod("getColor", int.class))
                    .intercept(chain -> {
                        try {
                            Integer override = resourceColorOverrides.get((Integer) chain.getArg(0));
                            if (override != null) return override;
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
        } catch (Throwable t) {
            log(Log.WARN, TAG, "hook Resources.getColor failed", t);
        }
        // v1.0.026 探针：只打日志的 getXml Hook（见 installProbeGetXmlHook）
        installProbeGetXmlHook();
        // 兜底：Application 就绪后也尝试一次（设置页预览等场景）
        try {
            hook(Application.class.getDeclaredMethod("onCreate")).intercept(chain -> {
                Object r = chain.proceed();
                try { apply((Context) chain.getThisObject()); }
                catch (Throwable ignored) {}
                return r;
            });
        } catch (Throwable t) {
            log(Log.WARN, TAG, "hook Application failed", t);
        }
    }

    /**
     * v1.0.026 探针第 1 步：Hook Resources.getXml(int)，命中工具栏图标
     * ic_toolbar_apps 时只计数 + 打日志，原样 proceed 返回，绝不改返回值。
     * 目的：验证 getXml Hook 本身在冷启动/组合期不崩、确认命中时机与次数，
     * 为第 2 步同图替换（返回模块自有二进制 vector 解析器）探路。
     * 安全：全部 try/catch(Throwable)，异常原样 proceed；资源 id 解析走
     * getIdentifier（不经 getXml）+ ThreadLocal 重入标记；不读系统色、
     * 不同步懒初始化（v1.0.006 教训）；只装一次。
     */
    private void installProbeGetXmlHook() {
        if (!probeGetXmlHooked.compareAndSet(false, true)) return;
        try {
            hook(android.content.res.Resources.class.getDeclaredMethod("getXml", int.class))
                    .intercept(chain -> {
                        try {
                            if (!Boolean.TRUE.equals(probeSelf.get())) {
                                int id = (Integer) chain.getArg(0);
                                if (probeIconId < 0) {
                                    probeSelf.set(Boolean.TRUE);
                                    try {
                                        android.content.res.Resources res =
                                                (android.content.res.Resources) chain.getThisObject();
                                        probeIconId = res.getIdentifier(
                                                "ic_toolbar_apps", "drawable", TARGET);
                                        log(Log.INFO, TAG, "probe getXml icon id resolved="
                                                + probeIconId + " (0x"
                                                + Integer.toHexString(probeIconId) + ")");
                                    } finally {
                                        probeSelf.remove();
                                    }
                                }
                                boolean hit = probeIconId != 0 && id == probeIconId;
                                if (!hit && probeIconId == 0) {
                                    // id 解析不到时按条目名兜底（同样只打日志）
                                    probeSelf.set(Boolean.TRUE);
                                    try {
                                        android.content.res.Resources res =
                                                (android.content.res.Resources) chain.getThisObject();
                                        hit = "ic_toolbar_apps".equals(
                                                res.getResourceEntryName(id));
                                    } catch (Throwable ignored) {
                                    } finally {
                                        probeSelf.remove();
                                    }
                                }
                                if (hit) {
                                    int n = probeGetXmlHits.incrementAndGet();
                                    if (n <= 50 || n % 20 == 0) {
                                        log(Log.INFO, TAG, "probe getXml hit ic_toolbar_apps"
                                                + " id=" + id + " (0x"
                                                + Integer.toHexString(id) + ")"
                                                + " count=" + n
                                                + " thread=" + Thread.currentThread().getName());
                                    }
                                    // v1.0.027 同图替换：返回模块自有二进制
                                    // vector 解析器（与原图完全相同）；
                                    // 任一步异常都落回下方原样 proceed。
                                    Object replaced = probeReplacementParser();
                                    if (replaced != null) {
                                        int m = probeReplacedHits.incrementAndGet();
                                        if (m <= 50 || m % 20 == 0) {
                                            log(Log.INFO, TAG, "probe getXml replaced"
                                                    + " ic_toolbar_apps count=" + m);
                                        }
                                        return replaced;
                                    }
                                }
                            }
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            log(Log.INFO, TAG, "probe getXml hook installed");
        } catch (Throwable t) {
            log(Log.WARN, TAG, "probe getXml hook failed", t);
        }
    }

    /**
     * v1.0.027 同图替换 / v1.0.029 包可见性修复：取模块 Resources 并
     * 新建 probe_toolbar_apps 的二进制 XmlResourceParser（每次命中
     * 新建，parser 不可复用）。
     * v1.0.028 真机日志：getXml 命中 ic_toolbar_apps 正确，但
     * createPackageContext(模块包) 在宿主进程因包可见性抛
     * PackageManager.NameNotFoundException，每次回退原图。
     * v1.0.029 改走 libxposed getModuleApplicationInfo().sourceDir
     * 拿模块 APK 路径，反射 AssetManager.addAssetPath 构造模块
     * Resources，不经 PackageManager 查包名。getIdentifier/getXml
     * 均在 probeSelf 标记下执行防递归（模块 Resources.getXml 同样
     * 被 Hook，标记命中时拦截器第一步即原样放行）。不读系统色、
     * 不同步懒初始化其他状态；全部 try/catch，任一步失败返回
     * null，调用方原样 proceed 回退原四宫格。
     */
    private Object probeReplacementParser() {
        probeSelf.set(Boolean.TRUE);
        try {
            android.content.res.Resources modRes = probeModuleRes;
            if (modRes == null) {
                android.content.pm.ApplicationInfo ai = getModuleApplicationInfo();
                if (ai == null || ai.sourceDir == null) return null;
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object app = at.getMethod("currentApplication").invoke(null);
                if (!(app instanceof Context)) return null;
                android.content.res.Resources hostRes =
                        ((Context) app).getResources();
                android.content.res.AssetManager am =
                        android.content.res.AssetManager.class
                                .getDeclaredConstructor().newInstance();
                Method addAssetPath = android.content.res.AssetManager.class
                        .getDeclaredMethod("addAssetPath", String.class);
                addAssetPath.setAccessible(true);
                int cookie = (Integer) addAssetPath.invoke(am, ai.sourceDir);
                if (cookie == 0) return null;
                modRes = new android.content.res.Resources(am,
                        hostRes.getDisplayMetrics(),
                        hostRes.getConfiguration());
                probeModuleRes = modRes;
                log(Log.INFO, TAG, "probe module resources ready via assetpath "
                        + ai.sourceDir);
            }
            if (probeModuleIconId < 0) {
                probeModuleIconId = modRes.getIdentifier(
                        "probe_toolbar_apps", "drawable",
                        "com.lsp.xiaoaitype.monet");
                log(Log.INFO, TAG, "probe module icon id resolved="
                        + probeModuleIconId + " (0x"
                        + Integer.toHexString(probeModuleIconId) + ")");
            }
            if (probeModuleIconId == 0) return null;
            return modRes.getXml(probeModuleIconId);
        } catch (Throwable t) {
            try {
                log(Log.WARN, TAG, "probe replacement failed, fallback original", t);
            } catch (Throwable ignored) {}
            return null;
        } finally {
            probeSelf.remove();
        }
    }

    /**
     * com.miui.phrase（剪切板与常用语）进程分支。
     * 基于 com.miui.phrase 5.7.4 (versionCode 10274) 反编译实证：
     * 面板是 View 布局（layout/clipboard_pop_view.xml）+ drawable 资源色，
     * 不是 Compose 硬编码。关键颜色资源（浅/深两套 values/colors.xml）：
     *   面板底 input_method_clipboard_background_color #e5e6e7 / #18191b
     *     （layout 根背景 + drawable/system_clipboard_top_round_bg、
     *      input_method_pop_view_bg 的 solid）
     *   条目卡片 input_method_clipboard_phrase_item_bg #99ffffff / #24ffffff
     *     及 hyper_material 版 #99ffffff / #33ffffff
     *     （drawable/input_method_clipboard_item_normal_bg 等 solid）
     *   胶囊轨道 input_method_clipboard_pop_view_title_background_color
     *     #ffffff / #24ffffff（drawable/clipboard_view_title_bg solid）
     *   胶囊选中 input_method_clipboard_phrase_tab_selected_color
     *     #0d000000 / #1fffffff（drawable/clipboard_title_selected solid，
     *     原为半透明黑/白叠加，映射时强制不透明 secondaryContainer）
     *   文字 input_method_main_text_color / input_method_text_color /
     *     phrase_list_text_color / select_tab_* 等；图标
     *     input_method_bottom_icon_color / phrase_icon_color；
     *   蓝强调 input_method_bottom_function_check_state #0d84ff 等。
     *
     * 精准 Hook 两层（v1.0.005）：
     * 1) Resources.getColor 双重载按资源 id 精确映射（代码里 getColor 调用），
     *    命中精确表直接返回莫奈色，不再走通用灰阶重映射，避免双重映射；
     *    未命中才走 v1.0.004 通用层兜底。
     * 2) TypedArray.getColor / getColorStateList 按原始色值精确匹配映射：
     *    drawable <solid> 与 layout textColor/background 膨胀时颜色经
     *    TypedArray 取值，不经过 Resources.getColor，通用层覆盖不到；
     *    此层只认上表已知色值，未知色原样返回，不做通用重映射。
     */
    // 资源名 -> {浅色角色, 深色角色, 是否强制不透明}
    private static final Object[][] PHRASE_ID_MAP = {
            {"input_method_clipboard_background_color", "container", "container", true},
            {"input_method_clipboard_input_bg_color", "container", "container", true},
            {"input_method_clipboard_phrase_item_bg", "containerLow", "containerHigh", false, 0x99, 0x24},
            {"input_method_clipboard_hyper_material_phrase_item_bg", "containerLow", "containerHigh", false, 0x99, 0x33},
            {"input_method_clipboard_phrase_tab_selected_color", "secondaryContainer", "secondaryContainer", true},
            {"input_method_clipboard_pop_view_title_background_color", "containerLow", "containerLow", true},
            {"input_bottom_background_color", "container", "container", true},
            {"input_method_background_color", "containerLow", "container", true},
            {"phrase_list_bg_color", "containerLow", "container", true},
            {"list_item_bg_color_normal", "containerLow", "containerHigh", true},
            {"window_bg_color", "containerLow", "container", true},
            {"phrase_edit_background_color", "container", "container", true},
            {"floating_popup_container_bg", "containerLow", "containerHigh", true},
            {"input_method_main_text_color", "onSurface", "onSurface", false, 0xFF, 0xE5},
            {"input_method_text_color", "onSurface", "onSurface", false, 0xFF, 0xE6},
            {"phrase_list_text_color", "onSurface", "onSurface", false, 0xFF, 0xE6},
            {"select_tab_text_select_color_clipboard_title", "onSurface", "onSurface", false},
            {"unselected_tab_text_color", "onSurface", "onSurface", false},
            {"secondary_text_color", "onSurfaceVariant", "onSurfaceVariant", false, 0x99, 0x7F},
            {"select_tab_text_color_clipboard_title", "onSurfaceVariant", "onSurfaceVariant", false, 0x99, 0x80},
            {"phrase_list_bottom_text_color", "onSurfaceVariant", "onSurfaceVariant", false, 0x99, 0x80},
            {"input_method_no_content_text_color", "onSurfaceVariant", "onSurfaceVariant", false, 0x4D, 0xFF},
            {"input_method_bottom_icon_color", "onSurfaceVariant", "onSurfaceVariant", false},
            {"phrase_icon_color", "onSurfaceVariant", "onSurfaceVariant", false},
            {"input_method_clipboard_division_line_color", "onSurface", "onSurface", false, 0x1A, 0x1A},
            {"phrase_list_divider_color", "onSurface", "onSurface", false, 0x1A, 0x1A},
            {"input_method_bottom_function_check_state", "primary", "primary", false},
            {"input_method_clipboard_check_more_view_text", "primary", "primary", false},
            {"input_method_clipboard_tips_view_text_color", "primary", "primary", false},
    };
    // 原始色值 -> {浅色角色(null=浅色保留), 深色角色(null=深色保留), 是否强制不透明}
    // 供 TypedArray 层（drawable/layout 膨胀）精确匹配；白/黑在浅深下语义不同，按 uiMode 分流
    private static final Map<Integer, Object[]> PHRASE_VALUE_MAP = new HashMap<>();
    static {
        Object[][] v = {
                {0xFFE5E6E7, "container", null, true},
                {0xFAE5E6E7, "container", null, true},
                {0xFF18191B, null, "container", true},
                {0xFA2A2D32, null, "container", true},
                {0x99FFFFFF, "containerLow", null, false},
                {0x24FFFFFF, null, "containerHigh", true},
                {0x33FFFFFF, null, "containerHigh", true},
                {0x0D000000, "secondaryContainer", null, true},
                {0x1FFFFFFF, null, "secondaryContainer", true},
                {0xFFFFFFFF, "containerLow", "onSurface", false},
                {0xFF000000, "onSurface", "container", false},
                {0xE6FFFFFF, null, "onSurface", false},
                {0xCC000000, "onSurface", null, false},
                {0x99000000, "onSurfaceVariant", null, false},
                {0x80FFFFFF, null, "onSurfaceVariant", false},
                {0xB3FFFFFF, null, "onSurface", false},
                {0x4D000000, "onSurfaceVariant", null, false},
                {0xFF3482FF, "primary", "primary", false},
                {0xFF0D84FF, "primary", null, false},
                {0xFF277AF7, null, "primary", false},
                {0xFFEDEFF2, "container", null, true},
                {0xFF171819, null, "container", true},
                {0xFFF7F7F7, "containerLow", null, true},
                {0xFFEEF0F1, "container", null, true},
                {0xFF2C2C2C, null, "container", true},
                {0xFF242424, null, "container", true},
                {0xFF2C2C2E, null, "container", true},
                {0x1A000000, "onSurface", null, false},
                {0x1AFFFFFF, null, "onSurface", false},
                {0x1E000000, "onSurface", null, false},
                {0x0F000000, "onSurface", null, false},
                {0x14FFFFFF, null, "onSurface", false},
                {0x23FFFFFF, null, "onSurface", false},
        };
        for (Object[] e : v) PHRASE_VALUE_MAP.put((Integer) e[0], new Object[]{e[1], e[2], e[3]});
    }
    // 资源 id -> PHRASE_ID_MAP 行，Application 就绪后按名解析填充
    private final Map<Integer, Object[]> phraseIdOverrides =
            new java.util.concurrent.ConcurrentHashMap<>();

    private boolean phraseNight() {
        return phraseCtx != null && (phraseCtx.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** 精确映射一行 {浅角色,深角色,强制不透明} + 原 alpha -> 莫奈色；角色为 null 返回 null */
    private Integer phraseExactColor(Object[] row, int origAlpha) {
        return phraseExactColor(row, origAlpha, phraseNight());
    }

    private Integer phraseExactColor(Object[] row, int origAlpha, boolean night) {
        String role = (String) row[night ? 1 : 0];
        if (role == null) return null;
        int[] colors = night ? phraseDark : phraseLight;
        if (colors == null) return null;
        int alpha = Boolean.TRUE.equals(row[2]) ? 0xFF : origAlpha;
        if (!Boolean.TRUE.equals(row[2]) && row.length > 4)
            alpha = (Integer) row[night ? 4 : 3];
        if (alpha == 0) alpha = 0xFF;
        return (alpha << 24) | (roleColor(role, colors) & 0x00FFFFFF);
    }

    /**
     * 面板在输入法进程内渲染（框架把 com.miui.phrase 代码/资源加载进
     * com.xiaomi.type 进程），初始化不能只等 Application.onCreate。
     *
     * v1.0.006 事故根因：ensurePhraseInit() 在每个拦截回调里同步执行，
     * 其 refreshPhraseColors()->systemColors()->ctx.getColor() 又命中
     * Resources.getColor 拦截 -> 再次 ensurePhraseInit()；synchronized
     * 同线程可重入且 phraseInitDone 尚未置位，于是无限递归
     * StackOverflow，输入法进程反复崩溃无法唤出。
     *
     * v1.0.007 安全版：初始化只在后台线程执行一次，拦截回调只做
     * 非阻塞 kick（节流 2s）；初始化线程内的 getColor 原样放行；
     * 初始化未完成时所有拦截原样返回，绝不阻塞/崩溃输入法。
     */
    private void kickPhraseInit() {
        try {
            if (phraseInitDone || phraseInitRunning) return;
            long now = System.currentTimeMillis();
            if (now - phraseInitLastTry < 2000) return;
            phraseInitLastTry = now;
            phraseInitRunning = true;
            Thread t = new Thread(() -> {
                phraseInitThread.set(Boolean.TRUE);
                try {
                    doPhraseInit();
                } catch (Throwable ignored) {
                } finally {
                    phraseInitThread.remove();
                    phraseInitRunning = false;
                }
            }, "XiaoAiTypeMonet-init");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
            phraseInitRunning = false;
        }
    }

    private boolean inPhraseInit() {
        return Boolean.TRUE.equals(phraseInitThread.get());
    }

    private void doPhraseInit() {
        try {
            if (phraseCtx == null) {
                Class<?> at = Class.forName("android.app.ActivityThread");
                Object app = at.getMethod("currentApplication").invoke(null);
                if (app instanceof Context) phraseCtx = (Context) app;
            }
            if (phraseCtx == null) return; // Application 未就绪，节流后下次再试
            refreshPhraseColors();
            android.content.res.Resources res = phraseCtx.getResources();
            try {
                res = phraseCtx.createPackageContext(PHRASE,
                        Context.CONTEXT_IGNORE_SECURITY).getResources();
            } catch (Throwable ignored) {
            }
            Map<Integer, Object[]> tmp = new HashMap<>();
            for (Object[] row : PHRASE_ID_MAP) {
                int id = res.getIdentifier((String) row[0], "color", PHRASE);
                if (id != 0) tmp.put(id, java.util.Arrays.copyOfRange(row, 1, row.length));
            }
            phraseIdOverrides.clear();
            phraseIdOverrides.putAll(tmp);
            phraseInitDone = true;
            log(Log.INFO, TAG, "phrase exact ids=" + phraseIdOverrides.size()
                    + " pkg=" + phraseCtx.getPackageName());
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "phrase init failed", t); } catch (Throwable ignored) {}
        }
    }

    /** 资源 id 精确映射；未初始化/未命中/异常一律返回 null（调用方原样放行） */
    private Integer phraseOverrideForId(Object arg) {
        try {
            if (!phraseInitDone || inPhraseInit()) return null;
            Object[] row = phraseIdOverrides.get((Integer) arg);
            if (row == null) return null;
            Integer c = phraseExactColor(row, 0xFF);
            if (c != null) {
                int n = phraseResHits.incrementAndGet();
                if (n == 1 || n % 20 == 0) log(Log.INFO, TAG, "phrase res hits=" + n);
            }
            return c;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** v1.0.019: phrase 资源拦截只作用于 phrase 包资源或面板显示期间，
     *  防止在 type 进程内波及键盘自身资源色（v1.0.018 白色->containerLow
     *  经 TypedArray/通用灰阶把键盘背景改浅）。 */
    private boolean phraseResAllowed(Object resObj, Object idArg) {
        try {
            if (panelTimerTask != null) return true;
            if (resObj instanceof android.content.res.Resources && idArg instanceof Integer) {
                String pkg = ((android.content.res.Resources) resObj)
                        .getResourcePackageName((Integer) idArg);
                return PHRASE.equals(pkg);
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void hookPhrase() {
        // v1.0.007 安全原则：所有回调 try/catch(Throwable)，异常/未初始化
        // 一律原样放行；不装任何全局绘制层 Hook（View/TextView/Drawable）。
        try {
            hook(Application.class.getDeclaredMethod("onCreate")).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    if (phraseCtx == null) phraseCtx = (Context) chain.getThisObject();
                    kickPhraseInit();
                } catch (Throwable ignored) {
                }
                return r;
            });
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook phrase Application failed", t); }
            catch (Throwable ignored) {}
        }
        // 代码路径：按资源 id 精确映射优先，未命中走通用灰阶兜底
        try {
            hook(android.content.res.Resources.class
                    .getDeclaredMethod("getColor", int.class, android.content.res.Resources.Theme.class))
                    .intercept(chain -> {
                        try { kickPhraseInit(); } catch (Throwable ignored) {}
                        Integer c = phraseResAllowed(chain.getThisObject(), chain.getArg(0)) ? phraseOverrideForId(chain.getArg(0)) : null;
                        if (c != null) return c;
                        Object orig = chain.proceed();
                        try {
                            if (phraseInitDone && !inPhraseInit()
                                    && phraseResAllowed(chain.getThisObject(), chain.getArg(0)))
                                return remapPhraseColor((Integer) orig);
                        } catch (Throwable ignored) {
                        }
                        return orig;
                    });
            hook(android.content.res.Resources.class.getDeclaredMethod("getColor", int.class))
                    .intercept(chain -> {
                        try { kickPhraseInit(); } catch (Throwable ignored) {}
                        Integer c = phraseResAllowed(chain.getThisObject(), chain.getArg(0)) ? phraseOverrideForId(chain.getArg(0)) : null;
                        if (c != null) return c;
                        Object orig = chain.proceed();
                        try {
                            if (phraseInitDone && !inPhraseInit()
                                    && phraseResAllowed(chain.getThisObject(), chain.getArg(0)))
                                return remapPhraseColor((Integer) orig);
                        } catch (Throwable ignored) {
                        }
                        return orig;
                    });
            hook(android.content.res.Resources.class.getDeclaredMethod("getColorStateList",
                    int.class, android.content.res.Resources.Theme.class))
                    .intercept(chain -> {
                        try { kickPhraseInit(); } catch (Throwable ignored) {}
                        Object r = chain.proceed();
                        try {
                            if (phraseInitDone && !inPhraseInit()
                                    && r instanceof android.content.res.ColorStateList) {
                                android.content.res.ColorStateList csl =
                                        (android.content.res.ColorStateList) r;
                                if (!phraseResAllowed(chain.getThisObject(), chain.getArg(0)))
                                    return r;
                                Integer c = phraseOverrideForId(chain.getArg(0));
                                if (c != null)
                                    return android.content.res.ColorStateList.valueOf(c);
                                return android.content.res.ColorStateList.valueOf(
                                        remapPhraseColor(csl.getDefaultColor()));
                            }
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook phrase Resources failed", t); }
            catch (Throwable ignored) {}
        }
        // 膨胀路径：drawable <solid> / layout 颜色经 TypedArray 取值，
        // 按原始色值精确匹配（只认已知色值，不做通用重映射）
        try {
            hook(android.content.res.TypedArray.class
                    .getDeclaredMethod("getColor", int.class, int.class))
                    .intercept(chain -> {
                        try { kickPhraseInit(); } catch (Throwable ignored) {}
                        Object orig = chain.proceed();
                        try {
                            if (phraseInitDone && !inPhraseInit() && panelTimerTask != null) {
                                Object[] row = PHRASE_VALUE_MAP.get((Integer) orig);
                                if (row != null) {
                                    Integer c = phraseExactColor(row, (Integer) orig >>> 24);
                                    if (c != null) return c;
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return orig;
                    });
            hook(android.content.res.TypedArray.class
                    .getDeclaredMethod("getColorStateList", int.class))
                    .intercept(chain -> {
                        try { kickPhraseInit(); } catch (Throwable ignored) {}
                        Object r = chain.proceed();
                        try {
                            if (phraseInitDone && !inPhraseInit() && panelTimerTask != null
                                    && r instanceof android.content.res.ColorStateList) {
                                android.content.res.ColorStateList csl =
                                        (android.content.res.ColorStateList) r;
                                int orig = csl.getDefaultColor();
                                Object[] row = PHRASE_VALUE_MAP.get(orig);
                                if (row != null) {
                                    Integer c = phraseExactColor(row, orig >>> 24);
                                    if (c != null)
                                        return android.content.res.ColorStateList.valueOf(c);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        return r;
                    });
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook phrase TypedArray failed", t); }
            catch (Throwable ignored) {}
        }
        kickPhraseInit();
        hookPhrasePanel();
        try { log(Log.INFO, TAG, "phrase hooks installed"); } catch (Throwable ignored) {}
    }

    /**
     * v1.0.008 精准重染：资源/TypedArray 拦截未命中面板绘制（面板在 type
     * 进程内由框架加载 phrase 代码渲染，颜色可能经 native 膨胀/缓存 drawable
     * 取值）。改为 Hook 面板显示入口，显示后遍历其 View 子树，按已知 phrase
     * 原色值匹配替换为莫奈色。只在面板子树内操作，不装全局 View Hook；
     * 全部 try/catch，异常静默放行，绝不阻塞输入法（v1.0.006 教训）。
     * 入口类 dex 实证：Lcom/miui/inputmethod/InputMethodClipboardPhrasePopupView;
     * （extends PopupWindow，initPopupWindow 多重载为显示入口）、
     * InputMethodClipboardAdapter / InputMethodPhraseAdapter /
     * InputMethodClipboardHeaderAdapter 的 onBindViewHolder（条目复用重染）。
     */
    private void hookPhrasePanel() {
        // v1.0.009：v1.0.008 只 Hook 面板类 initPopupWindow + 只认面板类实例的
        // PopupWindow show，真机完全无 recolor 日志。可能原因：面板类由框架
        // 注入器以另一 ClassLoader 加载进 type 进程，Hook 装在另一份类拷贝上，
        // isInstance/initPopupWindow 均不命中；且旧版 hits=0 不打日志，无法区分
        // 未触发与零命中。本版改 Hook 框架 PopupWindow 全部 show 方法（与
        // ClassLoader 无关），回调里按 contentView 特征（类名/资源 id 名/
        // 「剪贴板」「常用语」文本）判定面板，命中才重染；show 类名限流日志。
        hookPopupWindowShows();
        // v1.0.013：标记条目卡片的 setBackground 拦截（防 Adapter 刷回白色）
        hookCardBackgroundSets();
        try {
            Class<?> popup = Class.forName(
                    "com.miui.inputmethod.InputMethodClipboardPhrasePopupView",
                    false, phraseLoader);
            int initHooks = 0;
            for (Method m : popup.getDeclaredMethods()) {
                if (!"initPopupWindow".equals(m.getName())) continue;
                try {
                    hook(m).intercept(chain -> {
                        Object r = chain.proceed();
                        try { schedulePanelRecolor(chain.getThisObject()); }
                        catch (Throwable ignored) {}
                        return r;
                    });
                    initHooks++;
                } catch (Throwable t) {
                    try { log(Log.WARN, TAG, "hook initPopupWindow failed", t); }
                    catch (Throwable ignored) {}
                }
            }
            // 面板类构造器备选触发（构造完成即排重染，contentView 可能后设，
            // schedulePanelRecolor 内延迟遍历兜底）
            int ctorHooks = 0;
            for (Constructor<?> c : popup.getDeclaredConstructors()) {
                try {
                    hook(c).intercept(chain -> {
                        Object r = chain.proceed();
                        try { schedulePanelRecolor(chain.getThisObject()); }
                        catch (Throwable ignored) {}
                        return r;
                    });
                    ctorHooks++;
                } catch (Throwable t) {
                    try { log(Log.WARN, TAG, "hook panel ctor failed", t); }
                    catch (Throwable ignored) {}
                }
            }
            try {
                log(Log.INFO, TAG, "phrase panel class hooks init=" + initHooks
                        + " ctor=" + ctorHooks + " loader=" + phraseLoader);
            } catch (Throwable ignored) {}
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook phrase panel class failed", t); }
            catch (Throwable ignored) {}
        }
        String[] adapters = {"com.miui.inputmethod.InputMethodClipboardAdapter",
                "com.miui.inputmethod.InputMethodPhraseAdapter",
                "com.miui.inputmethod.InputMethodClipboardHeaderAdapter"};
        for (String name : adapters) {
            try {
                Class<?> ad = Class.forName(name, false, phraseLoader);
                int n = 0;
                // onBindViewHolder 可能声明在父类；逐级向上找（v1.0.012）
                for (Class<?> c = ad; c != null && c != Object.class;
                        c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        if (!"onBindViewHolder".equals(m.getName())
                                || m.getParameterCount() != 2) continue;
                        try {
                            hook(m).intercept(chain -> {
                                Object r = chain.proceed();
                                try {
                                    if (adapterBindHits.incrementAndGet() == 1) {
                                        try { log(Log.INFO, TAG,
                                                "phrase adapter bind fired"); }
                                        catch (Throwable ignored) {}
                                    }
                                    Object holder = chain.getArg(0);
                                    // itemView 在 RecyclerView.ViewHolder 上为
                                    // public final，但 holder 具体类可能非 public，
                                    // 必须 setAccessible 并逐级找字段（v1.0.012）
                                    Object item = null;
                                    for (Class<?> hc = holder.getClass();
                                            hc != null && item == null;
                                            hc = hc.getSuperclass()) {
                                        try {
                                            java.lang.reflect.Field f =
                                                    hc.getDeclaredField("itemView");
                                            f.setAccessible(true);
                                            item = f.get(holder);
                                        } catch (Throwable ignored) {}
                                    }
                                    if (item instanceof android.view.View) {
                                        // v1.0.013：bind 后延迟序列补染，
                                        // 防 bind/状态刷新把卡片刷回白色
                                        scheduleItemRecolor(
                                                (android.view.View) item);
                                    }
                                } catch (Throwable ignored) {}
                                return r;
                            });
                            n++;
                        } catch (Throwable t) {
                            try { log(Log.WARN, TAG, "hook adapter bind failed " + name, t); }
                            catch (Throwable ignored) {}
                        }
                    }
                    if (n > 0) break;
                }
                try { log(Log.INFO, TAG, "phrase adapter hooks " + name + "=" + n); }
                catch (Throwable ignored) {}
            } catch (Throwable t) {
                try { log(Log.WARN, TAG, "hook adapter failed " + name, t); }
                catch (Throwable ignored) {}
            }
        }
    }

    /** Hook 框架 PopupWindow 全部 show 重载（只装一次），命中面板特征才重染。 */
    private void hookPopupWindowShows() {
        if (!popupShowHooked.compareAndSet(false, true)) return;
        Class<?>[][] sigs = {
                {android.view.View.class, int.class, int.class, int.class},
                {android.view.View.class},
                {android.view.View.class, int.class, int.class},
                {android.view.View.class, int.class, int.class, int.class}};
        String[] names = {"showAtLocation", "showAsDropDown",
                "showAsDropDown", "showAsDropDown"};
        int installed = 0;
        for (int i = 0; i < names.length; i++) {
            try {
                Method m = android.widget.PopupWindow.class
                        .getDeclaredMethod(names[i], sigs[i]);
                hook(m).intercept(chain -> {
                    Object r = chain.proceed();
                    try { onPopupShown(chain.getThisObject()); }
                    catch (Throwable ignored) {}
                    return r;
                });
                installed++;
            } catch (Throwable t) {
                try { log(Log.WARN, TAG, "hook PopupWindow." + names[i] + " failed", t); }
                catch (Throwable ignored) {}
            }
        }
        try { log(Log.INFO, TAG, "popup show hooks installed=" + installed); }
        catch (Throwable ignored) {}
    }

    private void onPopupShown(Object popupObj) {
        try {
            if (!(popupObj instanceof android.widget.PopupWindow)) return;
            android.widget.PopupWindow pw = (android.widget.PopupWindow) popupObj;
            String cls = popupObj.getClass().getName();
            if (popupShowSeen.add(cls)) {
                try { log(Log.INFO, TAG, "popup show class=" + cls); }
                catch (Throwable ignored) {}
            }
            android.view.View cv = pw.getContentView();
            if (cv == null) return;
            if (isPhrasePanel(cls, cv)) {
                try { log(Log.INFO, TAG, "phrase panel matched class=" + cls); }
                catch (Throwable ignored) {}
                schedulePanelRecolor(popupObj);
            }
        } catch (Throwable ignored) {}
    }

    /** 面板特征：类名含 ClipboardPhrase，或子树含 clipboard/inside_view 资源
     *  id 名，或「剪贴板」「常用语」文本（有界遍历，show 时机低频）。 */
    private boolean isPhrasePanel(String cls, android.view.View root) {
        try {
            if (cls != null && cls.contains("ClipboardPhrase")) return true;
            return scanPanelFeature(root, 0, new int[]{0});
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean scanPanelFeature(android.view.View v, int depth, int[] budget) {
        if (v == null || depth > 25 || ++budget[0] > 400) return false;
        try {
            int id = v.getId();
            if (id != android.view.View.NO_ID && id > 0) {
                try {
                    String entry = v.getResources().getResourceEntryName(id);
                    if (entry != null && (entry.contains("clipboard")
                            || entry.contains("inside_view")
                            || entry.contains("phrase"))) return true;
                } catch (Throwable ignored) {}
            }
            if (v instanceof android.widget.TextView) {
                CharSequence t = ((android.widget.TextView) v).getText();
                if (t != null) {
                    String s = t.toString();
                    if (s.contains("剪贴板") || s.contains("常用语")) return true;
                }
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    if (scanPanelFeature(g.getChildAt(i), depth + 1, budget))
                        return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void schedulePanelRecolor(Object popupObj) {
        try {
            kickPhraseInit();
            Method gcv = popupObj.getClass().getMethod("getContentView");
            Object cv = gcv.invoke(popupObj);
            if (!(cv instanceof android.view.View)) return;
            final android.view.View root = (android.view.View) cv;
            // PopupWindow 自身背景 drawable 也可能被玻璃样式刷灰，一并重染
            android.graphics.drawable.Drawable winBg = null;
            try {
                Object b = popupObj.getClass().getMethod("getBackground")
                        .invoke(popupObj);
                if (b instanceof android.graphics.drawable.Drawable)
                    winBg = (android.graphics.drawable.Drawable) b;
            } catch (Throwable ignored) {}
            final android.graphics.drawable.Drawable fWinBg = winBg;
            watchPanel(root, fWinBg);
            // v1.0.016：蛮力持续重染定时器（面板显示期间每 400ms 强制）
            startPanelTimer(popupObj, root, fWinBg);
            // v1.0.014：延迟 1500ms dump 完整树（条目加载完再看白层在哪）；
            // 只打首次完整 dump，条目未加载时不消耗名额、下次打开重试
            if (!panelTreeDelayedDumped.get()) {
                root.postDelayed(() -> {
                    try { dumpDelayedPanelTree(root); }
                    catch (Throwable ignored) {}
                }, 1500);
            }
            // v1.0.010 延长序列对抗第三方后刷（HyperChanger 玻璃样式）；
            // 已染莫奈色不在原色表内，幂等
            long[] delays = {0, 300, 800, 1500, 3000};
            for (long d : delays) {
                Runnable task = () -> {
                    try { recolorPanelTree(root, fWinBg); }
                    catch (Throwable ignored) {}
                };
                if (d == 0) root.post(task); else root.postDelayed(task, d);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * v1.0.016 蛮力持续重染：面板显示期间每 400ms 在主线程遍历面板子树，
     * 强制卡片层背景为莫奈色（forcePanelBackgrounds 全树 forceNode +
     * forceListItems 条目逐层，均为幂等：已是莫奈色跳过，不闪烁）。
     * Adapter 无论新建/克隆 drawable 还是未标记路径刷白，下一轮即被盖回；
     * 最坏情况卡片白 ≤400ms 后恢复奶白。dismiss/不可见/未 attach（宽限
     * 2 轮）/运行超 10 分钟自停，防泄漏。只动面板子树，全部 try/catch；
     * 既有标记拦截保留，与定时器互补。
     */
    private void startPanelTimer(Object popupObj, android.view.View root,
                                 android.graphics.drawable.Drawable winBg) {
        try {
            if (root == null) return;
            if (panelTimerTask != null && panelTimerRoot == root) {
                panelTimerPopup = popupObj;
                panelTimerWinBg = winBg;
                return; // 同一面板已在跑，不重复启动
            }
            stopPanelTimer("restart");
            panelTimerRoot = root;
            panelTimerPopup = popupObj;
            panelTimerWinBg = winBg;
            panelTimerRuns.set(0);
            Runnable task = new Runnable() {
                @Override public void run() {
                    try { panelTimerTick(this); }
                    catch (Throwable ignored) {}
                }
            };
            panelTimerTask = task;
            panelTimerHandler.postDelayed(task, 250);
            try { log(Log.INFO, TAG, "phrase card timer repaint started"); }
            catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private void stopPanelTimer(String reason) {
        try {
            Runnable t = panelTimerTask;
            if (t != null) panelTimerHandler.removeCallbacks(t);
            if (t != null) {
                try { log(Log.INFO, TAG, "phrase card timer repaint stopped"
                        + " reason=" + reason + " runs=" + panelTimerRuns.get()
                        + " hits=" + panelTimerHits.get()); }
                catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        panelTimerTask = null;
        panelTimerRoot = null;
        panelTimerPopup = null;
        panelTimerWinBg = null;
    }

    private void panelTimerTick(Runnable self) {
        // 已被新定时器取代则退出
        if (panelTimerTask != self) return;
        android.view.View root = panelTimerRoot;
        if (root == null) { stopPanelTimer("no-root"); return; }
        int run = panelTimerRuns.incrementAndGet();
        // 停止条件：弹窗已 dismiss / 面板不可见 / 长时间未 attach / 超时
        boolean showing = true;
        try {
            Object p = panelTimerPopup;
            if (p instanceof android.widget.PopupWindow)
                showing = ((android.widget.PopupWindow) p).isShowing();
        } catch (Throwable ignored) {}
        // v1.0.017：停止条件只保留 dismiss 与 10 分钟上限。v1.0.016 的
        // invisible/detached 判定易误触发（contentView 根 visibility/
        // attach 状态与弹窗实际显示不一致时定时器刚启动就自停，卡片
        // 闪奶白后变白且不再恢复，与录屏吻合），全部去掉。
        if (!showing) { stopPanelTimer("dismissed"); return; }
        if (run > 2400) { stopPanelTimer("timeout-10min"); return; }
        // 诊断采样：首卡重染前/后色值（下轮 before 若又变白=被刷回）
        Integer firstBefore = firstCardColor(root);
        int hits = 0;
        try {
            boolean night = isNight(root);
            ensureListWatchers(root, 0);
            hits += forcePanelBackgrounds(root, night);
            hits += forceListItems(root, night, 0);
            // v1.0.017 蛮力无条件版：不做已染跳过判定，每轮对所有
            // item_layout 卡片及列表条目大面积层直接新建 drawable 设背景
            hits += bruteForceCards(root, root, night, 0);
        } catch (Throwable ignored) {}
        Integer firstAfter = firstCardColor(root);
        int total = panelTimerHits.addAndGet(hits);
        // 限流日志：首轮、之后每 10 轮（约 4s）打一次
        if (run == 1 || run % 4 == 0) {
            try { log(Log.INFO, TAG, "phrase card timer repaint hits=" + total
                    + " (+" + hits + ", run=" + run + ") firstCard before="
                    + hex(firstBefore) + " after=" + hex(firstAfter)); }
            catch (Throwable ignored) {}
        }
        if (panelTimerTask == self)
            panelTimerHandler.postDelayed(self, 250);
    }


    /**
     * v1.0.017 蛮力无条件重染：遍历面板子树，对 id 名含
     * clipboard_item_layout/phrase_item/item_layout 的 View 及列表条目
     * 大面积层，每轮直接 setBackground(新建莫奈圆角 GradientDrawable)，
     * 不做已染跳过判定（v1.0.016 幂等跳过可能因 drawableColor 采样/
     * 期望色比较误判白色为已染）；新建 drawable 避免共享实例被改色牵连。
     * 只动面板子树，全部 try/catch。
     */
    private int bruteForceCards(android.view.View v, android.view.View root,
                                boolean night, int depth) {
        int hits = 0;
        if (v == null || depth > 40) return 0;
        try {
            int card = monetRole(night ? "containerHigh" : "containerLow", night);
            if (card == 0) return 0;
            String entry = idEntry(v);
            boolean isCard = entry != null && (entry.contains("clipboard_item_layout")
                    || entry.contains("phrase_item") || entry.contains("item_layout"));
            if (isCard && v.getHeight() >= dp(v, 30)) {
                synchronized (cardMarked) { cardMarked.add(v); }
                setCardBackground(v, card); // 每轮新建 drawable 无条件设
                clearWhiteForeground(v);
                hits++;
            }
            if (isListView(v) && v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    android.view.View item = g.getChildAt(i);
                    if (item == null || item.getHeight() < dp(item, 30)) continue;
                    java.util.List<android.view.View> layers =
                            new java.util.ArrayList<>();
                    collectCardLayers(item, item.getWidth(), 0, layers);
                    for (android.view.View t : layers) {
                        try {
                            synchronized (cardMarked) { cardMarked.add(t); }
                            setCardBackground(t, card);
                            clearWhiteForeground(t);
                            hits++;
                        } catch (Throwable ignored) {}
                    }
                }
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    hits += bruteForceCards(g.getChildAt(i), root, night, depth + 1);
            }
        } catch (Throwable ignored) {}
        return hits;
    }

    /** 首个条目卡片（clipboard_item_layout）背景代表色，诊断采样用。 */
    private Integer firstCardColor(android.view.View root) {
        try {
            android.view.View item = findByEntry(root,
                    "clipboard_item_layout", 0, new int[]{0});
            if (item == null) item = findByEntry(root,
                    "phrase_item_layout", 0, new int[]{0});
            return item == null ? null : drawableColor(item.getBackground());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 给面板根 View 装监听：颜色被第三方改回原灰色时再染（限流+防重入）。
     *  只在采样到原色表内的灰色值时才染，染后莫奈色不再命中，自然停止。 */
    private void watchPanel(final android.view.View root,
                            final android.graphics.drawable.Drawable winBg) {
        try {
            synchronized (panelWatched) {
                if (!panelWatched.add(root)) return;
            }
            Runnable check = () -> {
                try {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - panelWatchLastRun < 250) return;
                    if (!hasOriginalPanelColor(root, winBg)
                            && !panelNeedsForce(root)) return;
                    panelWatchLastRun = now;
                    // v1.0.013：watch 检测到回退（原灰色/卡片非莫奈色）计数
                    logCardRevert();
                    recolorPanelTree(root, winBg);
                } catch (Throwable ignored) {}
            };
            root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
                try { root.post(check); } catch (Throwable ignored) {}
            });
            root.addOnAttachStateChangeListener(
                    new android.view.View.OnAttachStateChangeListener() {
                        @Override public void onViewAttachedToWindow(
                                android.view.View v) {
                            try { root.post(check); } catch (Throwable ignored) {}
                        }
                        @Override public void onViewDetachedFromWindow(
                                android.view.View v) {}
                    });
            try {
                root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
                    try { check.run(); } catch (Throwable ignored) {}
                });
            } catch (Throwable ignored) {}
            try { log(Log.INFO, TAG, "phrase panel watch installed"); }
            catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    /** 子树内是否还有原色表内的颜色（被刷回的证据）；有界遍历。 */
    private boolean hasOriginalPanelColor(android.view.View root,
                                          android.graphics.drawable.Drawable winBg) {
        try {
            Integer c = drawableColor(winBg);
            if (c != null && PHRASE_VALUE_MAP.containsKey(c)) return true;
            return scanOriginalColor(root, 0, new int[]{0});
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean scanOriginalColor(android.view.View v, int depth, int[] budget) {
        if (v == null || depth > 40 || ++budget[0] > 600) return false;
        try {
            Integer c = drawableColor(v.getBackground());
            if (c != null && PHRASE_VALUE_MAP.containsKey(c)) return true;
            if (v instanceof android.widget.TextView
                    && PHRASE_VALUE_MAP.containsKey(
                            ((android.widget.TextView) v).getCurrentTextColor()))
                return true;
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    if (scanOriginalColor(g.getChildAt(i), depth + 1, budget))
                        return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** 取 drawable 的代表色（Color/Gradient 单色/渐变首色/Layer 首层）。 */
    private Integer drawableColor(android.graphics.drawable.Drawable d) {
        try {
            if (d == null) return null;
            if (d instanceof android.graphics.drawable.ColorDrawable)
                return ((android.graphics.drawable.ColorDrawable) d).getColor();
            if (d instanceof android.graphics.drawable.GradientDrawable) {
                android.graphics.drawable.GradientDrawable gd =
                        (android.graphics.drawable.GradientDrawable) d;
                android.content.res.ColorStateList csl = gd.getColor();
                if (csl != null) return csl.getDefaultColor();
                int[] cols = gd.getColors();
                if (cols != null && cols.length > 0) return cols[0];
                return null;
            }
            if (d instanceof android.graphics.drawable.LayerDrawable) {
                android.graphics.drawable.LayerDrawable ld =
                        (android.graphics.drawable.LayerDrawable) d;
                if (ld.getNumberOfLayers() > 0)
                    return drawableColor(ld.getDrawable(0));
            }
            if (d instanceof android.graphics.drawable.InsetDrawable)
                return drawableColor(
                        ((android.graphics.drawable.InsetDrawable) d).getDrawable());
            // v1.0.014：selector 取当前状态 drawable 的代表色
            // （卡片白 selector 旧版采样不到，watch/判定一直盲）
            if (d instanceof android.graphics.drawable.StateListDrawable)
                return drawableColor(
                        ((android.graphics.drawable.StateListDrawable) d)
                                .getCurrent());
        } catch (Throwable ignored) {}
        return null;
    }

    private String hex(Integer c) {
        return c == null ? "null" : String.format("#%08x", c);
    }

    /** 采样：面板根背景色 + 子树首个大面积卡片背景色（判断没染上/被刷回）。 */
    private String samplePanelColors(android.view.View root,
                                     android.graphics.drawable.Drawable winBg) {
        try {
            Integer rootC = drawableColor(root.getBackground());
            Integer winC = drawableColor(winBg);
            Integer cardC = null;
            java.util.ArrayDeque<android.view.View> q = new java.util.ArrayDeque<>();
            q.add(root);
            int budget = 0;
            while (!q.isEmpty() && budget++ < 400) {
                android.view.View v = q.poll();
                if (v != root && v.getWidth() > root.getWidth() * 0.7
                        && v.getHeight() > 40) {
                    Integer c = drawableColor(v.getBackground());
                    if (c != null && (c >>> 24) != 0) { cardC = c; break; }
                }
                if (v instanceof android.view.ViewGroup) {
                    android.view.ViewGroup g = (android.view.ViewGroup) v;
                    for (int i = 0; i < g.getChildCount(); i++) q.add(g.getChildAt(i));
                }
            }
            if (cardC == null) {
                android.view.View item = findByEntry(root,
                        "clipboard_item_layout", 0, new int[]{0});
                if (item != null) cardC = drawableColor(item.getBackground());
            }
            if (rootC == null) {
                android.view.View inside = findByEntry(root,
                        "inside_view", 0, new int[]{0});
                if (inside != null) rootC = drawableColor(inside.getBackground());
            }
            return "root=" + hex(rootC) + " win=" + hex(winC) + " card=" + hex(cardC);
        } catch (Throwable ignored) {
            return "sample-failed";
        }
    }

    private int recolorPanelTree(android.view.View root) {
        return recolorPanelTree(root, null);
    }

    private int recolorPanelTree(android.view.View root,
                                 android.graphics.drawable.Drawable winBg) {
        int hits = 0;
        if (!panelRecoloring.compareAndSet(false, true)) return 0;
        try {
            Context ctx = root.getContext();
            boolean night = (ctx.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            if ((night ? phraseDark : phraseLight) == null) {
                // 同步补系统色（带 ThreadLocal 标记防 getColor 拦截递归）
                phraseInitThread.set(Boolean.TRUE);
                try {
                    if (phraseLight == null) phraseLight = systemColors(ctx, false);
                    if (phraseDark == null) phraseDark = systemColors(ctx, true);
                } catch (Throwable ignored) {
                } finally {
                    phraseInitThread.remove();
                }
            }
            if (root.getWidth() > 300 && panelTreeDumped.compareAndSet(false, true)) dumpPanelTree(root);
            String before = samplePanelColors(root, winBg);
            hits = recolorView(root, night, 0);
            hits += forcePanelBackgrounds(root, night);
            // v1.0.012：列表条目无条件强制 + attach 监听兜底（滚动/bind 后补染）
            ensureListWatchers(root, 0);
            hits += forceListItems(root, night, 0);
            // 父容器与窗口背景也可能承载面板底色
            try {
                if (root.getParent() instanceof android.view.View) {
                    android.graphics.drawable.Drawable pb =
                            ((android.view.View) root.getParent()).getBackground();
                    if (pb != null) hits += recolorDrawable(pb, night, 0);
                }
            } catch (Throwable ignored) {}
            if (winBg != null) hits += recolorDrawable(winBg, night, 0);
            String after = samplePanelColors(root, winBg);
            int n = phrasePanelHits.addAndGet(hits);
            // 每次必打（含 +0）：before 为原灰色且 after 变莫奈色=染上了；
            // 后续一轮 before 又变回原灰色=被第三方刷回（HyperChanger 玻璃）
            log(Log.INFO, TAG, "phrase panel recolor hits=" + n
                    + " (+" + hits + ", night=" + night + ") before[" + before
                    + "] after[" + after + "]");
        } catch (Throwable ignored) {
        } finally {
            panelRecoloring.set(false);
        }
        return hits;
    }


    /** v1.0.011 诊断：首次命中面板时 dump View 树（限深度/节点，日志分行）。
     *  不记录剪贴板文本内容，仅类名/id 名/背景 drawable 类名/代表色/尺寸。 */
    private void dumpPanelTree(android.view.View root) {
        try {
            StringBuilder sb = new StringBuilder();
            dumpNode(root, 0, new int[]{0}, sb);
            for (String line : sb.toString().split("\n")) {
                if (!line.isEmpty()) log(Log.INFO, TAG, "phrase tree " + line);
            }
        } catch (Throwable ignored) {}
    }

    private void dumpNode(android.view.View v, int depth, int[] budget,
                          StringBuilder sb) {
        if (v == null || depth > 9 || ++budget[0] > 130) return;
        try {
            for (int i = 0; i < depth; i++) sb.append("  ");
            sb.append(v.getClass().getSimpleName());
            String entry = idEntry(v);
            if (entry != null) sb.append(" id=").append(entry);
            sb.append(" ").append(v.getWidth()).append("x").append(v.getHeight());
            android.graphics.drawable.Drawable bg = null;
            try { bg = v.getBackground(); } catch (Throwable ignored) {}
            sb.append(" bg=").append(bg == null ? "null"
                    : bg.getClass().getName());
            Integer c = drawableColor(bg);
            if (c != null) sb.append(" color=").append(hex(c));
            if (v instanceof android.widget.TextView) {
                sb.append(" textColor=").append(hex(
                        ((android.widget.TextView) v).getCurrentTextColor()));
            }
            sb.append("\n");
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    dumpNode(g.getChildAt(i), depth + 1, budget, sb);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * v1.0.014 延迟 dump：面板打开 1500ms 后条目已加载，再 dump 完整树。
     * 每节点：类名/id 名/尺寸/bg drawable 类名与代表色/foreground drawable
     * 类名与代表色/elevation（TextView 只记文字色，不记剪贴板文本内容）。
     * 列表条目前 2 条完整展开，其余条目只打一行摘要；限节点数，只打首次
     * 完整 dump（条目未加载时不消耗名额，下次打开面板重试）。
     */
    private void dumpDelayedPanelTree(android.view.View root) {
        try {
            if (panelTreeDelayedDumped.get()) return;
            if (!hasAttachedListItems(root, 0, new int[]{0})) {
                try { log(Log.INFO, TAG,
                        "phrase tree delayed skipped no-items"); }
                catch (Throwable ignored) {}
                return;
            }
            if (!panelTreeDelayedDumped.compareAndSet(false, true)) return;
            StringBuilder sb = new StringBuilder();
            int[] budget = new int[]{0};
            dumpNodeDelayed(root, 0, budget, sb);
            try { log(Log.INFO, TAG, "phrase tree delayed begin panel="
                    + root.getWidth() + "x" + root.getHeight()); }
            catch (Throwable ignored) {}
            for (String line : sb.toString().split("\n")) {
                if (!line.isEmpty()) log(Log.INFO, TAG, "phrase tree " + line);
            }
            try { log(Log.INFO, TAG,
                    "phrase tree delayed end nodes=" + budget[0]); }
            catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private boolean hasAttachedListItems(android.view.View v, int depth,
                                         int[] budget) {
        if (v == null || depth > 40 || ++budget[0] > 600) return false;
        try {
            if (isListView(v) && v instanceof android.view.ViewGroup
                    && ((android.view.ViewGroup) v).getChildCount() > 0)
                return true;
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    if (hasAttachedListItems(g.getChildAt(i), depth + 1, budget))
                        return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void dumpNodeDelayed(android.view.View v, int depth, int[] budget,
                                 StringBuilder sb) {
        if (v == null || depth > 16 || ++budget[0] > 280) return;
        try {
            appendDumpLine(v, depth, sb);
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                boolean list = isListView(v);
                for (int i = 0; i < g.getChildCount(); i++) {
                    android.view.View child = g.getChildAt(i);
                    if (list && i >= 2) {
                        // 条目第 3 条起只打一行摘要，不展开子树
                        if (++budget[0] <= 280) {
                            appendDumpLine(child, depth + 1, sb);
                            sb.setLength(sb.length() - 1); // 去掉换行接摘要标记
                            sb.append(" (item-summary)\n");
                        }
                    } else {
                        dumpNodeDelayed(child, depth + 1, budget, sb);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private void appendDumpLine(android.view.View v, int depth,
                                StringBuilder sb) {
        for (int i = 0; i < depth; i++) sb.append("  ");
        sb.append(v.getClass().getSimpleName());
        String entry = idEntry(v);
        if (entry != null) sb.append(" id=").append(entry);
        sb.append(" ").append(v.getWidth()).append("x").append(v.getHeight());
        android.graphics.drawable.Drawable bg = null;
        try { bg = v.getBackground(); } catch (Throwable ignored) {}
        sb.append(" bg=").append(bg == null ? "null" : bg.getClass().getName());
        Integer bc = drawableColor(bg);
        if (bc != null) sb.append(" color=").append(hex(bc));
        android.graphics.drawable.Drawable fg = null;
        try { fg = v.getForeground(); } catch (Throwable ignored) {}
        sb.append(" fg=").append(fg == null ? "null" : fg.getClass().getName());
        Integer fc = drawableColor(fg);
        if (fc != null) sb.append(" fgColor=").append(hex(fc));
        try { sb.append(" elev=").append(v.getElevation()); }
        catch (Throwable ignored) {}
        if (v instanceof android.widget.TextView) {
            sb.append(" textColor=").append(hex(
                    ((android.widget.TextView) v).getCurrentTextColor()));
        }
        sb.append("\n");
    }

    private String idEntry(android.view.View v) {
        try {
            int id = v.getId();
            if (id == android.view.View.NO_ID || id <= 0) return null;
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int monetRole(String role, boolean night) {
        int[] colors = night ? phraseDark : phraseLight;
        if (colors == null) return 0;
        return 0xFF000000 | (roleColor(role, colors) & 0x00FFFFFF);
    }

    private android.graphics.drawable.GradientDrawable roundedBg(
            int color, float radiusPx) {
        android.graphics.drawable.GradientDrawable gd =
                new android.graphics.drawable.GradientDrawable();
        gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        gd.setColor(color);
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    private float dp(android.view.View v, float dp) {
        try {
            return dp * v.getResources().getDisplayMetrics().density;
        } catch (Throwable ignored) {
            return dp * 3f;
        }
    }

    /** inside_view 背景是否已被强制为莫奈 container（watch 再染判定）。
     *  v1.0.012 扩展：任一列表条目卡片背景不是莫奈卡片色也判定需再染，
     *  滚动新条目 bind 后由 layout 监听触发补染。 */
    private boolean panelNeedsForce(android.view.View root) {
        try {
            boolean night = (root.getContext().getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            int want = monetRole("container", night);
            if (want == 0) return false;
            android.view.View inside = findByEntry(root, "inside_view", 0, new int[]{0});
            android.view.View target = inside != null ? inside : root;
            Integer c = drawableColor(target.getBackground());
            if (c == null || c != want) return true;
            int card = monetRole(night ? "containerHigh" : "containerLow", night);
            return card != 0 && listCardsNeedForce(root, card, 0);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isListView(android.view.View v) {
        try {
            String cls = v.getClass().getName();
            return cls.contains("RecyclerView") || cls.endsWith("ListView")
                    || cls.contains("AbsListView");
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 列表中是否存在背景不是莫奈卡片色的条目卡片（有界）。 */
    private boolean listCardsNeedForce(android.view.View v, int card, int depth) {
        if (v == null || depth > 40) return false;
        try {
            if (isListView(v) && v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    android.view.View item = g.getChildAt(i);
                    if (item == null || item.getHeight() < dp(item, 30)) continue;
                    // v1.0.014：逐层判定与 forceItemCard 同口径——任一大面积
                    // 层背景非莫奈色、或 foreground 是白层，即需再染
                    java.util.List<android.view.View> layers =
                            new java.util.ArrayList<>();
                    collectCardLayers(item, item.getWidth(), 0, layers);
                    if (layers.isEmpty()) {
                        android.view.View target = cardTargetOf(item);
                        if (target != null) layers.add(target);
                    }
                    for (android.view.View t : layers) {
                        Integer c = drawableColor(t.getBackground());
                        if (c == null || c != card) return true;
                        try {
                            if (isWhiteLayer(t.getForeground())) return true;
                        } catch (Throwable ignored) {}
                    }
                }
                return false;
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    if (listCardsNeedForce(g.getChildAt(i), card, depth + 1))
                        return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** 条目卡片目标 View：优先 id 含 item_layout 的后代，否则条目根自身。 */
    private android.view.View cardTargetOf(android.view.View item) {
        try {
            android.view.View found = findItemLayout(item, 0, new int[]{0});
            return found != null ? found : item;
        } catch (Throwable ignored) {
            return item;
        }
    }

    private android.view.View findItemLayout(android.view.View v, int depth,
                                              int[] budget) {
        if (v == null || depth > 6 || ++budget[0] > 80) return null;
        try {
            String entry = idEntry(v);
            if (entry != null && entry.contains("item_layout")) return v;
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    android.view.View r = findItemLayout(g.getChildAt(i),
                            depth + 1, budget);
                    if (r != null) return r;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * v1.0.013 条目延迟补染序列：attach/bind 后 post/100/300/800ms 多次
     * 强制卡片背景。Adapter bind/状态刷新常在 attach 之后才把背景重置为
     * 白色 selector（前面几条闪奶白又变白即此因），单次 post 染得太早。
     * forceItemCard 已幂等（背景已是莫奈色跳过），多次执行不闪烁。
     */
    private void scheduleItemRecolor(final android.view.View item) {
        try {
            if (item == null) return;
            long[] delays = {0, 100, 300, 800};
            for (long d : delays) {
                Runnable task = () -> {
                    try {
                        int h = forceItemCard(item);
                        if (h > 0) logCardRecolor(h, d);
                        recolorView(item, isNight(item), 0);
                    } catch (Throwable ignored) {}
                };
                if (d == 0) item.post(task); else item.postDelayed(task, d);
            }
        } catch (Throwable ignored) {}
    }

    /** 卡片补染计数日志（限流：首次及每 20 次）。 */
    private void logCardRecolor(int add, long delayMs) {
        try {
            int n = cardRecolorHits.addAndGet(add);
            if (n == add || n / 20 != (n - add) / 20) {
                log(Log.INFO, TAG, "phrase card recolor hits=" + n
                        + " (+" + add + " delay=" + delayMs + "ms)");
            }
        } catch (Throwable ignored) {}
    }

    /**
     * v1.0.013 标记实例背景拦截：Hook View.setBackground(Drawable) /
     * setBackgroundResource(int) / setBackgroundColor(int)，仅当目标 View
     * 在 cardMarked（已识别的面板条目卡片）中、且新背景不是莫奈卡片色时，
     * 把设置替换为莫奈圆角 drawable——Adapter bind/状态刷新刷回白色
     * selector 时当场拦下，不再闪白。未标记 View 第一步查集合即放行，
     * 开销仅一次 WeakHashMap 查询；我们自己 setBackground 时 ThreadLocal
     * 标记放行防递归；全部 try/catch，异常原样 proceed。
     * 只装一次（type 进程内 phrase/type 两分支都可能触发）。
     */
    private void hookCardBackgroundSets() {
        if (!cardBgHooked.compareAndSet(false, true)) return;
        int installed = 0;
        try {
            hook(android.view.View.class.getDeclaredMethod("setBackground",
                    android.graphics.drawable.Drawable.class))
                    .intercept(chain -> {
                        try {
                            Object self = chain.getThisObject();
                            if (!Boolean.TRUE.equals(cardBgSelf.get())
                                    && self instanceof android.view.View
                                    && isCardMarked((android.view.View) self)) {
                                android.view.View v = (android.view.View) self;
                                Object arg = chain.getArg(0);
                                Integer c = arg instanceof
                                        android.graphics.drawable.Drawable
                                        ? drawableColor(
                                                (android.graphics.drawable.Drawable) arg)
                                        : null;
                                int card = cardColorOf(v);
                                if (card != 0 && (c == null || c != card)) {
                                    // Adapter 刷回白色 selector/未知背景：拦下换莫奈
                                    logCardRevert();
                                    setCardBackground(v, card);
                                    return null;
                                }
                            }
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            installed++;
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook View.setBackground failed", t); }
            catch (Throwable ignored) {}
        }
        try {
            hook(android.view.View.class.getDeclaredMethod(
                    "setBackgroundResource", int.class))
                    .intercept(chain -> {
                        try {
                            Object self = chain.getThisObject();
                            if (!Boolean.TRUE.equals(cardBgSelf.get())
                                    && self instanceof android.view.View
                                    && isCardMarked((android.view.View) self)) {
                                android.view.View v = (android.view.View) self;
                                int card = cardColorOf(v);
                                if (card != 0) {
                                    logCardRevert();
                                    setCardBackground(v, card);
                                    return null;
                                }
                            }
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            installed++;
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook View.setBackgroundResource failed", t); }
            catch (Throwable ignored) {}
        }
        try {
            hook(android.view.View.class.getDeclaredMethod(
                    "setBackgroundColor", int.class))
                    .intercept(chain -> {
                        try {
                            Object self = chain.getThisObject();
                            if (!Boolean.TRUE.equals(cardBgSelf.get())
                                    && self instanceof android.view.View
                                    && isCardMarked((android.view.View) self)) {
                                android.view.View v = (android.view.View) self;
                                int card = cardColorOf(v);
                                Integer arg = (Integer) chain.getArg(0);
                                if (card != 0 && arg != null && arg != card) {
                                    logCardRevert();
                                    setCardBackground(v, card);
                                    return null;
                                }
                            }
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            installed++;
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook View.setBackgroundColor failed", t); }
            catch (Throwable ignored) {}
        }
        // v1.0.014：标记实例 setForeground 拦截——Adapter/状态刷新再盖
        // 白色/selector foreground 时当场拦下（保持已清除状态）；水波纹
        // 与非白 foreground 原样放行。未标记 View 第一步查集合即放行。
        try {
            hook(android.view.View.class.getDeclaredMethod("setForeground",
                    android.graphics.drawable.Drawable.class))
                    .intercept(chain -> {
                        try {
                            Object self = chain.getThisObject();
                            if (!Boolean.TRUE.equals(cardBgSelf.get())
                                    && self instanceof android.view.View
                                    && isCardMarked((android.view.View) self)) {
                                Object arg = chain.getArg(0);
                                if (arg instanceof
                                        android.graphics.drawable.Drawable
                                        && isWhiteLayer(
                                                (android.graphics.drawable.Drawable) arg)
                                        && cardColorOf(
                                                (android.view.View) self) != 0) {
                                    logCardRevert();
                                    return null;
                                }
                            }
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            installed++;
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook View.setForeground failed", t); }
            catch (Throwable ignored) {}
        }
        // v1.0.015：标记 drawable 改色拦截。Adapter 对卡片已有
        // GradientDrawable 直接 setColor(白)/setColors 刷白时当场改写
        // 为期望莫奈色；ColorDrawable 同理（通用标记集合）。
        try {
            hook(android.graphics.drawable.GradientDrawable.class
                    .getDeclaredMethod("setColor", int.class))
                    .intercept(chain -> {
                        try {
                            Integer want = cardDrawableWant(chain.getThisObject());
                            if (want != null) {
                                Integer arg = (Integer) chain.getArg(0);
                                if (arg == null || arg.intValue() != want.intValue()) {
                                    logCardDrawableRevert();
                                    return chain.proceed(new Object[]{want});
                                }
                            }
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            installed++;
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook GradientDrawable.setColor failed", t); }
            catch (Throwable ignored) {}
        }
        try {
            hook(android.graphics.drawable.GradientDrawable.class
                    .getDeclaredMethod("setColors", int[].class))
                    .intercept(chain -> {
                        try {
                            Integer want = cardDrawableWant(chain.getThisObject());
                            if (want != null) {
                                int[] arg = (int[]) chain.getArg(0);
                                boolean ok = arg != null && arg.length > 0;
                                if (ok) {
                                    for (int c : arg) {
                                        if (c != want.intValue()) { ok = false; break; }
                                    }
                                }
                                if (!ok) {
                                    logCardDrawableRevert();
                                    return chain.proceed(new Object[]{
                                            new int[]{want, want}});
                                }
                            }
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            installed++;
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook GradientDrawable.setColors failed", t); }
            catch (Throwable ignored) {}
        }
        try {
            hook(android.graphics.drawable.GradientDrawable.class
                    .getDeclaredMethod("setColor",
                            android.content.res.ColorStateList.class))
                    .intercept(chain -> {
                        try {
                            Integer want = cardDrawableWant(chain.getThisObject());
                            if (want != null) {
                                Object arg = chain.getArg(0);
                                int def = arg instanceof
                                        android.content.res.ColorStateList
                                        ? ((android.content.res.ColorStateList) arg)
                                                .getDefaultColor() : 0;
                                if (def != want.intValue()) {
                                    logCardDrawableRevert();
                                    return chain.proceed(new Object[]{
                                            android.content.res.ColorStateList
                                                    .valueOf(want)});
                                }
                            }
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            installed++;
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook GradientDrawable.setColor(csl) failed", t); }
            catch (Throwable ignored) {}
        }
        try {
            hook(android.graphics.drawable.ColorDrawable.class
                    .getDeclaredMethod("setColor", int.class))
                    .intercept(chain -> {
                        try {
                            Integer want = cardDrawableWant(chain.getThisObject());
                            if (want != null) {
                                Integer arg = (Integer) chain.getArg(0);
                                if (arg == null || arg.intValue() != want.intValue()) {
                                    logCardDrawableRevert();
                                    return chain.proceed(new Object[]{want});
                                }
                            }
                        } catch (Throwable ignored) {}
                        return chain.proceed();
                    });
            installed++;
        } catch (Throwable t) {
            try { log(Log.WARN, TAG, "hook ColorDrawable.setColor failed", t); }
            catch (Throwable ignored) {}
        }
        try { log(Log.INFO, TAG, "phrase card bg hooks installed=" + installed); }
        catch (Throwable ignored) {}
    }

    /** 标记 drawable 的期望莫奈色；未标记/自己设置时返回 null（放行）。 */
    private Integer cardDrawableWant(Object self) {
        try {
            if (Boolean.TRUE.equals(cardBgSelf.get())) return null;
            if (!(self instanceof android.graphics.drawable.Drawable)) return null;
            synchronized (cardDrawables) {
                return cardDrawables.get(self);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void markCardDrawable(android.graphics.drawable.Drawable d, int card) {
        try {
            if (d == null || card == 0) return;
            synchronized (cardDrawables) { cardDrawables.put(d, card); }
        } catch (Throwable ignored) {}
    }

    /** drawable 刷白拦截计数日志（限流：首次及每 20 次）。 */
    private void logCardDrawableRevert() {
        try {
            int n = cardDrawableRevertHits.incrementAndGet();
            if (n == 1 || n % 20 == 0) {
                log(Log.INFO, TAG,
                        "phrase card drawable revert blocked hits=" + n);
            }
        } catch (Throwable ignored) {}
    }

    private boolean isCardMarked(android.view.View v) {
        try {
            synchronized (cardMarked) { return cardMarked.contains(v); }
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 当前浅/深下莫奈卡片色；系统色未就绪返回 0（不拦截）。 */
    private int cardColorOf(android.view.View v) {
        try {
            boolean night = isNight(v);
            if ((night ? phraseDark : phraseLight) == null) return 0;
            return monetRole(night ? "containerHigh" : "containerLow", night);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** 我们自己给卡片设莫奈背景（ThreadLocal 标记，拦截回调放行防递归）。 */
    private void setCardBackground(android.view.View v, int card) {
        cardBgSelf.set(Boolean.TRUE);
        try {
            android.graphics.drawable.GradientDrawable gd = roundedBg(card, dp(v, 16));
            // v1.0.015：标记实例，之后 Adapter 对它 setColor 刷白被改写
            markCardDrawable(gd, card);
            v.setBackground(gd);
        } catch (Throwable ignored) {
        } finally {
            cardBgSelf.remove();
        }
    }

    /** 卡片白回退拦截计数日志（限流：首次及每 20 次）。 */
    private void logCardRevert() {
        try {
            int n = cardRevertHits.incrementAndGet();
            if (n == 1 || n % 20 == 0) {
                log(Log.INFO, TAG, "phrase card revert blocked hits=" + n);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * v1.0.014 条目大面积层判定：宽>条目宽60%（条目宽约等于面板宽）、
     * 高>=30dp。ImageView 跳过（图片内容本身，背景在其后不可见，
     * foreground 可能是图片蒙层，不误伤）。
     */
    private boolean isLargeCardLayer(android.view.View v, int itemWidth) {
        try {
            if (v == null || itemWidth <= 0) return false;
            if (v instanceof android.widget.ImageView) return false;
            return v.getWidth() > itemWidth * 0.6
                    && v.getHeight() >= dp(v, 30);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 收集条目子树所有大面积层（含条目根自身；有界遍历）。 */
    private void collectCardLayers(android.view.View v, int itemWidth,
                                   int depth,
                                   java.util.List<android.view.View> out) {
        if (v == null || depth > 12 || out.size() > 60) return;
        try {
            if (isLargeCardLayer(v, itemWidth)) out.add(v);
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    collectCardLayers(g.getChildAt(i), itemWidth,
                            depth + 1, out);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 白层判定：foreground/background drawable 是白色系纯色，或
     * StateList selector（卡片白 selector 即此形）。RippleDrawable 是
     * 按压水波纹、非白层，保留不误伤。
     */
    private boolean isWhiteLayer(android.graphics.drawable.Drawable d) {
        try {
            if (d == null) return false;
            if (d.getClass().getName().contains("Ripple")) return false;
            if (d instanceof android.graphics.drawable.StateListDrawable)
                return true;
            Integer c = drawableColor(d);
            if (c == null || (c >>> 24) == 0) return false;
            return ((c >> 16) & 0xFF) >= 0xE8
                    && ((c >> 8) & 0xFF) >= 0xE8
                    && (c & 0xFF) >= 0xE8;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 清除白色/selector foreground（我们自己操作，ThreadLocal 防拦截递归）。 */
    private boolean clearWhiteForeground(android.view.View v) {
        try {
            android.graphics.drawable.Drawable fg = v.getForeground();
            if (!isWhiteLayer(fg)) return false;
            cardBgSelf.set(Boolean.TRUE);
            try { v.setForeground(null); } finally { cardBgSelf.remove(); }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * v1.0.012 无条件强制单个条目卡片背景为莫奈 containerLow（深色 containerHigh）
     * 圆角 drawable：不依赖原色值/id 精确匹配，只按条目尺寸防误伤小图标/
     * 分隔线。bind 后 Adapter 可能把背景重置为 selector 白色，故 attach/bind
     * 后与 watch 遍历时都调用；已是莫奈色则跳过（幂等）。
     */
    private int forceItemCard(android.view.View item) {
        int hits = 0;
        try {
            if (item == null) return 0;
            boolean night = (item.getContext().getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            if ((night ? phraseDark : phraseLight) == null) {
                phraseInitThread.set(Boolean.TRUE);
                try {
                    if (phraseLight == null)
                        phraseLight = systemColors(item.getContext(), false);
                    if (phraseDark == null)
                        phraseDark = systemColors(item.getContext(), true);
                } catch (Throwable ignored) {
                } finally {
                    phraseInitThread.remove();
                }
            }
            int card = monetRole(night ? "containerHigh" : "containerLow", night);
            if (card == 0) return 0;
            // v1.0.014 逐层强制：白层可能盖在已染奶白的卡片之上（条目内
            // 某个大面积子 View 的白色背景，或白色/selector foreground），
            // 只染条目根+item_layout 两层挡不住。对条目子树所有大面积
            // View（宽>条目宽60%、高>=30dp，条目宽约等于面板宽）逐层：
            // background 换莫奈圆角、foreground 白色/selector 清除、
            // elevation 保留不动；全部标记，之后刷白被拦截。
            java.util.List<android.view.View> targets =
                    new java.util.ArrayList<>();
            collectCardLayers(item, item.getWidth(), 0, targets);
            if (targets.isEmpty()) {
                // 条目尚未布局（宽高为 0）时退回旧两层，布局后 watch/延迟
                // 序列再逐层补
                targets.add(item);
                android.view.View inner = findItemLayout(item, 0, new int[]{0});
                if (inner != null && inner != item) targets.add(inner);
            }
            for (android.view.View t : targets) {
                try {
                    if (t.getHeight() > 0 && t.getHeight() < dp(t, 30)) continue;
                    synchronized (cardMarked) { cardMarked.add(t); }
                    Integer cur = drawableColor(t.getBackground());
                    if (cur == null || cur != card) {
                        setCardBackground(t, card);
                        hits++;
                    } else {
                        // 已是莫奈色：把现有 drawable 也标记上，防随后
                        // 被 Adapter 直接 setColor 刷白（v1.0.015）
                        markCardDrawable(t.getBackground(), card);
                    }
                    if (clearWhiteForeground(t)) hits++;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return hits;
    }

    /** 遍历面板内所有列表，对每个已 attach 条目无条件强制卡片背景。 */
    private int forceListItems(android.view.View v, boolean night, int depth) {
        int hits = 0;
        if (v == null || depth > 40) return 0;
        try {
            if (isListView(v) && v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    android.view.View item = g.getChildAt(i);
                    if (item != null) hits += forceItemCard(item);
                }
                return hits;
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    hits += forceListItems(g.getChildAt(i), night, depth + 1);
            }
        } catch (Throwable ignored) {}
        return hits;
    }

    /**
     * v1.0.012 给面板内 RecyclerView/ListView 注册子 View attach 监听兜底：
     * 滚动时新条目 attach/bind 后立即强制卡片背景，不依赖适配器 Hook 是否
     * 触发。RecyclerView 接口经反射+动态代理注册（编译期无 androidx 依赖，
     * 接口用列表自身 ClassLoader 加载）；ListView 用框架
     * AbsListView.RecyclerListener。每个列表只注册一次，全部 try/catch。
     */
    private void ensureListWatchers(android.view.View v, int depth) {
        if (v == null || depth > 40) return;
        try {
            if (isListView(v)) {
                synchronized (listWatched) {
                    if (!listWatched.add(v)) return;
                }
                final android.view.View list = v;
                boolean ok = false;
                // RecyclerView: addOnChildAttachStateChangeListener(接口代理)
                try {
                    Class<?> iface = Class.forName(
                            "androidx.recyclerview.widget.RecyclerView"
                                    + "$OnChildAttachStateChangeListener",
                            false, list.getClass().getClassLoader());
                    Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                            list.getClass().getClassLoader(),
                            new Class<?>[]{iface},
                            (p, method, args) -> {
                                try {
                                    if ("onChildViewAttachedToWindow"
                                            .equals(method.getName())
                                            && args != null && args.length > 0
                                            && args[0] instanceof android.view.View) {
                                        // v1.0.013：attach 后延迟序列补染
                                        scheduleItemRecolor(
                                                (android.view.View) args[0]);
                                    }
                                } catch (Throwable ignored) {}
                                return null;
                            });
                    Method add = list.getClass().getMethod(
                            "addOnChildAttachStateChangeListener", iface);
                    add.invoke(list, proxy);
                    ok = true;
                } catch (Throwable ignored) {}
                // ListView/AbsListView: setRecyclerListener（框架接口）
                if (!ok) {
                    try {
                        Method set = list.getClass().getMethod("setRecyclerListener",
                                android.widget.AbsListView.RecyclerListener.class);
                        set.invoke(list,
                                (android.widget.AbsListView.RecyclerListener)
                                        view -> {
                                            // v1.0.013：延迟序列补染
                                            scheduleItemRecolor(view);
                                        });
                        ok = true;
                    } catch (Throwable ignored) {}
                }
                try { log(Log.INFO, TAG, "phrase list watcher "
                        + list.getClass().getSimpleName() + " ok=" + ok); }
                catch (Throwable ignored) {}
                return;
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    ensureListWatchers(g.getChildAt(i), depth + 1);
            }
        } catch (Throwable ignored) {}
    }

    private boolean isNight(android.view.View v) {
        try {
            return (v.getContext().getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private android.view.View findByEntry(android.view.View v, String entry,
                                          int depth, int[] budget) {
        if (v == null || depth > 12 || ++budget[0] > 300) return null;
        try {
            if (entry.equals(idEntry(v))) return v;
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    android.view.View r = findByEntry(g.getChildAt(i), entry,
                            depth + 1, budget);
                    if (r != null) return r;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /**
     * v1.0.011 强制重染：真机采样 root/win/card 全 null——根 outside_view
     * 无背景、inside_view 背景被材质/模糊 drawable 替换（非 Color/Gradient
     * 单色）、卡片 clipboard_item_layout 背景是 StateList selector
     * （drawableColor 不解析）、胶囊是 miuix TopNavigator 自绘。
     * 故不依赖原色值匹配，按 id 名/层级直接替换背景：
     * inside_view（或根）-> container；clipboard_item_layout 与大面积
     * 条目卡片 -> containerLow（深色 containerHigh）圆角；
     * clipboard_top_navigator -> containerLow 胶囊，其文字 -> onSurface。
     * 只动面板子树，全部 try/catch。
     */
    private int forcePanelBackgrounds(android.view.View root, boolean night) {
        int hits = 0;
        try {
            int container = monetRole("container", night);
            if (container == 0) return 0;
            android.view.View inside = findByEntry(root, "inside_view", 0, new int[]{0});
            android.view.View base = inside != null ? inside : root;
            Integer cur = drawableColor(base.getBackground());
            if (cur == null || cur != container) {
                base.setBackgroundColor(container);
                hits++;
            }
            if (base != root) {
                Integer rc = drawableColor(root.getBackground());
                if (rc == null || rc != container) {
                    root.setBackgroundColor(container);
                    hits++;
                }
            }
            hits += forceNode(root, root, night, 0);
        } catch (Throwable ignored) {}
        return hits;
    }

    private int forceNode(android.view.View v, android.view.View root,
                          boolean night, int depth) {
        int hits = 0;
        if (v == null || depth > 40) return 0;
        try {
            String entry = idEntry(v);
            String cls = v.getClass().getName();
            int card = monetRole(night ? "containerHigh" : "containerLow", night);
            if (entry != null && (entry.equals("clipboard_item_layout")
                    || entry.equals("phrase_item_layout")
                    || entry.contains("item_layout"))) {
                // v1.0.013：标记条目卡片，后续刷白被拦截
                synchronized (cardMarked) { cardMarked.add(v); }
                Integer cur = drawableColor(v.getBackground());
                if (cur == null || cur != card) {
                    setCardBackground(v, card);
                    hits++;
                } else {
                    markCardDrawable(v.getBackground(), card);
                }
                if (clearWhiteForeground(v)) hits++;
            } else if ((entry != null && entry.equals("clipboard_top_navigator"))
                    || cls.contains("TopNavigator")) {
                int track = monetRole("containerLow", night);
                Integer cur = drawableColor(v.getBackground());
                if (cur == null || cur != track) {
                    v.setBackground(roundedBg(track,
                            Math.max(dp(v, 20), v.getHeight() / 2f)));
                    hits++;
                }
                hits += forceTabTexts(v, night, 0);
            } else if (v != root && v instanceof android.view.ViewGroup
                    && root.getWidth() > 0
                    && v.getWidth() > root.getWidth() * 0.75
                    && v.getHeight() > dp(v, 36) && v.getHeight() < dp(v, 170)
                    && !containsList(v, 0)
                    && (entry == null || (!entry.contains("title")
                            && !entry.contains("inside")
                            && !entry.contains("outside")
                            && !entry.contains("list_view")
                            && !entry.contains("scroll")))) {
                // 大面积条目卡片兜底（id 名未知时）：无条件强制（v1.0.012，
                // 纯白卡背景可能是子层/透明容器+白子 View，只认背景存在会漏）
                Integer cur = drawableColor(v.getBackground());
                if (cur == null || cur != card) {
                    v.setBackground(roundedBg(card, dp(v, 16)));
                    hits++;
                }
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    hits += forceNode(g.getChildAt(i), root, night, depth + 1);
            }
        } catch (Throwable ignored) {}
        return hits;
    }

    private boolean containsList(android.view.View v, int depth) {
        if (v == null || depth > 6) return false;
        try {
            String cls = v.getClass().getName();
            if (cls.contains("RecyclerView") || cls.contains("ListView")
                    || cls.contains("ScrollView")) return true;
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    if (containsList(g.getChildAt(i), depth + 1)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** 胶囊 tab 文字强制 onSurface（选中态由轨道/选中块区分）。 */
    private int forceTabTexts(android.view.View v, boolean night, int depth) {
        int hits = 0;
        if (v == null || depth > 8) return 0;
        try {
            if (v instanceof android.widget.TextView) {
                android.widget.TextView tv = (android.widget.TextView) v;
                int want = monetRole("onSurface", night);
                if (want != 0 && tv.getCurrentTextColor() != want) {
                    tv.setTextColor(want);
                    hits++;
                }
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    hits += forceTabTexts(g.getChildAt(i), night, depth + 1);
            }
        } catch (Throwable ignored) {}
        return hits;
    }

    private Integer mapPanelColor(int orig, boolean night) {
        try {
            Object[] row = PHRASE_VALUE_MAP.get(orig);
            if (row == null) return null;
            return phraseExactColor(row, orig >>> 24, night);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private int recolorView(android.view.View v, boolean night, int depth) {
        int hits = 0;
        if (v == null || depth > 40) return 0;
        try {
            android.graphics.drawable.Drawable bg = v.getBackground();
            if (bg != null) hits += recolorDrawable(bg, night, 0);
        } catch (Throwable ignored) {}
        try {
            if (v instanceof android.widget.TextView) {
                android.widget.TextView tv = (android.widget.TextView) v;
                Integer c = mapPanelColor(tv.getCurrentTextColor(), night);
                if (c != null) { tv.setTextColor(c); hits++; }
            }
        } catch (Throwable ignored) {}
        try {
            if (v instanceof android.widget.ImageView) {
                android.widget.ImageView iv = (android.widget.ImageView) v;
                android.content.res.ColorStateList tint = iv.getImageTintList();
                if (tint != null) {
                    Integer c = mapPanelColor(tint.getDefaultColor(), night);
                    if (c != null) {
                        iv.setImageTintList(
                                android.content.res.ColorStateList.valueOf(c));
                        hits++;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++)
                    hits += recolorView(g.getChildAt(i), night, depth + 1);
            }
        } catch (Throwable ignored) {}
        return hits;
    }

    private int recolorDrawable(android.graphics.drawable.Drawable d,
                                boolean night, int depth) {
        int hits = 0;
        if (d == null || depth > 6) return 0;
        try {
            if (d instanceof android.graphics.drawable.ColorDrawable) {
                android.graphics.drawable.ColorDrawable cd =
                        (android.graphics.drawable.ColorDrawable) d;
                Integer c = mapPanelColor(cd.getColor(), night);
                if (c != null) { cd.mutate(); cd.setColor(c); hits++; }
            } else if (d instanceof android.graphics.drawable.GradientDrawable) {
                android.graphics.drawable.GradientDrawable gd =
                        (android.graphics.drawable.GradientDrawable) d;
                android.content.res.ColorStateList csl = gd.getColor();
                if (csl != null) {
                    Integer c = mapPanelColor(csl.getDefaultColor(), night);
                    if (c != null) { gd.mutate(); gd.setColor(c); hits++; }
                }
                int[] cols = gd.getColors();
                if (cols != null) {
                    boolean changed = false;
                    int[] out = cols.clone();
                    for (int i = 0; i < out.length; i++) {
                        Integer c = mapPanelColor(out[i], night);
                        if (c != null) { out[i] = c; changed = true; }
                    }
                    if (changed) { gd.mutate(); gd.setColors(out); hits++; }
                }
            } else if (d instanceof android.graphics.drawable.LayerDrawable) {
                android.graphics.drawable.LayerDrawable ld =
                        (android.graphics.drawable.LayerDrawable) d;
                for (int i = 0; i < ld.getNumberOfLayers(); i++)
                    hits += recolorDrawable(ld.getDrawable(i), night, depth + 1);
            } else if (d instanceof android.graphics.drawable.StateListDrawable) {
                android.graphics.drawable.StateListDrawable sd =
                        (android.graphics.drawable.StateListDrawable) d;
                try {
                    Method cnt = sd.getClass().getMethod("getStateCount");
                    Method at = sd.getClass().getMethod("getStateDrawable", int.class);
                    int n = (Integer) cnt.invoke(sd);
                    for (int i = 0; i < n; i++) {
                        Object child = at.invoke(sd, i);
                        if (child instanceof android.graphics.drawable.Drawable)
                            hits += recolorDrawable(
                                    (android.graphics.drawable.Drawable) child,
                                    night, depth + 1);
                    }
                } catch (Throwable ignored) {}
            } else if (d instanceof android.graphics.drawable.InsetDrawable) {
                hits += recolorDrawable(
                        ((android.graphics.drawable.InsetDrawable) d).getDrawable(),
                        night, depth + 1);
            }
        } catch (Throwable ignored) {}
        return hits;
    }

    private void refreshPhraseColors() {
        if (phraseCtx == null) return;
        phraseLight = systemColors(phraseCtx, false);
        phraseDark = systemColors(phraseCtx, true);
        // v1.0.018：打印解析到的系统色，确认读取正确（lowest 浅色可能为纯白 #ffffffff，属正常）
        log(Log.INFO, TAG, "phrase Monet colors ready light[container="
                + hex(roleColor("container", phraseLight))
                + " containerLow=" + hex(roleColor("containerLow", phraseLight))
                + " lowest=" + hex(roleColor("lowest", phraseLight))
                + " secondaryContainer=" + hex(roleColor("secondaryContainer", phraseLight))
                + " primary=" + hex(roleColor("primary", phraseLight))
                + "] dark[container=" + hex(roleColor("container", phraseDark))
                + " containerLow=" + hex(roleColor("containerLow", phraseDark))
                + " lowest=" + hex(roleColor("lowest", phraseDark))
                + " secondaryContainer=" + hex(roleColor("secondaryContainer", phraseDark))
                + " primary=" + hex(roleColor("primary", phraseDark)) + "]");
    }

    /** 通用兜底：灰阶/蓝强调资源色 -> 莫奈色；按当前 uiMode 选浅/深套，保留 alpha */
    private int remapPhraseColor(int argb) {
        if (phraseCtx == null) return argb;
        int alpha = argb >>> 24;
        if (alpha == 0) return argb;
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        boolean night = phraseNight();
        int[] colors = night ? phraseDark : phraseLight;
        if (colors == null) return argb;
        int role;
        if (b > r + 30 && b > g + 15 && max - min > 40) {
            role = roleColor("primary", colors);
        } else if (max - min > 25) {
            return argb; // 其他彩色保留
        } else if (!night) {
            if (min > 245) role = roleColor("containerLow", colors);    // 白卡片(v1.0.018: lowest 浅色为纯白)
            else if (min > 215) role = roleColor("container", colors);  // 浅灰面板底
            else if (min > 170) role = roleColor("secondaryContainer", colors); // 选中胶囊
            else if (min > 90) role = roleColor("onSurfaceVariant", colors);
            else role = roleColor("onSurface", colors);                 // 黑字
        } else {
            if (min < 25) role = roleColor("container", colors);
            else if (min < 60) role = roleColor("containerHigh", colors);
            else if (min < 110) role = roleColor("secondaryContainer", colors);
            else if (min < 180) role = roleColor("onSurfaceVariant", colors);
            else role = roleColor("onSurface", colors);
        }
        return (alpha << 24) | (role & 0x00FFFFFF);
    }

    /** 按候选名依次加载宿主类；全部失败时抛错并在日志中列出尝试过的候选名 */
    private Class<?> loadHostClass(boolean initialize, String... candidates) throws ClassNotFoundException {
        StringBuilder tried = new StringBuilder();
        Throwable last = null;
        for (String name : candidates) {
            if (tried.length() > 0) tried.append(", ");
            tried.append(name);
            try {
                return Class.forName(name, initialize, hostLoader);
            } catch (Throwable t) {
                last = t;
            }
        }
        log(Log.WARN, TAG, "loadHostClass failed, tried=[" + tried + "]", last);
        ClassNotFoundException e = new ClassNotFoundException("none of [" + tried + "] found");
        if (last != null) e.initCause(last);
        throw e;
    }

    private synchronized void apply(Context ctx) {
        if (ctx == null || hostLoader == null) return;
        try {
            int[] light = systemColors(ctx, false);
            int[] dark = systemColors(ctx, true);
            String sig = java.util.Arrays.toString(light) + java.util.Arrays.toString(dark);
            if (sig.equals(lastSignature)) return;
            Class<?> tr2 = loadHostClass(true, "tr2", "defpackage.tr2");
            String[] fields = {"d", "e", "f", "g"};
            boolean[] isDark = {false, true, false, true};
            for (int i = 0; i < fields.length; i++) {
                Field f = tr2.getDeclaredField(fields[i]);
                f.setAccessible(true);
                Object cur = f.get(null);
                if (cur == null) continue;
                Object base = originals.get(fields[i]);
                if (base == null) {
                    base = cur;
                    originals.put(fields[i], base);
                }
                Object clone = cloneKeyboardColors(base, isDark[i] ? dark : light, isDark[i]);
                setStaticFinal(f, clone);
            }
            // 发送键禁用态资源色映射：背景 secondaryContainer 半透明，文字 onSurface 半透明
            resourceColorOverrides.clear();
            String[][] resMap = {
                    {"key_bg_send_disabled_light", "secondaryContainer", "0"},
                    {"key_bg_send_disabled_dark", "secondaryContainer", "1"},
                    {"key_text_send_disabled_light", "onSurface", "0"},
                    {"key_text_send_disabled_dark", "onSurface", "1"},
            };
            for (String[] e : resMap) {
                int id = ctx.getResources().getIdentifier(e[0], "color", TARGET);
                if (id != 0) {
                    int rgb = roleColor(e[1], "1".equals(e[2]) ? dark : light) & 0x00FFFFFF;
                    resourceColorOverrides.put(id, (0x99 << 24) | rgb);
                }
            }
            lastSignature = sig;
            log(Log.INFO, TAG, "Monet colors applied");
        } catch (Throwable t) {
            log(Log.WARN, TAG, "apply failed", t);
        }
    }

    /** 角色顺序与 FIELD_ROLES 对应 */
    private int[] systemColors(Context ctx, boolean dark) {
        String s = dark ? "_dark" : "_light";
        String[] names = {
                "system_surface_container", "system_surface_container_low",
                "system_surface_container_lowest", "system_surface_container_high",
                "system_secondary_container", "system_primary", "system_on_primary",
                "system_on_surface", "system_on_surface_variant",
                "system_outline", "system_outline_variant"
        };
        int[] out = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            int id = ctx.getResources().getIdentifier(names[i] + s, "color", "android");
            out[i] = id != 0 ? ctx.getColor(id) : 0xFF888888;
        }
        return out;
    }

    private int roleColor(String role, int[] c) {
        switch (role) {
            case "container": return c[0];
            case "containerLow": return c[1];
            case "lowest": return c[2];
            case "containerHigh": return c[3];
            case "secondaryContainer": return c[4];
            case "primary": return c[5];
            case "onPrimary": return c[6];
            case "onSurface": return c[7];
            case "onSurfaceVariant": return c[8];
            case "outline": return c[9];
            case "outlineVariant": return c[10];
            default: return c[0];
        }
    }

    /** Compose Color(long) sRGB 打包：高 32 位为 ARGB，低 32 位为 0 */
    private static long pack(int argb) {
        return ((long) argb) << 32;
    }

    private static int unpackArgb(long v) {
        return (int) (v >>> 32);
    }

    private Object cloneKeyboardColors(Object base, int[] colors, boolean dark) throws Exception {
        Class<?> cls = base.getClass();
        List<String> longFields = new ArrayList<>();
        for (int i = 0; i < 26; i++) longFields.add(String.valueOf((char) ('a' + i)));
        for (int i = 0; i < 24; i++) longFields.add(String.valueOf((char) ('A' + i)));
        String[] subFields = {"Y", "Z", "a0", "b0", "c0", "d0", "e0", "f0", "g0", "h0"};
        Object[] args = new Object[longFields.size() + subFields.length + 1];
        for (int i = 0; i < longFields.size(); i++) {
            Field f = cls.getDeclaredField(longFields.get(i));
            f.setAccessible(true);
            long orig = f.getLong(base);
            String role = FIELD_ROLES[i];
            if ("keep".equals(role) || (orig == 0L && !BG_FIELDS[i])) {
                // orig==0 的非背景字段（如 noticeCardPressedOverlay 遮罩）保持透明；
                // 背景字段即使原值为 0（材质版）也要填莫奈色，否则露出窗口灰底
                args[i] = orig;
            } else {
                int origArgb = unpackArgb(orig);
                int alpha = FORCE_OPAQUE[i] ? 0xFF : (origArgb >>> 24);
                if (alpha == 0) alpha = 0xFF;
                if (ICON_FIELDS[i] && alpha < 0xCC) alpha = 0xCC;
                int rgb = roleColor(role, colors) & 0x00FFFFFF;
                args[i] = pack((alpha << 24) | rgb);
            }
        }
        for (int i = 0; i < subFields.length; i++) {
            Field f = cls.getDeclaredField(subFields[i]);
            f.setAccessible(true);
            Object sub = f.get(base);
            args[longFields.size() + i] = sub == null ? null : cloneSubColors(sub, colors, dark);
        }
        Field darkField = cls.getDeclaredField("i0");
        darkField.setAccessible(true);
        args[args.length - 1] = darkField.getBoolean(base);
        Constructor<?> ctor = widestConstructor(cls);
        ctor.setAccessible(true);
        return ctor.newInstance(args);
    }

    /** 子颜色对象（voice/emojiPanel/floatingBar 等）：按原色值分类映射 */
    private Object cloneSubColors(Object base, int[] colors, boolean dark) throws Exception {
        Class<?> cls = base.getClass();
        List<Field> fields = new ArrayList<>();
        for (Field f : cls.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            f.setAccessible(true);
            fields.add(f);
        }
        Collections.sort(fields, Comparator
                .comparingInt((Field f) -> f.getName().length())
                .thenComparing(Field::getName));
        Object[] args = new Object[fields.size()];
        for (int i = 0; i < fields.size(); i++) {
            Field f = fields.get(i);
            Object v = f.get(base);
            if (v instanceof Long) {
                args[i] = remapByValue((Long) v, colors, dark);
            } else {
                args[i] = v;
            }
        }
        Constructor<?> ctor = widestConstructor(cls);
        ctor.setAccessible(true);
        return ctor.newInstance(args);
    }

    private long remapByValue(long orig, int[] colors, boolean dark) {
        if (orig == 0L) return orig;
        int argb = unpackArgb(orig);
        int alpha = argb >>> 24;
        if (alpha == 0) return orig;
        int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
        int max = Math.max(r, Math.max(g, b));
        int min = Math.min(r, Math.min(g, b));
        int role;
        if (b > r + 30 && b > g + 15 && max - min > 40) {
            role = roleColor("primary", colors); // 蓝色强调色 -> primary
        } else if (max - min > 60) {
            return orig; // 其他彩色（红/绿等功能色）保留
        } else if (min > 240) {
            role = roleColor("lowest", colors);
        } else if (min > 200) {
            role = roleColor("container", colors);
        } else if (min > 120) {
            role = roleColor("secondaryContainer", colors);
        } else if (min > 40) {
            role = dark ? roleColor("containerHigh", colors)
                    : roleColor("onSurfaceVariant", colors);
        } else {
            role = roleColor("onSurface", colors);
        }
        return pack((alpha << 24) | (role & 0x00FFFFFF));
    }

    private Constructor<?> widestConstructor(Class<?> cls) {
        Constructor<?> best = null;
        for (Constructor<?> c : cls.getDeclaredConstructors()) {
            if (best == null || c.getParameterCount() > best.getParameterCount()) best = c;
        }
        return best;
    }

    private void setStaticFinal(Field f, Object value) throws Exception {
        try {
            f.setAccessible(true);
            f.set(null, value);
            return;
        } catch (Throwable ignored) {
        }
        // ART 下 static final 反射写失败时走 Unsafe
        Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeCls.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method baseM = unsafeCls.getMethod("staticFieldBase", Field.class);
        Method offsetM = unsafeCls.getMethod("staticFieldOffset", Field.class);
        Method putM = unsafeCls.getMethod("putObject", Object.class, long.class, Object.class);
        Object base = baseM.invoke(unsafe, f);
        long offset = (Long) offsetM.invoke(unsafe, f);
        putM.invoke(unsafe, base, offset, value);
    }
}
