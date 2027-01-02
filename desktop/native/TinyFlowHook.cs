using System;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Automation;
using System.Windows.Forms;

namespace TinyFlowHook
{
    static class Program
    {
        private const int WH_KEYBOARD_LL = 13;
        private const int WM_KEYDOWN = 0x0100;
        private const int WM_KEYUP = 0x0101;
        private const int WM_SYSKEYDOWN = 0x0104;
        private const int WM_SYSKEYUP = 0x0105;

        private const int VK_LMENU = 0xA4;
        private const int VK_RMENU = 0xA5;
        private const int VK_MENU = 0x12;
        private const int VK_RETURN = 0x0D;
        private const int VK_TAB = 0x09;

        private const uint INPUT_KEYBOARD = 1;
        private const uint KEYEVENTF_KEYUP = 0x0002;
        private const uint KEYEVENTF_UNICODE = 0x0004;

        private static IntPtr _hookId = IntPtr.Zero;
        private static LowLevelKeyboardProc _proc = HookCallback;
        private static readonly object _outLock = new object();
        private static readonly JavaScriptSerializer _json = new JavaScriptSerializer();

        private static volatile bool _altDown = false;
        private static volatile bool _altComboUsed = false;
        private static volatile bool _hasCursor = false;
        private static volatile int _caretX = -1;
        private static volatile int _caretY = -1;
        private static volatile int _lastCursorSig = -1;
        private static volatile bool _running = true;

        private delegate IntPtr LowLevelKeyboardProc(int nCode, IntPtr wParam, IntPtr lParam);

        [StructLayout(LayoutKind.Sequential)]
        private struct KBDLLHOOKSTRUCT
        {
            public uint vkCode;
            public uint scanCode;
            public uint flags;
            public uint time;
            public IntPtr dwExtraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct RECT
        {
            public int Left;
            public int Top;
            public int Right;
            public int Bottom;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct POINT
        {
            public int X;
            public int Y;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct GUITHREADINFO
        {
            public int cbSize;
            public int flags;
            public IntPtr hwndActive;
            public IntPtr hwndFocus;
            public IntPtr hwndCapture;
            public IntPtr hwndMenuOwner;
            public IntPtr hwndMoveSize;
            public IntPtr hwndCaret;
            public RECT rcCaret;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct INPUT
        {
            public uint type;
            public InputUnion U;
        }

        [StructLayout(LayoutKind.Explicit)]
        private struct InputUnion
        {
            [FieldOffset(0)] public MOUSEINPUT mi;
            [FieldOffset(0)] public KEYBDINPUT ki;
            [FieldOffset(0)] public HARDWAREINPUT hi;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct MOUSEINPUT
        {
            public int dx;
            public int dy;
            public uint mouseData;
            public uint dwFlags;
            public uint time;
            public IntPtr dwExtraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct KEYBDINPUT
        {
            public ushort wVk;
            public ushort wScan;
            public uint dwFlags;
            public uint time;
            public IntPtr dwExtraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct HARDWAREINPUT
        {
            public uint uMsg;
            public ushort wParamL;
            public ushort wParamH;
        }

        [DllImport("user32.dll", SetLastError = true)]
        private static extern IntPtr SetWindowsHookEx(int idHook, LowLevelKeyboardProc lpfn, IntPtr hMod, uint dwThreadId);

        [DllImport("user32.dll", SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool UnhookWindowsHookEx(IntPtr hhk);

        [DllImport("user32.dll")]
        private static extern IntPtr CallNextHookEx(IntPtr hhk, int nCode, IntPtr wParam, IntPtr lParam);

        [DllImport("kernel32.dll", CharSet = CharSet.Auto, SetLastError = true)]
        private static extern IntPtr GetModuleHandle(string lpModuleName);

        [DllImport("user32.dll")]
        private static extern IntPtr GetForegroundWindow();

        [DllImport("user32.dll")]
        private static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);

        [DllImport("user32.dll")]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool GetGUIThreadInfo(uint idThread, ref GUITHREADINFO lpgui);

        [DllImport("user32.dll")]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool ClientToScreen(IntPtr hWnd, ref POINT lpPoint);

        [DllImport("user32.dll", SetLastError = true)]
        private static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

        private static void Emit(object obj)
        {
            lock (_outLock)
            {
                try
                {
                    Console.Out.WriteLine(_json.Serialize(obj));
                    Console.Out.Flush();
                }
                catch { }
            }
        }

        private static bool IsAltKey(uint vk)
        {
            return vk == VK_LMENU || vk == VK_RMENU || vk == VK_MENU;
        }

        private static IntPtr HookCallback(int nCode, IntPtr wParam, IntPtr lParam)
        {
            if (nCode >= 0)
            {
                int msg = wParam.ToInt32();
                var kb = (KBDLLHOOKSTRUCT)Marshal.PtrToStructure(lParam, typeof(KBDLLHOOKSTRUCT));

                if (IsAltKey(kb.vkCode))
                {
                    if (msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN)
                    {
                        if (!_altDown)
                        {
                            _altDown = true;
                            _altComboUsed = false;
                        }
                    }
                    else if (msg == WM_KEYUP || msg == WM_SYSKEYUP)
                    {
                        bool cleanTap = _altDown && !_altComboUsed;
                        _altDown = false;
                        _altComboUsed = false;
                        if (cleanTap)
                        {
                            Emit(new
                            {
                                @event = "alt_tap",
                                hasCursor = _hasCursor,
                                caretX = _caretX,
                                caretY = _caretY,
                                key = kb.vkCode == VK_RMENU ? "right" : "left"
                            });
                        }
                    }
                }
                else if (_altDown && (msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN))
                {
                    // Alt+Tab, Alt+F4, Alt+Left, etc. -> ignore so we never hijack shortcuts
                    _altComboUsed = true;
                }
            }
            return CallNextHookEx(_hookId, nCode, wParam, lParam);
        }

        private static void CursorPollLoop()
        {
            while (_running)
            {
                try
                {
                    bool found = false;
                    int cx = -1, cy = -1;

                    IntPtr fg = GetForegroundWindow();
                    if (fg != IntPtr.Zero)
                    {
                        uint pid;
                        uint tid = GetWindowThreadProcessId(fg, out pid);

                        // 1) Fast Win32 caret detection (Notepad, Win32 edits, terminals, etc.)
                        var gti = new GUITHREADINFO();
                        gti.cbSize = Marshal.SizeOf(typeof(GUITHREADINFO));
                        if (GetGUIThreadInfo(tid, ref gti) && gti.hwndCaret != IntPtr.Zero)
                        {
                            POINT pt = new POINT { X = gti.rcCaret.Left, Y = (gti.rcCaret.Top + gti.rcCaret.Bottom) / 2 };
                            if (ClientToScreen(gti.hwndCaret, ref pt) && (pt.X > 0 || pt.Y > 0))
                            {
                                found = true;
                                cx = pt.X;
                                cy = pt.Y;
                            }
                        }

                        // 2) UI Automation fallback (Chrome, Edge, VS Code, Electron, WhatsApp, Slack, Word)
                        if (!found)
                        {
                            var el = AutomationElement.FocusedElement;
                            if (el != null)
                            {
                                var current = el.Current;
                                bool isPwd = false;
                                try { isPwd = current.IsPassword; } catch { }

                                if (!isPwd)
                                {
                                    bool editable = false;
                                    ControlType ct = current.ControlType;
                                    object pat;
                                    if (el.TryGetCurrentPattern(ValuePattern.Pattern, out pat))
                                    {
                                        var vp = pat as ValuePattern;
                                        if (vp != null && !vp.Current.IsReadOnly) editable = true;
                                    }
                                    if (!editable && (ct == ControlType.Edit || ct == ControlType.Document))
                                    {
                                        object tpObj;
                                        if (el.TryGetCurrentPattern(TextPattern.Pattern, out tpObj))
                                            editable = true;
                                        else if (ct == ControlType.Edit && current.IsEnabled && current.IsKeyboardFocusable)
                                            editable = true;
                                    }

                                    if (editable)
                                    {
                                        found = true;
                                        try
                                        {
                                            object tpObj;
                                            if (el.TryGetCurrentPattern(TextPattern.Pattern, out tpObj))
                                            {
                                                var tp = tpObj as TextPattern;
                                                var sel = tp != null ? tp.GetSelection() : null;
                                                if (sel != null && sel.Length > 0)
                                                {
                                                    var rects = sel[0].GetBoundingRectangles();
                                                    if (rects != null && rects.Length > 0)
                                                    {
                                                        var r = rects[0];
                                                        if (!double.IsInfinity(r.Left) && !double.IsNaN(r.Left))
                                                        {
                                                            cx = (int)r.Left;
                                                            cy = (int)(r.Top + r.Height / 2.0);
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        catch { }

                                        if (cx < 0 || cy < 0)
                                        {
                                            var br = current.BoundingRectangle;
                                            if (!br.IsEmpty && !double.IsInfinity(br.Left))
                                            {
                                                cx = (int)(br.Left + Math.Min(80.0, br.Width / 2.0));
                                                cy = (int)(br.Top + br.Height / 2.0);
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    _hasCursor = found;
                    if (found)
                    {
                        _caretX = cx;
                        _caretY = cy;
                    }

                    int sig = (found ? 1 : 0) * 10000000 + ((cx / 16) & 0x3FF) * 1024 + ((cy / 16) & 0x3FF);
                    if (sig != _lastCursorSig)
                    {
                        _lastCursorSig = sig;
                        Emit(new
                        {
                            @event = "cursor",
                            active = found,
                            caretX = cx,
                            caretY = cy
                        });
                    }
                }
                catch { }
                Thread.Sleep(140);
            }
        }

        private static void TypeUnicodeDirect(string text)
        {
            if (string.IsNullOrEmpty(text)) return;

            // Release Alt if somehow held so typed chars aren't treated as Alt shortcuts
            var list = new System.Collections.Generic.List<INPUT>(text.Length * 2);
            foreach (char ch in text)
            {
                if (ch == '\r') continue;
                if (ch == '\n')
                {
                    list.Add(MakeVk(VK_RETURN, false));
                    list.Add(MakeVk(VK_RETURN, true));
                }
                else if (ch == '\t')
                {
                    list.Add(MakeVk(VK_TAB, false));
                    list.Add(MakeVk(VK_TAB, true));
                }
                else
                {
                    list.Add(MakeUnicode(ch, false));
                    list.Add(MakeUnicode(ch, true));
                }
            }

            if (list.Count == 0) return;

            // Send in chunks of 64 events for ultra-fast, rock-solid direct cursor typing
            int size = Marshal.SizeOf(typeof(INPUT));
            const int chunk = 64;
            for (int i = 0; i < list.Count; i += chunk)
            {
                int n = Math.Min(chunk, list.Count - i);
                var arr = new INPUT[n];
                list.CopyTo(i, arr, 0, n);
                SendInput((uint)n, arr, size);
                if (i + chunk < list.Count) Thread.Sleep(4);
            }
        }

        private static INPUT MakeUnicode(char ch, bool keyUp)
        {
            var inp = new INPUT();
            inp.type = INPUT_KEYBOARD;
            inp.U.ki.wVk = 0;
            inp.U.ki.wScan = ch;
            inp.U.ki.dwFlags = KEYEVENTF_UNICODE | (keyUp ? KEYEVENTF_KEYUP : 0);
            return inp;
        }

        private static INPUT MakeVk(ushort vk, bool keyUp)
        {
            var inp = new INPUT();
            inp.type = INPUT_KEYBOARD;
            inp.U.ki.wVk = vk;
            inp.U.ki.wScan = 0;
            inp.U.ki.dwFlags = keyUp ? KEYEVENTF_KEYUP : 0;
            return inp;
        }

        private static void StdinLoop()
        {
            try
            {
                string line;
                while ((line = Console.In.ReadLine()) != null)
                {
                    if (string.IsNullOrWhiteSpace(line)) continue;
                    var msg = _json.Deserialize<System.Collections.Generic.Dictionary<string, object>>(line);
                    if (msg == null || !msg.ContainsKey("cmd")) continue;
                    string cmd = Convert.ToString(msg["cmd"]);
                    if (cmd == "type" && msg.ContainsKey("text"))
                    {
                        string text = Convert.ToString(msg["text"]);
                        TypeUnicodeDirect(text);
                        Emit(new { @event = "typed", ok = true, length = text.Length });
                    }
                    else if (cmd == "quit")
                    {
                        _running = false;
                        Application.Exit();
                        break;
                    }
                }
            }
            catch { }
        }

        [STAThread]
        static void Main()
        {
            Console.InputEncoding = Encoding.UTF8;
            Console.OutputEncoding = Encoding.UTF8;

            using (var curProcess = Process.GetCurrentProcess())
            using (var curModule = curProcess.MainModule)
            {
                _hookId = SetWindowsHookEx(WH_KEYBOARD_LL, _proc, GetModuleHandle(curModule.ModuleName), 0);
            }

            Emit(new { @event = "ready", hookOk = _hookId != IntPtr.Zero });

            var pollThread = new Thread(CursorPollLoop) { IsBackground = true };
            pollThread.SetApartmentState(ApartmentState.MTA);
            pollThread.Start();

            var inThread = new Thread(StdinLoop) { IsBackground = true };
            inThread.Start();

            Application.Run();

            _running = false;
            if (_hookId != IntPtr.Zero) UnhookWindowsHookEx(_hookId);
        }
    }
}
