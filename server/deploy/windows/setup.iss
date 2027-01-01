; The installer of Order Pad Station for Windows. build.ps1 compiles it.
;
; The program itself registers the service, secures its folder and opens the firewall:
; see cmd/orderpad-station/service_windows.go. This asks the questions and copies files.
;
; Without questions, for a first install:
;   OrderPadStation-Setup-X.Y.Z.exe /VERYSILENT /SUPPRESSMSGBOXES /PRINTER=192.168.1.50 /NAME=Kitchen
; An update needs neither, and keeps the settings. Its exit code is 20 if the files are
; in place but the station didn't start; the Setup log (/LOG=FILE) says why.

#ifndef Version
  #error Compile this with build.ps1, which names the version
#endif

#define Product "Order Pad Station"
#define Program "orderpad-station.exe"

[Setup]
; Never change this: it is how an update finds what is installed.
AppId={{7C1E6B52-3F0B-4B0E-9A55-5D0C6A7E21F4}
AppName={#Product}
AppVersion={#Version}
AppPublisher=Supernet Tech
AppPublisherURL=https://github.com/castab/madres-order-pad-android
VersionInfoVersion={#NumericVersion}
DefaultDirName={autopf}\{#Product}
DisableDirPage=yes
DisableProgramGroupPage=yes
PrivilegesRequired=admin
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
; The first Windows 10 whose sockets the station's commands can use.
MinVersion=10.0.17763
RestartApplications=no
SetupLogging=yes
WizardStyle=modern
UninstallDisplayName={#Product}
OutputBaseFilename=OrderPadStation-Setup-{#Version}

[Files]
Source: "{#Binary}"; DestDir: "{app}"; DestName: "{#Program}"; Flags: ignoreversion
Source: "{#License}"; DestDir: "{app}"; DestName: "LICENSE.txt"; Flags: ignoreversion

[Icons]
Name: "{autoprograms}\{#Product}"; Filename: "{app}\{#Program}"; Parameters: "menu"; Comment: "Let a device join, change the printer, or back up"

[Run]
; As administrator already, so Windows doesn't ask a second time.
Filename: "{app}\{#Program}"; Parameters: "menu"; Description: "Open {#Product} now, to let the first device join"; Flags: postinstall nowait skipifsilent runascurrentuser; Check: StationStarted

[Code]
var
  SettingsPage: TWizardPage;
  PrinterChoice, PracticeChoice: TNewRadioButton;
  PrinterEdit, NameEdit: TNewEdit;
  Started: Boolean;

function StationStarted: Boolean;
begin
  Result := Started;
end;

function HasSettings: Boolean;
begin
  Result := FileExists(ExpandConstant('{commonappdata}\{#Product}\station.conf'));
end;

{ Runs the station's program and returns whether it succeeded, and what it said. }
function Station(const Path, Parameters: String; var Said: String): Boolean;
var
  Output: TExecOutput;
  Code, I: Integer;
begin
  Said := '';
  Result := ExecAndCaptureOutput(Path, Parameters, '', SW_HIDE, ewWaitUntilTerminated, Code, Output);
  if not Result then
    Said := SysErrorMessage(Code)
  else
  begin
    for I := 0 to GetArrayLength(Output.StdOut) - 1 do
      Said := Said + Output.StdOut[I] + #13#10;
    for I := 0 to GetArrayLength(Output.StdErr) - 1 do
      Said := Said + Output.StdErr[I] + #13#10;
    Result := Code = 0;
  end;
  Said := Trim(Said);
  Log('orderpad-station ' + Parameters + ': ' + Said);
end;

procedure ChoiceChanged(Sender: TObject);
begin
  PrinterEdit.Enabled := PrinterChoice.Checked;
end;

function NewLabel(const Caption: String; Top: Integer): TNewStaticText;
begin
  Result := TNewStaticText.Create(SettingsPage);
  Result.Parent := SettingsPage.Surface;
  Result.AutoSize := False;
  Result.WordWrap := True;
  Result.Width := SettingsPage.SurfaceWidth;
  Result.Top := Top;
  Result.Caption := Caption;
  Result.AdjustHeight;
end;

function NewChoice(const Caption: String; Top: Integer): TNewRadioButton;
begin
  Result := TNewRadioButton.Create(SettingsPage);
  Result.Parent := SettingsPage.Surface;
  Result.Width := SettingsPage.SurfaceWidth;
  Result.Height := ScaleY(20);
  Result.Top := Top;
  Result.Caption := Caption;
  Result.OnClick := @ChoiceChanged;
end;

function NewEdit(const Text: String; Left, Top: Integer): TNewEdit;
begin
  Result := TNewEdit.Create(SettingsPage);
  Result.Parent := SettingsPage.Surface;
  Result.Left := Left;
  Result.Top := Top;
  Result.Width := ScaleX(260);
  Result.Text := Text;
end;

procedure InitializeWizard;
var
  Printer: String;
  Title: TNewStaticText;
begin
  SettingsPage := CreateCustomPage(wpWelcome, 'Printer and name', 'You can change both later, from the Start menu.');
  Printer := ExpandConstant('{param:PRINTER|}');

  PrinterChoice := NewChoice('Print on an Epson TM-T88V on the network, at this &address:', 0);
  PrinterEdit := NewEdit(Printer, ScaleX(18), ScaleY(24));
  Title := NewLabel('Such as 192.168.1.50. The printer''s own status sheet shows it. A printer on a USB cable works only with an Android device.', ScaleY(52));
  Title.Left := ScaleX(18);
  Title.Width := SettingsPage.SurfaceWidth - ScaleX(18);
  Title.AdjustHeight;
  PracticeChoice := NewChoice('&Practice: print nothing', ScaleY(92));
  PrinterChoice.Checked := CompareText(Printer, 'sim') <> 0;
  PracticeChoice.Checked := not PrinterChoice.Checked;
  if PracticeChoice.Checked then
    PrinterEdit.Text := '';
  ChoiceChanged(nil);

  NewLabel('The station''s &name, which devices on the same network show when they join:', ScaleY(132));
  NameEdit := NewEdit(ExpandConstant('{param:NAME|Order Pad Station}'), 0, ScaleY(152));
  NameEdit.MaxLength := 30;
end;

{ Settings from before are kept, unless the command line names a printer. }
function KeepsSettings: Boolean;
begin
  Result := HasSettings and (ExpandConstant('{param:PRINTER|}') = '');
end;

function ShouldSkipPage(PageID: Integer): Boolean;
begin
  Result := (PageID = SettingsPage.ID) and KeepsSettings;
end;

function PlainText(const Value: String): Boolean;
begin
  { Either would end the quotes around it on a command line. }
  Result := (Pos('"', Value) = 0) and (Pos('\', Value) = 0);
end;

function ChosenSettings: String;
var
  Printer: String;
begin
  Result := '';
  if KeepsSettings then
    exit;
  Printer := 'sim';
  if PrinterChoice.Checked then
    Printer := Trim(PrinterEdit.Text);
  Result := ' -printer "' + Printer + '" -name "' + Trim(NameEdit.Text) + '"';
end;

function NextButtonClick(CurPageID: Integer): Boolean;
var
  Said: String;
begin
  Result := True;
  if CurPageID <> SettingsPage.ID then
    exit;
  if PrinterChoice.Checked and (Trim(PrinterEdit.Text) = '') then
  begin
    Result := False;
    Said := 'Type the printer''s address, or choose to practice.';
  end
  else if not PlainText(PrinterEdit.Text + NameEdit.Text) then
  begin
    Result := False;
    Said := 'The address and the name can''t have " or \ in them.';
  end
  else
  begin
    ExtractTemporaryFile('{#Program}');
    Result := Station(ExpandConstant('{tmp}\{#Program}'), 'service check' + ChosenSettings, Said);
  end;
  if not Result then
    SuppressibleMsgBox(Said, mbError, MB_OK, IDOK);
end;

{ Before files are replaced. A print that has started may finish first. }
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  Said: String;
begin
  Result := '';
  if FileExists(ExpandConstant('{app}\{#Program}')) then
    if not Station(ExpandConstant('{app}\{#Program}'), 'service stop', Said) then
      Result := 'The station that is running could not be stopped.' + #13#10 + Said;
end;

procedure CurStepChanged(CurStep: TSetupStep);
var
  Said: String;
begin
  if CurStep <> ssPostInstall then
    exit;
  WizardForm.StatusLabel.Caption := 'Starting the station...';
  Started := Station(ExpandConstant('{app}\{#Program}'), 'service install' + ChosenSettings, Said);
  if not Started then
    SuppressibleMsgBox('The files are in place, but the station did not start.' + #13#10#13#10 + Said, mbCriticalError, MB_OK, IDOK);
end;

function GetCustomSetupExitCode: Integer;
begin
  Result := 0;
  if not Started then
    Result := 20;
end;

procedure CurUninstallStepChanged(CurUninstallStep: TUninstallStep);
var
  Said, Purge: String;
begin
  if CurUninstallStep <> usUninstall then
    exit;
  Purge := '';
  { The answer is No when nobody is asked. }
  if HasSettings and (SuppressibleMsgBox('Also delete the orders, the settings and the station''s key? This can''t be undone.' + #13#10#13#10 +
      'Choose No to keep them, for installing the station again later.', mbConfirmation, MB_YESNO or MB_DEFBUTTON2, IDNO) = IDYES) then
    Purge := ' -purge';
  if not Station(ExpandConstant('{app}\{#Program}'), 'service remove' + Purge, Said) then
  begin
    SuppressibleMsgBox('The station could not be removed.' + #13#10#13#10 + Said, mbCriticalError, MB_OK, IDOK);
    Abort;
  end;
end;
