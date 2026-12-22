package pl.edu.bidroom.client.ui;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.win32.W32APIOptions;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/** Applies native Windows 10/11 DWM dark/light title bar colors to JavaFX windows. */
final class WindowTitleBar {
    private static final boolean WINDOWS = System.getProperty("os.name", "")
        .toLowerCase(Locale.ROOT).contains("win");
    private static final int DWMWA_USE_IMMERSIVE_DARK_MODE_OLD = 19;
    private static final int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
    private static final int DWMWA_CAPTION_COLOR = 35;
    private static final int DWMWA_TEXT_COLOR = 36;
    private static final int SWP_NOSIZE = 0x0001;
    private static final int SWP_NOMOVE = 0x0002;
    private static final int SWP_NOZORDER = 0x0004;
    private static final int SWP_NOACTIVATE = 0x0010;
    private static final int SWP_FRAMECHANGED = 0x0020;

    // Win32 COLORREF uses 0x00BBGGRR byte order.
    private static final int DARK_CAPTION_BGR = 0x002B2120;  // #20212B (.topbar dark)
    private static final int DARK_TEXT_BGR = 0x00F6EFF1;     // #F1EFF6 (-room-text dark)
    private static final int LIGHT_CAPTION_BGR = 0x00FFFFFF; // #FFFFFF (.topbar light)
    private static final int LIGHT_TEXT_BGR = 0x003A2414;    // #14243A (-room-text light)

    private interface User32 extends StdCallLibrary {
        User32 INSTANCE = Native.load("user32", User32.class, W32APIOptions.DEFAULT_OPTIONS);

        interface WndEnumProc extends StdCallCallback {
            boolean callback(Pointer hWnd, Pointer arg);
        }

        boolean EnumWindows(WndEnumProc lpEnumFunc, Pointer arg);
        int GetWindowThreadProcessId(Pointer hWnd, IntByReference lpdwProcessId);
        int GetWindowTextW(Pointer hWnd, char[] lpString, int nMaxCount);
        boolean IsWindowVisible(Pointer hWnd);
        boolean SetWindowPos(Pointer hWnd, Pointer hWndInsertAfter, int x, int y, int cx, int cy, int flags);
    }

    private interface Dwmapi extends StdCallLibrary {
        Dwmapi INSTANCE = Native.load("dwmapi", Dwmapi.class, W32APIOptions.DEFAULT_OPTIONS);

        int DwmSetWindowAttribute(Pointer hwnd, int dwAttribute, IntByReference pvAttribute, int cbAttribute);
    }

    private WindowTitleBar() { }

    static void apply(Window window, boolean dark) {
        if (!WINDOWS || window == null || !window.isShowing()) return;
        String title = window instanceof Stage stage ? stage.getTitle() : null;
        if (title == null || title.isBlank()) return;
        applyByTitle(title, dark);
    }

    static void applyByTitle(String title, boolean dark) {
        if (!WINDOWS || title == null || title.isBlank()) return;
        try {
            long currentPid = ProcessHandle.current().pid();
            Pointer hwnd = findProcessWindow(currentPid, title);
            if (hwnd == null) return;

            IntByReference darkFlag = new IntByReference(dark ? 1 : 0);
            int hr = Dwmapi.INSTANCE.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, darkFlag, 4);
            if (hr != 0) {
                Dwmapi.INSTANCE.DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE_OLD, darkFlag, 4);
            }
            IntByReference captionColor = new IntByReference(dark ? DARK_CAPTION_BGR : LIGHT_CAPTION_BGR);
            IntByReference textColor = new IntByReference(dark ? DARK_TEXT_BGR : LIGHT_TEXT_BGR);
            Dwmapi.INSTANCE.DwmSetWindowAttribute(hwnd, DWMWA_CAPTION_COLOR, captionColor, 4);
            Dwmapi.INSTANCE.DwmSetWindowAttribute(hwnd, DWMWA_TEXT_COLOR, textColor, 4);
            User32.INSTANCE.SetWindowPos(hwnd, null, 0, 0, 0, 0,
                SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
        } catch (Throwable ignored) {
            // Gracefully ignore on unsupported Windows builds or headless environments.
        }
    }

    private static Pointer findProcessWindow(long pid, String expectedTitle) {
        AtomicReference<Pointer> match = new AtomicReference<>();
        char[] buffer = new char[512];
        IntByReference windowPid = new IntByReference();
        User32.INSTANCE.EnumWindows((hWnd, arg) -> {
            if (!User32.INSTANCE.IsWindowVisible(hWnd)) return true;
            User32.INSTANCE.GetWindowThreadProcessId(hWnd, windowPid);
            if (windowPid.getValue() != pid) return true;
            int len = User32.INSTANCE.GetWindowTextW(hWnd, buffer, buffer.length);
            if (len > 0 && expectedTitle.equals(new String(buffer, 0, len))) {
                match.set(hWnd);
                return false;
            }
            return true;
        }, null);
        return match.get();
    }
}
