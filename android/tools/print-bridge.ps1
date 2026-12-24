<#
.SYNOPSIS
    Lets the "bridge" build in the Android emulator print on the receipt printer
    plugged into this computer.

.DESCRIPTION
    Emulator testing only; the tablet prints over its own USB port and never needs
    this. The script listens on 127.0.0.1 (the emulator reaches it as 10.0.2.2) and
    relays raw bytes between the app and the printer, so the app runs the same
    printing code it runs on the tablet. It keeps no queue and never resends.

    Real printing needs the WinUSB driver on the printer (see README.md). Without
    it, use -DryRun.

.PARAMETER DryRun
    Save each job under tools\bridge-out instead of printing it. Saved jobs contain
    whatever was on the ticket, including customer names.

.PARAMETER Check
    Report whether the printer can be opened, then exit. Prints nothing.

.EXAMPLE
    .\tools\print-bridge.ps1 -DryRun
#>
[CmdletBinding()]
param(
    [switch]$DryRun,
    [switch]$Check,
    [int]$Port = 9100
)

$ErrorActionPreference = 'Stop'

# Epson TM-T88V in USB "vendor class" mode.
$vendorProduct = 'VID_04B8&PID_0202'

Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.IO;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

public sealed class UsbPrinter : IDisposable
{
    [StructLayout(LayoutKind.Sequential)]
    private struct PipeInformation
    {
        public int PipeType;
        public byte PipeId;
        public ushort MaximumPacketSize;
        public byte Interval;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct InterfaceDescriptor
    {
        public byte Length, DescriptorType, InterfaceNumber, AlternateSetting, NumEndpoints;
        public byte InterfaceClass, InterfaceSubClass, InterfaceProtocol, Interface;
    }

    [DllImport("cfgmgr32.dll", CharSet = CharSet.Unicode)]
    private static extern int CM_Get_Device_Interface_List_SizeW(out uint length, ref Guid guid, string instanceId, uint flags);

    [DllImport("cfgmgr32.dll", CharSet = CharSet.Unicode)]
    private static extern int CM_Get_Device_Interface_ListW(ref Guid guid, string instanceId, [Out] char[] buffer, uint length, uint flags);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern SafeFileHandle CreateFileW(string name, uint access, uint share, IntPtr security, uint disposition, uint flags, IntPtr template);

    [DllImport("winusb.dll", SetLastError = true)]
    private static extern bool WinUsb_Initialize(SafeFileHandle device, out IntPtr handle);

    [DllImport("winusb.dll")]
    private static extern bool WinUsb_Free(IntPtr handle);

    [DllImport("winusb.dll", SetLastError = true)]
    private static extern bool WinUsb_QueryInterfaceSettings(IntPtr handle, byte alternate, out InterfaceDescriptor descriptor);

    [DllImport("winusb.dll", SetLastError = true)]
    private static extern bool WinUsb_QueryPipe(IntPtr handle, byte alternate, byte index, out PipeInformation information);

    [DllImport("winusb.dll", SetLastError = true)]
    private static extern bool WinUsb_SetPipePolicy(IntPtr handle, byte pipe, uint policy, uint length, ref uint value);

    [DllImport("winusb.dll", SetLastError = true)]
    private static extern bool WinUsb_WritePipe(IntPtr handle, byte pipe, byte[] buffer, uint length, out uint transferred, IntPtr overlapped);

    [DllImport("winusb.dll", SetLastError = true)]
    private static extern bool WinUsb_ReadPipe(IntPtr handle, byte pipe, byte[] buffer, uint length, out uint transferred, IntPtr overlapped);

    private const uint TransferTimeout = 3;
    private const int BulkPipe = 2;
    private const int SemaphoreTimeout = 121;

    private SafeFileHandle device;
    private IntPtr usb;
    private byte output;
    private byte input;

    public bool CanRead { get { return input != 0; } }

    public static UsbPrinter Open(string instanceId, Guid interfaceGuid)
    {
        uint length;
        if (CM_Get_Device_Interface_List_SizeW(out length, ref interfaceGuid, instanceId, 0) != 0 || length <= 1)
            throw new IOException("Windows has no open path to the printer. Unplug it and plug it back in.");
        char[] list = new char[length];
        if (CM_Get_Device_Interface_ListW(ref interfaceGuid, instanceId, list, length, 0) != 0)
            throw new IOException("Windows could not list the printer's interface.");
        string path = new string(list).Split('\0')[0];

        UsbPrinter printer = new UsbPrinter();
        try
        {
            // WinUSB requires an overlapped handle even for blocking transfers.
            printer.device = CreateFileW(path, 0xC0000000, 3, IntPtr.Zero, 3, 0x40000080, IntPtr.Zero);
            if (printer.device.IsInvalid)
                throw new IOException("Could not open the printer (error " + Marshal.GetLastWin32Error() + "). Another program may be using it.");
            if (!WinUsb_Initialize(printer.device, out printer.usb))
                throw new IOException("WinUSB could not start on the printer (error " + Marshal.GetLastWin32Error() + ").");
            InterfaceDescriptor descriptor;
            if (!WinUsb_QueryInterfaceSettings(printer.usb, 0, out descriptor))
                throw new IOException("Could not read the printer's USB interface.");
            for (byte i = 0; i < descriptor.NumEndpoints; i++)
            {
                PipeInformation pipe;
                if (!WinUsb_QueryPipe(printer.usb, 0, i, out pipe) || pipe.PipeType != BulkPipe) continue;
                if ((pipe.PipeId & 0x80) != 0) printer.input = pipe.PipeId;
                else printer.output = pipe.PipeId;
            }
            if (printer.output == 0) throw new IOException("The USB device has no bulk output, so it is not the printer interface.");
            return printer;
        }
        catch
        {
            printer.Dispose();
            throw;
        }
    }

    private void SetTimeout(byte pipe, int milliseconds)
    {
        uint value = (uint)Math.Max(1, milliseconds);
        WinUsb_SetPipePolicy(usb, pipe, TransferTimeout, 4, ref value);
    }

    public int Write(byte[] data, int timeout)
    {
        SetTimeout(output, timeout);
        uint sent;
        return WinUsb_WritePipe(usb, output, data, (uint)data.Length, out sent, IntPtr.Zero) ? (int)sent : -1;
    }

    public int Read(byte[] data, int timeout)
    {
        if (input == 0) return -1;
        SetTimeout(input, timeout);
        uint received;
        if (WinUsb_ReadPipe(usb, input, data, (uint)data.Length, out received, IntPtr.Zero)) return (int)received;
        return Marshal.GetLastWin32Error() == SemaphoreTimeout ? 0 : -1;
    }

    public void Dispose()
    {
        if (usb != IntPtr.Zero) { WinUsb_Free(usb); usb = IntPtr.Zero; }
        if (device != null) { device.Dispose(); device = null; }
    }
}

/// One connection is one printer operation. See BridgePrinter.kt for the protocol.
public static class BridgeConnection
{
    private const int MaxTransfer = 1 << 20;

    public static string Serve(TcpClient client, bool dryRun, string instanceId, Guid interfaceGuid, string dryRunFolder)
    {
        client.ReceiveTimeout = 30000;
        client.SendTimeout = 30000;
        client.NoDelay = true;
        NetworkStream stream = client.GetStream();
        if (ReadLine(stream) != "MOPB/1 OPEN") return "Ignored a connection that was not the app.";

        UsbPrinter printer = null;
        MemoryStream saved = new MemoryStream();
        long total = 0;
        bool failed = false;
        try
        {
            if (dryRun)
            {
                Reply(stream, "OK dryrun writeonly");
            }
            else
            {
                try { printer = UsbPrinter.Open(instanceId, interfaceGuid); }
                catch (IOException e)
                {
                    Reply(stream, "ERR " + e.Message);
                    return e.Message;
                }
                Reply(stream, "OK usb " + (printer.CanRead ? "duplex" : "writeonly"));
            }

            string line;
            while ((line = ReadLine(stream)) != null)
            {
                string[] parts = line.Split(' ');
                int size, timeout;
                if (parts.Length != 3 || !int.TryParse(parts[1], out size) || !int.TryParse(parts[2], out timeout)
                    || size < 0 || size > MaxTransfer) break;
                if (parts[0] == "W")
                {
                    byte[] data = ReadExactly(stream, size);
                    int written;
                    if (dryRun) { saved.Write(data, 0, data.Length); written = data.Length; }
                    else written = printer.Write(data, timeout);
                    if (written < 0) failed = true; else total += written;
                    Reply(stream, written.ToString());
                }
                else if (parts[0] == "R")
                {
                    byte[] data = new byte[Math.Min(size, 4096)];
                    int count = dryRun ? -1 : printer.Read(data, timeout);
                    Reply(stream, count.ToString());
                    if (count > 0) stream.Write(data, 0, count);
                }
                else break;
            }
        }
        catch (IOException)
        {
            // The app went away mid-operation. It reports that outcome itself.
            failed = true;
        }
        finally
        {
            if (printer != null) printer.Dispose();
            if (saved.Length > 0)
            {
                Directory.CreateDirectory(dryRunFolder);
                string file = Path.Combine(dryRunFolder, DateTime.Now.ToString("yyyyMMdd-HHmmss-fff") + ".escpos");
                File.WriteAllBytes(file, saved.ToArray());
            }
        }
        // Status checks are a few bytes; only report real jobs. Never log ticket contents.
        if (failed) return "A transfer failed after " + total + " bytes. Check the paper.";
        if (total > 64) return (dryRun ? "Saved a job of " : "Sent a job of ") + total + " bytes.";
        return null;
    }

    private static void Reply(Stream stream, string line)
    {
        byte[] bytes = Encoding.ASCII.GetBytes(line + "\n");
        stream.Write(bytes, 0, bytes.Length);
    }

    private static string ReadLine(Stream stream)
    {
        StringBuilder line = new StringBuilder();
        while (line.Length <= 100)
        {
            int next = stream.ReadByte();
            if (next < 0) return null;
            if (next == '\n') return line.ToString().TrimEnd('\r');
            line.Append((char)next);
        }
        return null;
    }

    private static byte[] ReadExactly(Stream stream, int size)
    {
        byte[] data = new byte[size];
        int done = 0;
        while (done < size)
        {
            int step = stream.Read(data, done, size - done);
            if (step <= 0) throw new IOException("closed");
            done += step;
        }
        return data;
    }
}
'@

function Find-Printer {
    $device = Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue |
        Where-Object { $_.InstanceId -like "USB\$vendorProduct\*" } |
        Select-Object -First 1
    if (-not $device) {
        throw "No TM-T88V (USB $vendorProduct) is connected. Check the cable and that the printer is on."
    }
    $service = (Get-PnpDeviceProperty -InstanceId $device.InstanceId -KeyName DEVPKEY_Device_Service).Data
    if ($service -ne 'WinUSB') {
        $current = if ($service) { "the '$service' driver" } else { 'no driver' }
        throw "The printer is connected but has $current. This bridge needs the WinUSB driver (see README.md), or run with -DryRun."
    }
    $parameters = "HKLM:\SYSTEM\CurrentControlSet\Enum\$($device.InstanceId)\Device Parameters"
    $values = Get-ItemProperty -LiteralPath $parameters
    $guid = @($values.DeviceInterfaceGUIDs) + @($values.DeviceInterfaceGUID) | Where-Object { $_ } | Select-Object -First 1
    if (-not $guid) {
        throw 'WinUSB is installed without an interface ID, so programs cannot open it. Reinstall it with Zadig (see README.md).'
    }
    [pscustomobject]@{ InstanceId = $device.InstanceId; Guid = [guid]$guid }
}

if ($Check) {
    try {
        $found = Find-Printer
        $printer = [UsbPrinter]::Open($found.InstanceId, $found.Guid)
        try {
            $reply = New-Object byte[] 64
            # DLE EOT 1: real-time printer status. Prints nothing.
            $null = $printer.Write([byte[]](0x10, 0x04, 0x01), 2000)
            $count = $printer.Read($reply, 1000)
            if ($count -gt 0) {
                Write-Host ('Printer opened and answered (status byte 0x{0:X2}).' -f $reply[0])
            } else {
                Write-Host 'Printer opened, but it did not answer a status query.'
            }
        } finally {
            $printer.Dispose()
        }
        exit 0
    } catch {
        Write-Host $_.Exception.Message
        exit 1
    }
}

$instanceId = ''
$interfaceGuid = [guid]::Empty
if (-not $DryRun) {
    try {
        $found = Find-Printer
    } catch {
        Write-Host $_.Exception.Message
        exit 1
    }
    $instanceId = $found.InstanceId
    $interfaceGuid = $found.Guid
}

$dryRunFolder = Join-Path $PSScriptRoot 'bridge-out'
$listener = New-Object System.Net.Sockets.TcpListener ([System.Net.IPAddress]::Loopback), $Port
$listener.Start()
if ($DryRun) {
    Write-Host "Dry run: jobs are saved in $dryRunFolder and nothing is printed."
}
Write-Host "Print bridge listening on 127.0.0.1:$Port (the emulator's 10.0.2.2). Press Ctrl+C to stop."

try {
    while ($true) {
        # Polling keeps Ctrl+C responsive.
        if (-not $listener.Pending()) {
            Start-Sleep -Milliseconds 50
            continue
        }
        $client = $listener.AcceptTcpClient()
        try {
            $note = [BridgeConnection]::Serve($client, [bool]$DryRun, $instanceId, $interfaceGuid, $dryRunFolder)
            if ($note) { Write-Host "$(Get-Date -Format 'HH:mm:ss')  $note" }
        } catch {
            Write-Host "$(Get-Date -Format 'HH:mm:ss')  Connection error: $($_.Exception.Message)"
        } finally {
            $client.Close()
        }
    }
} finally {
    $listener.Stop()
}
