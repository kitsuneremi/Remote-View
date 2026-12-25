using System.ComponentModel;
using System.Net;
using System.Runtime.InteropServices;
using System.Text;

namespace RemoteView.Host;

internal static class RemoteInputController
{
    private const uint MouseLeftDown = 0x0002;
    private const uint MouseLeftUp = 0x0004;
    private const uint MouseRightDown = 0x0008;
    private const uint MouseRightUp = 0x0010;
    private const uint KeyUp = 0x0002;
    private const uint KeyUnicode = 0x0004;
    private const uint InputMouse = 0;
    private const uint InputKeyboard = 1;
    private static readonly object InputLock = new();
    private static readonly Dictionary<IPAddress, HashSet<byte>> PressedKeys = new();
    private static readonly Dictionary<IPAddress, HashSet<string>> PressedButtons = new();
    private static readonly UTF8Encoding StrictUtf8 = new(false, true);

    public static void Process(IPAddress client, string message)
    {
        if (message.Length > 1500)
        {
            return;
        }
        var parts = message.Split('|');
        if (parts.Length < 2 || parts[0] != "RVINPUT")
        {
            return;
        }

        lock (InputLock)
        {
            switch (parts[1])
            {
                case "RELEASE" when parts.Length == 2:
                    ReleaseAllForClient(client);
                    break;
                case "MOVE" when parts.Length == 4 &&
                    TryReadCoordinate(parts[2], out var x) &&
                    TryReadCoordinate(parts[3], out var y):
                    MoveAbsolute(x, y);
                    break;
                case "REL" when parts.Length == 4 &&
                    int.TryParse(parts[2], out var dx) &&
                    int.TryParse(parts[3], out var dy) &&
                    dx is >= -1000 and <= 1000 &&
                    dy is >= -1000 and <= 1000:
                    MoveRelative(dx, dy);
                    break;
                case "PAD" when parts.Length == 4 &&
                    int.TryParse(parts[2], out var padDx) &&
                    int.TryParse(parts[3], out var padDy) &&
                    padDx is >= -2048 and <= 2048 &&
                    padDy is >= -2048 and <= 2048:
                    MoveTouchpad(padDx, padDy);
                    break;
                case "BUTTON" when parts.Length == 4:
                    SetButton(client, parts[2], parts[3]);
                    break;
                case "KEY" when parts.Length == 4 &&
                    byte.TryParse(parts[3], out var keyCode) &&
                    keyCode != 0:
                    SetKey(client, keyCode, parts[2]);
                    break;
                case "TEXT" when parts.Length == 3:
                    SendText(parts[2]);
                    break;
            }
        }
    }

    public static void ReleaseAllForClient(IPAddress client)
    {
        lock (InputLock)
        {
            if (PressedKeys.Remove(client, out var keys))
            {
                foreach (var key in keys)
                {
                    SendKeyboardInput(key, 0, KeyUp);
                }
            }

            if (PressedButtons.Remove(client, out var buttons))
            {
                foreach (var button in buttons)
                {
                    SendMouseInput(GetButtonFlags(button, pressed: false));
                }
            }
        }
    }

    private static bool TryReadCoordinate(string value, out int coordinate)
    {
        return int.TryParse(value, out coordinate) &&
            coordinate is >= 0 and <= 65535;
    }

    private static void MoveAbsolute(int x, int y)
    {
        var bounds = ScreenStreamer.FindVirtualDisplayBoundsNow()
            ?? throw new InvalidOperationException("Không tìm thấy màn hình ảo để điều khiển.");
        var screenX = bounds.Left + (int)Math.Round(x / 65535d * (bounds.Width - 1));
        var screenY = bounds.Top + (int)Math.Round(y / 65535d * (bounds.Height - 1));
        if (!SetCursorPos(screenX, screenY))
        {
            throw new Win32Exception(Marshal.GetLastWin32Error());
        }
    }

    private static void MoveRelative(int dx, int dy)
    {
        var bounds = ScreenStreamer.FindVirtualDisplayBoundsNow()
            ?? throw new InvalidOperationException("Không tìm thấy màn hình ảo để điều khiển.");
        if (!GetCursorPos(out var point))
        {
            throw new Win32Exception(Marshal.GetLastWin32Error());
        }

        var currentX = Math.Clamp(point.X, bounds.Left, bounds.Right - 1);
        var currentY = Math.Clamp(point.Y, bounds.Top, bounds.Bottom - 1);
        var screenX = Math.Clamp(
            currentX + (int)Math.Round(dx * 0.03),
            bounds.Left,
            bounds.Right - 1);
        var screenY = Math.Clamp(
            currentY + (int)Math.Round(dy * 0.03),
            bounds.Top,
            bounds.Bottom - 1);
        if (!SetCursorPos(screenX, screenY))
        {
            throw new Win32Exception(Marshal.GetLastWin32Error());
        }
    }

    private static void MoveTouchpad(int dx, int dy)
    {
        var bounds = ScreenStreamer.FindVirtualDisplayBoundsNow()
            ?? throw new InvalidOperationException("Không tìm thấy màn hình ảo để điều khiển.");
        if (!GetCursorPos(out var point))
        {
            throw new Win32Exception(Marshal.GetLastWin32Error());
        }

        var currentX = Math.Clamp(point.X, bounds.Left, bounds.Right - 1);
        var currentY = Math.Clamp(point.Y, bounds.Top, bounds.Bottom - 1);
        if (!SetCursorPos(
                Math.Clamp(currentX + dx, bounds.Left, bounds.Right - 1),
                Math.Clamp(currentY + dy, bounds.Top, bounds.Bottom - 1)))
        {
            throw new Win32Exception(Marshal.GetLastWin32Error());
        }
    }

    private static void SetButton(IPAddress client, string button, string state)
    {
        if (button is not ("LEFT" or "RIGHT") ||
            state is not ("DOWN" or "UP"))
        {
            return;
        }

        var pressed = state == "DOWN";
        var buttons = GetClientSet(PressedButtons, client);
        var changed = pressed ? buttons.Add(button) : buttons.Remove(button);
        if (changed)
        {
            SendMouseInput(GetButtonFlags(button, pressed));
        }
        RemoveEmptyClientSet(PressedButtons, client, buttons);
    }

    private static void SetKey(IPAddress client, byte keyCode, string state)
    {
        if (state is not ("DOWN" or "UP"))
        {
            return;
        }

        var pressed = state == "DOWN";
        var keys = GetClientSet(PressedKeys, client);
        var changed = pressed ? keys.Add(keyCode) : keys.Remove(keyCode);
        if (changed)
        {
            SendKeyboardInput(keyCode, 0, pressed ? 0 : KeyUp);
        }
        RemoveEmptyClientSet(PressedKeys, client, keys);
    }

    private static void SendText(string encodedText)
    {
        if (encodedText.Length > 1400)
        {
            return;
        }

        byte[] bytes;
        try
        {
            bytes = Convert.FromBase64String(encodedText);
        }
        catch (FormatException)
        {
            return;
        }

        if (bytes.Length > 512)
        {
            return;
        }

        string text;
        try
        {
            text = StrictUtf8.GetString(bytes);
        }
        catch (DecoderFallbackException)
        {
            return;
        }

        foreach (var character in text)
        {
            SendKeyboardInput(0, character, KeyUnicode);
            SendKeyboardInput(0, character, KeyUnicode | KeyUp);
        }
    }

    private static HashSet<T> GetClientSet<T>(
        Dictionary<IPAddress, HashSet<T>> sets,
        IPAddress client)
    {
        if (!sets.TryGetValue(client, out var values))
        {
            values = new HashSet<T>();
            sets.Add(client, values);
        }
        return values;
    }

    private static void RemoveEmptyClientSet<T>(
        Dictionary<IPAddress, HashSet<T>> sets,
        IPAddress client,
        HashSet<T> values)
    {
        if (values.Count == 0)
        {
            sets.Remove(client);
        }
    }

    private static uint GetButtonFlags(string button, bool pressed)
    {
        return (button, pressed) switch
        {
            ("LEFT", true) => MouseLeftDown,
            ("LEFT", false) => MouseLeftUp,
            ("RIGHT", true) => MouseRightDown,
            _ => MouseRightUp
        };
    }

    private static void SendMouseInput(uint flags)
    {
        SubmitInput(new INPUT
        {
            Type = InputMouse,
            Data = new INPUTUNION
            {
                Mouse = new MOUSEINPUT { Flags = flags }
            }
        });
    }

    private static void SendKeyboardInput(ushort virtualKey, ushort scanCode, uint flags)
    {
        SubmitInput(new INPUT
        {
            Type = InputKeyboard,
            Data = new INPUTUNION
            {
                Keyboard = new KEYBDINPUT
                {
                    VirtualKey = virtualKey,
                    ScanCode = scanCode,
                    Flags = flags
                }
            }
        });
    }

    private static void SubmitInput(INPUT input)
    {
        if (SendInput(1, [input], Marshal.SizeOf<INPUT>()) != 1)
        {
            throw new Win32Exception(Marshal.GetLastWin32Error());
        }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct POINT
    {
        public int X;
        public int Y;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT
    {
        public uint Type;
        public INPUTUNION Data;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct INPUTUNION
    {
        [FieldOffset(0)]
        public MOUSEINPUT Mouse;

        [FieldOffset(0)]
        public KEYBDINPUT Keyboard;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MOUSEINPUT
    {
        public int Dx;
        public int Dy;
        public uint MouseData;
        public uint Flags;
        public uint Time;
        public UIntPtr ExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT
    {
        public ushort VirtualKey;
        public ushort ScanCode;
        public uint Flags;
        public uint Time;
        public UIntPtr ExtraInfo;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint inputCount, INPUT[] inputs, int inputSize);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetCursorPos(int x, int y);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool GetCursorPos(out POINT point);

}
