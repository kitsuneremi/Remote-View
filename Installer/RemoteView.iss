#define SourceDir "Staging"
#define OutputDir "..\dist\Installer"

[Setup]
AppName=RemoteView
AppVersion=1.3.0
AppPublisher=RemoteView
DefaultDirName={autopf}\RemoteView
DefaultGroupName=RemoteView
UninstallDisplayIcon={app}\RemoteView.Host.exe
OutputDir={#OutputDir}
OutputBaseFilename=RemoteView-Setup
Compression=lzma2/ultra64
SolidCompression=yes
PrivilegesRequired=admin
DisableProgramGroupPage=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible

[Files]
Source: "{#SourceDir}\Host\RemoteView.Host.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#SourceDir}\Install-Driver.ps1"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#SourceDir}\Uninstall-Driver.ps1"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#SourceDir}\Restart-Driver.ps1"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#SourceDir}\Enable-Driver.ps1"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#SourceDir}\Disable-Driver.ps1"; DestDir: "{app}"; Flags: ignoreversion

[Dirs]
Name: "{commonappdata}\RemoteView"; Permissions: users-modify

[Icons]
Name: "{autoprograms}\RemoteView"; Filename: "{app}\RemoteView.Host.exe"
Name: "{autodesktop}\RemoteView"; Filename: "{app}\RemoteView.Host.exe"; Tasks: desktopicon

[Tasks]
Name: "desktopicon"; Description: "Tạo shortcut trên Desktop"; Flags: unchecked

[Run]
Filename: "netsh.exe"; Parameters: "advfirewall firewall add rule name=""RemoteView Stream"" dir=in action=allow protocol=TCP localport=5003 remoteip=localsubnet,100.64.0.0/10 profile=any"; Flags: runhidden waituntilterminated
Filename: "netsh.exe"; Parameters: "advfirewall firewall add rule name=""RemoteView Audio"" dir=in action=allow protocol=TCP localport=5004 remoteip=localsubnet,100.64.0.0/10 profile=any"; Flags: runhidden waituntilterminated
Filename: "netsh.exe"; Parameters: "advfirewall firewall add rule name=""RemoteView Control"" dir=in action=allow protocol=UDP localport=5002 remoteip=localsubnet,100.64.0.0/10 profile=any"; Flags: runhidden waituntilterminated
Filename: "{app}\RemoteView.Host.exe"; Description: "Chạy RemoteView"; Flags: nowait

[UninstallRun]
Filename: "powershell.exe"; Parameters: "-NoProfile -ExecutionPolicy Bypass -File ""{app}\Uninstall-Driver.ps1"""; Flags: runhidden waituntilterminated; RunOnceId: "UninstallRemoteViewDriver"

[Code]
procedure RemoveFirewallRule(const RuleName: String);
var
  ResultCode: Integer;
begin
  if not Exec(
    ExpandConstant('{sys}\netsh.exe'),
    'advfirewall firewall delete rule name="' + RuleName + '"',
    '',
    SW_HIDE,
    ewWaitUntilTerminated,
    ResultCode) then
    RaiseException('Unable to run netsh.exe to update RemoteView firewall rules.');
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if CurStep = ssPostInstall then
  begin
    RemoveFirewallRule('RemoteView Stream');
    RemoveFirewallRule('RemoteView Audio');
    RemoveFirewallRule('RemoteView Control');
  end;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
begin
  if CurUninstallStep = usUninstall then
  begin
    RemoveFirewallRule('RemoteView Stream');
    RemoveFirewallRule('RemoteView Audio');
    RemoveFirewallRule('RemoteView Control');
  end;
end;

