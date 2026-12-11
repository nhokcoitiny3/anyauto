package com.mag.anyauto2;

import android.content.Context;

/** User consent is distinct from permission state and debugging restoration. */
final class SecureSettingsGrant {
    private static final String PREFS = "dev_toggle";
    private static final String CONSENT = "grant_consent";
    /* This is a capability result for this installed app/user, not worker state. */
    private static final String POLICY_BLOCKED = "grant_policy_blocked";

    static boolean consent(Context c) { return c.getSharedPreferences(PREFS, 0).getBoolean(CONSENT, false); }
    static void setConsent(Context c, boolean enabled) { c.getSharedPreferences(PREFS, 0).edit().putBoolean(CONSENT, enabled).apply(); }
    static boolean policyBlocked(Context c) { return c.getSharedPreferences(PREFS, 0).getBoolean(POLICY_BLOCKED, false); }
    static boolean shouldAutoGrant(Context c) {
        return consent(c) && !DevToggle.allowed(c) && !policyBlocked(c);
    }

    private static boolean isPolicyBlocked(String result) {
        // These are explicit framework/policy outcomes. DENIED is deliberately excluded:
        // it is a generic shell result and does not prove a persistent device policy.
        return "SHELL_PERMISSION".equals(result) || "NOT_CHANGEABLE".equals(result)
                || "POLICY_FIXED".equals(result) || "USER_RESTRICTED".equals(result)
                || "ROLE_MANAGED".equals(result);
    }

    private static boolean recordResult(Context c, WirelessAdbClient client, String result) {
        boolean granted = DevToggle.allowed(c);
        if (granted) c.getSharedPreferences(PREFS, 0).edit().remove(POLICY_BLOCKED).apply();
        else if (isPolicyBlocked(result)) c.getSharedPreferences(PREFS, 0).edit().putBoolean(POLICY_BLOCKED, true).apply();
        else c.getSharedPreferences(PREFS, 0).edit().remove(POLICY_BLOCKED).apply();
        PairDiagnostics.grantSuccess(c, "secure settings grant " + result + " " + client.grantDiagnostic()
                + (granted ? " permission confirmed" : " permission absent"));
        return granted;
    }

    static boolean tryGrant(Context c, WirelessAdbClient client) {
        if (DevToggle.allowed(c)) return true;
        if (!shouldAutoGrant(c)) return false;
        try {
            String result = client.grantSecureSettings(c.getPackageName(), android.os.Process.myUid() / 100000);
            return recordResult(c, client, result);
        } catch (Exception e) { PairDiagnostics.grantRecord(c, "secure settings grant transport", e); return DevToggle.allowed(c); }
    }
    static String grantNow(Context c, WirelessAdbClient client) {
        if (DevToggle.allowed(c)) return "Android xác nhận quyền đã được cấp.";
        if (client == null || !client.isConnected()) return "ADB chưa kết nối. Hãy thử kết nối lại Wireless ADB.";
        try {
            String result = client.grantSecureSettings(c.getPackageName(), android.os.Process.myUid() / 100000);
            boolean granted = recordResult(c, client, result);
            if (granted) return "Android xác nhận quyền đã được cấp.";
            switch (result) {
                case "OK": return "Lệnh đã chạy nhưng Android chưa xác nhận quyền.";
                case "UID": return "Phiên ADB không chạy dưới quyền shell; không thể cấp quyền.";
                case "USER_RESTRICTED": return "Android hạn chế shell truy cập người dùng hiện tại.";
                case "CROSS_USER": return "Android từ chối cấp quyền giữa các người dùng.";
                case "SHELL_PERMISSION": return "Android từ chối lệnh cấp quyền trên thiết bị này.";
                case "NOT_CHANGEABLE": return "Android báo quyền này không thể thay đổi bằng pm grant.";
                case "NOT_REQUESTED": return "Android báo ứng dụng chưa khai báo quyền cần cấp.";
                case "ROLE_MANAGED": return "Android báo quyền do vai trò hệ thống quản lý.";
                case "POLICY_FIXED": return "Android báo quyền bị cố định bởi chính sách.";
                case "DENIED": return "Android từ chối lệnh cấp quyền; nguyên nhân chưa xác định. Xem chẩn đoán rồi thử lại thủ công.";
                case "PACKAGE": return "Android không tìm thấy ứng dụng cho người dùng hiện tại.";
                case "TIMEOUT": return "Lệnh cấp quyền hết thời gian chờ.";
                case "NO_RESULT": return "Phiên lệnh kết thúc mà không trả kết quả cấp quyền.";
                default: return "Trình quản lý gói Android báo lỗi cấp quyền. Xem chẩn đoán.";
            }
        } catch (Exception e) {
            PairDiagnostics.grantRecord(c, "secure settings grant transport", e);
            if (DevToggle.allowed(c)) return "Android xác nhận quyền đã được cấp.";
            return "Lỗi truyền lệnh cấp quyền qua ADB. Xem chẩn đoán để kiểm tra.";
        }
    }
    private SecureSettingsGrant() { }
}
