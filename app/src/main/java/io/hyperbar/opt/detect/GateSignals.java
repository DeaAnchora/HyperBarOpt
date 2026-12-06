package io.hyperbar.opt.detect;

import java.util.Locale;

/** Per-inspection keyword flags only. Never holds, logs, or exports matched UI text. */
public final class GateSignals {
    static final String PRIVACY_REASON = "弹出隐私或用户协议窗口";
    public static final String LOGIN_REASON = "停留在登录或注册页面";
    public static final String GUIDE_REASON = "停留在首次引导页面";
    static final String PERMISSION_REASON = "弹出权限申请窗口";
    public static final String DIALOG_REASON = "弹出浮窗或对话框";

    private static final String[] PRIVACY = {"隐私政策", "用户协议", "隐私保护", "服务协议", "个人信息保护", "隐私权政策",
            "privacy policy", "terms of service", "user agreement"};
    private static final String[] ACTION = {"同意", "不同意", "暂不使用", "退出", "仅浏览", "agree", "accept", "decline", "disagree"};
    private static final String[] LOGIN = {"手机号登录", "一键登录", "本机号码一键登录", "验证码登录", "密码登录", "登录/注册",
            "注册/登录", "立即登录", "请先登录", "微信登录", "账号登录", "sign in", "log in", "create account", "welcome back"};
    private static final String[] GUIDE = {"立即体验", "开始使用", "开启体验", "进入应用", "跳过引导", "get started"};
    private static final String[] PERMISSION = {"权限申请", "申请以下权限", "需要获取以下权限", "开启权限", "去授权"};

    private boolean privacy, action, login, guide, permission;

    void observe(CharSequence text) {
        if (text == null || text.length() == 0) return;
        String normalized = text.toString().toLowerCase(Locale.ROOT);
        if (!privacy) privacy = contains(normalized, PRIVACY);
        if (!action) action = contains(normalized, ACTION);
        if (!login) login = contains(normalized, LOGIN);
        if (!guide) guide = contains(normalized, GUIDE);
        if (!permission) permission = contains(normalized, PERMISSION);
    }

    String reason(boolean dialogWindow, boolean hasBottomTabBar) {
        if (!dialogWindow && hasBottomTabBar) return "";
        if (privacy && action) return PRIVACY_REASON;
        if (!hasBottomTabBar && login) return LOGIN_REASON;
        if (!hasBottomTabBar && guide) return GUIDE_REASON;
        if (permission) return PERMISSION_REASON;
        return dialogWindow ? DIALOG_REASON : "";
    }

    private static boolean contains(String text, String[] tokens) {
        for (String token : tokens) {
            int from = 0;
            boolean english = latinLetter(token.charAt(0));
            for (int at; (at = text.indexOf(token, from)) >= 0; from = at + 1) {
                int end = at + token.length();
                // In particular, "agree" in "user agreement" is not a separate action.
                if (!english || ((at == 0 || !latinLetter(text.charAt(at - 1)))
                        && (end == text.length() || !latinLetter(text.charAt(end))))) return true;
            }
        }
        return false;
    }

    private static boolean latinLetter(char c) { return c >= 'a' && c <= 'z'; }
}
