package org.shadowrelay.android;

/** 四套主题的 Android 系统栏底色（与 WebView CSS 变量保持一致）。 */
final class ThemeColors {
    private ThemeColors() {
    }

    static int background(String theme) {
        switch (theme == null ? "" : theme) {
            case "frost":
                return 0xFFEEF4FF;
            case "noir":
                return 0xFFF5EBDD;
            case "lilac":
                return 0xFF120F2E;
            case "neon":
            default:
                return 0xFF050A14;
        }
    }

    static boolean isLight(String theme) {
        return "frost".equals(theme) || "noir".equals(theme);
    }
}
