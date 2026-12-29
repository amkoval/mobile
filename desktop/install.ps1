<#
.SYNOPSIS
Builds AI Hub Preview from this checkout and installs it for this user, or updates it.
.DESCRIPTION
  powershell -ExecutionPolicy Bypass -File desktop\install.ps1
Needs Node 22 or later, pnpm and JDK 21, and no administrator rights. The pairing and the drafts are not in the
program folder, so an update keeps them. When something fails, the installed version stays as it is.
.PARAMETER To
The program folder.
.PARAMETER Bezier
The program of the Bezier interface, its .dll. Without it the app has only Compose.
.PARAMETER StartMenu
The folder for the entry "AI Hub Preview".
#>
param(
    [string]$To = (Join-Path $env:LOCALAPPDATA 'Programs\AI Hub Preview'),
    [string]$Bezier,
    [string]$StartMenu = [Environment]::GetFolderPath('Programs')
)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot
if ($Bezier) { $Bezier = (Resolve-Path $Bezier).ProviderPath }
$To = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($To).TrimEnd('\')
$interface = @(if ($Bezier) { "-Pbezier=$Bezier" })
$current = Join-Path $To 'current'
# The app cannot be moved after its build, so each version is built into a folder of its own, and "current" leads to it.
$new = Join-Path $To ('app-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))

function Assert-Closed {
    if (Get-Process | Where-Object { $_.Path -and $_.Path.StartsWith("$To\", 'OrdinalIgnoreCase') }) {
        throw 'AI Hub Preview is running. Close it and start this again.'
    }
}

function Invoke-Step([string]$What, [string]$In, [scriptblock]$Do) {
    Write-Host "$What ..."
    Push-Location $In
    try { & $Do } finally { Pop-Location }
    if ($LASTEXITCODE -ne 0) { throw "$What failed." }
}

function Find-Jdk {
    $places = @($env:JAVA_HOME) + @('Microsoft', 'Eclipse Adoptium', 'Java' | ForEach-Object { Get-ChildItem (Join-Path $env:ProgramFiles $_) -Directory -ErrorAction SilentlyContinue } | ForEach-Object FullName)
    foreach ($place in $places | Where-Object { $_ }) {
        $release = Join-Path $place 'release'
        if ((Test-Path (Join-Path $place 'bin\jlink.exe')) -and (Test-Path $release) -and (Select-String -Path $release -Pattern '^JAVA_VERSION="21\.' -Quiet)) { return $place }
    }
    throw 'JDK 21 is missing. Install the Microsoft Build of OpenJDK 21.'
}

# The taskbar puts a window with the same AppUserModelID to this entry (nameForTaskbar in desktop/host). The object that
# makes shortcuts cannot write it, so Windows itself is called: IPropertyStore, with System.AppUserModel.ID.
function Set-AppId([string]$Shortcut, [string]$Id) {
    Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
namespace AiHubPreview {
    [StructLayout(LayoutKind.Sequential, Pack = 4)] public struct Key { public Guid Set; public int Id; }
    [StructLayout(LayoutKind.Sequential)] public struct Value { public ushort Type; ushort a, b, c; public IntPtr Text; IntPtr d; }
    [ComImport, Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    public interface Store {
        void GetCount(out uint count);
        void GetAt(uint index, out Key key);
        void GetValue(ref Key key, out Value value);
        void SetValue(ref Key key, ref Value value);
        void Commit();
    }
    public static class Shortcut {
        [DllImport("shell32.dll", CharSet = CharSet.Unicode, PreserveSig = false)]
        static extern void SHGetPropertyStoreFromParsingName(string path, IntPtr context, int flags, ref Guid type, [MarshalAs(UnmanagedType.Interface)] out Store store);
        public static void SetId(string path, string id) {
            Guid type = typeof(Store).GUID;
            Store store;
            SHGetPropertyStoreFromParsingName(path, IntPtr.Zero, 2, ref type, out store);
            Key key = new Key { Set = new Guid("9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3"), Id = 5 };
            Value value = new Value { Type = 31, Text = Marshal.StringToCoTaskMemUni(id) };
            try { store.SetValue(ref key, ref value); store.Commit(); }
            finally { Marshal.FreeCoTaskMem(value.Text); Marshal.ReleaseComObject(store); }
        }
    }
}
"@
    [AiHubPreview.Shortcut]::SetId($Shortcut, $Id)
}

$javaHome = $env:JAVA_HOME
try {
    if ((Test-Path $To) -and (Get-ChildItem $To -Force) -and -not (Test-Path $current)) { throw "$To has other files in it." }
    Assert-Closed
    if (-not (Get-Command node -ErrorAction SilentlyContinue) -or [int]((node --version) -replace '^v(\d+).*', '$1') -lt 22) { throw 'Node 22 or later is missing.' }
    if (-not (Get-Command pnpm -ErrorAction SilentlyContinue)) { throw 'pnpm is missing.' }
    $env:JAVA_HOME = Find-Jdk

    try {
        Invoke-Step 'Getting the packages' "$root\session-core" { pnpm install --frozen-lockfile }
        Invoke-Step 'Building the app core' "$root\session-core" { pnpm run bundle }
        # Its last step starts the app once with sample data, so a version that does not start is not installed.
        Invoke-Step 'Building the app' "$root\android" { .\gradlew.bat -p ..\desktop --no-daemon --console=plain :app:dist "-Pto=$new" @interface }
        Remove-Item "$new\start-sample.cmd", "$new\core\sample-computer.cjs"
        Assert-Closed

        $before = if (Test-Path $current) { @((Get-Item $current).Target)[0] }
        # Removes the link, not what it leads to.
        if ($before) { [IO.Directory]::Delete($current) }
        try {
            New-Item -ItemType Junction -Path $current -Value $new | Out-Null
        } catch {
            if ($before) { New-Item -ItemType Junction -Path $current -Value $before | Out-Null }
            throw
        }
    } catch {
        Remove-Item $new -Recurse -Force -ErrorAction SilentlyContinue
        throw
    }

    New-Item -ItemType Directory -Path $StartMenu -Force | Out-Null
    $entry = Join-Path $StartMenu 'AI Hub Preview.lnk'
    $link = (New-Object -ComObject WScript.Shell).CreateShortcut($entry)
    $link.IconLocation = "$current\ai-hub-preview.ico"
    $link.TargetPath = "$current\runtime\bin\javaw.exe"
    $link.Arguments = "`"-XX:SharedArchiveFile=$current\app.jsa`" `"@$current\start.args`" ai.hub.desktop.MainKt"
    $link.WorkingDirectory = $To
    $link.Description = 'AI Hub Preview'
    $link.Save()
    # Without it the app works all the same, and only gets a second button in the taskbar.
    try { Set-AppId $entry 'ai.hub.preview' } catch { Write-Warning "The taskbar will not join the app to its Start menu entry: $($_.Exception.Message)" }

    Get-ChildItem $To -Directory -Filter 'app-*' | Where-Object FullName -ne $new | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue
    Write-Host "Done. Start `"AI Hub Preview`" from the Start menu."
} catch {
    Write-Host "Not installed: $($_.Exception.Message)" -ForegroundColor Red
    if (Test-Path $current) { Write-Host 'The version installed before is still there.' }
    exit 1
} finally {
    $env:JAVA_HOME = $javaHome
}
