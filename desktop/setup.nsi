; Installs Ciderpane for the person running it, without administrator rights, and lists it in Windows' installed apps.
; gradlew :desktop:installer runs this.
Unicode true
ManifestDPIAware true
!include MUI2.nsh
!include FileFunc.nsh
!define KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\${NAME}"

Name "${NAME}"
OutFile "${OUT}"
InstallDir "$LOCALAPPDATA\Programs\${NAME}"
RequestExecutionLevel user
SetCompressor /SOLID lzma
BrandingText " "
VIProductVersion "${VERSION}.0"
VIAddVersionKey ProductName "Ciderpane"
VIAddVersionKey FileDescription "Ciderpane Setup"
VIAddVersionKey FileVersion "${VERSION}"
VIAddVersionKey ProductVersion "${VERSION}"
VIAddVersionKey LegalCopyright "Apache License 2.0"
!ifdef SIGNER
	!uninstfinalize '"${SIGNER}" "%1"' = 0
!endif

!define MUI_ICON "icons\ciderpane.ico"
!define MUI_UNICON "icons\ciderpane.ico"
!define MUI_WELCOMEFINISHPAGE_BITMAP "icons\setup.bmp"
!define MUI_WELCOMEFINISHPAGE_BITMAP_STRETCH AspectFitHeight
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_TITLE "Ciderpane is installed"
!define MUI_FINISHPAGE_TEXT "You can find it in the Start menu."
!define MUI_FINISHPAGE_RUN "$INSTDIR\Ciderpane.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Open Ciderpane"
!define MUI_FINISHPAGE_SHOWREADME
!define MUI_FINISHPAGE_SHOWREADME_NOTCHECKED
!define MUI_FINISHPAGE_SHOWREADME_TEXT "Add it to the desktop"
!define MUI_FINISHPAGE_SHOWREADME_FUNCTION AddToDesktop
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_COMPONENTS
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE English

Function AddToDesktop
	CreateShortcut "$DESKTOP\${NAME}.lnk" "$INSTDIR\Ciderpane.exe"
FunctionEnd

; A running program can't be written to. Asks this one's window to close, which gives the Mac its own screen back, and ends it if it hasn't after eight seconds.
; Only the window: Java's launcher waits in a second process of the same name, and shows an error when that is asked to close.
!macro CLOSE un
; Ciderpane goes on without its window while it shares this PC, and quits when this is set.
Function ${un}AskToQuit
	System::Call 'kernel32::OpenEventW(i 2, i 0, w "Local\CiderpaneQuit") p .r2'
	${If} $2 P<> 0
		System::Call 'kernel32::SetEvent(p r2)'
		System::Call 'kernel32::CloseHandle(p r2)'
	${Else}
		Call ${un}CloseWindow
	${EndIf}
FunctionEnd

Function ${un}CloseWindow
	StrCpy $2 0
	${Do}
		System::Call 'user32::FindWindowExW(p 0, p r2, w "SunAwtFrame", p 0) p .r2'
		${If} $2 P= 0
			Return
		${EndIf}
		System::Call 'user32::GetWindowThreadProcessId(p r2, *i .r3)'
		System::Call 'kernel32::OpenProcess(i 0x1000, i 0, i r3) p .r4'
		${If} $4 P<> 0
			StrCpy $5 ""
			System::Call 'kernel32::QueryFullProcessImageNameW(p r4, i 0, w .r5, *i ${NSIS_MAX_STRLEN})'
			System::Call 'kernel32::CloseHandle(p r4)'
			${If} $5 == "$INSTDIR\Ciderpane.exe"
				System::Call 'user32::PostMessageW(p r2, i 0x10, p 0, p 0)'
			${EndIf}
		${EndIf}
	${Loop}
FunctionEnd

Function ${un}CloseCiderpane
	StrCpy $1 0
	${Do}
		${IfNot} ${FileExists} "$INSTDIR\Ciderpane.exe"
			Return
		${EndIf}
		ClearErrors
		FileOpen $0 "$INSTDIR\Ciderpane.exe" a
		${IfNot} ${Errors}
			FileClose $0
			Return
		${EndIf}
		${If} $1 = 0
			Call ${un}AskToQuit
		${ElseIf} $1 = 32
			nsExec::Exec 'taskkill /F /IM Ciderpane.exe'
			Pop $0
		${EndIf}
		Sleep 250
		IntOp $1 $1 + 1
	${LoopUntil} $1 > 48
	MessageBox MB_OK|MB_ICONEXCLAMATION "Ciderpane is open and couldn't be closed. Close it, then run this again." /SD IDOK
	SetErrorLevel 2
	Quit
FunctionEnd
!macroend
!insertmacro CLOSE ""
!insertmacro CLOSE "un."

; Only the two folders this installer makes, so nothing else in the place it was put is ever deleted.
!macro REMOVE
	RMDir /r "$INSTDIR\app"
	RMDir /r "$INSTDIR\runtime"
	Delete "$INSTDIR\Ciderpane.exe"
!macroend

Section
	Call CloseCiderpane
	; File names carry versions, so an older version's would stay behind.
	!insertmacro REMOVE
	SetOutPath "$INSTDIR"
	File /r "${APP}\*.*"
	WriteUninstaller "$INSTDIR\Uninstall.exe"
	CreateShortcut "$SMPROGRAMS\${NAME}.lnk" "$INSTDIR\Ciderpane.exe"
	WriteRegStr HKCU "${KEY}" DisplayName "${NAME}"
	WriteRegStr HKCU "${KEY}" DisplayVersion "${VERSION}"
	WriteRegStr HKCU "${KEY}" DisplayIcon "$INSTDIR\Ciderpane.exe"
	WriteRegStr HKCU "${KEY}" Publisher "Ciderpane"
	WriteRegStr HKCU "${KEY}" URLInfoAbout "https://github.com/xattribution/ciderpane"
	WriteRegStr HKCU "${KEY}" InstallLocation "$INSTDIR"
	WriteRegStr HKCU "${KEY}" UninstallString '"$INSTDIR\Uninstall.exe"'
	WriteRegStr HKCU "${KEY}" QuietUninstallString '"$INSTDIR\Uninstall.exe" /S'
	WriteRegDWORD HKCU "${KEY}" NoModify 1
	WriteRegDWORD HKCU "${KEY}" NoRepair 1
	${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
	WriteRegDWORD HKCU "${KEY}" EstimatedSize $0
SectionEnd

Section "un.${NAME}"
	SectionIn RO
	Call un.CloseCiderpane
	SetOutPath "$TEMP"
	!insertmacro REMOVE
	Delete "$INSTDIR\Uninstall.exe"
	RMDir "$INSTDIR"
	Delete "$SMPROGRAMS\${NAME}.lnk"
	Delete "$DESKTOP\${NAME}.lnk"
	DeleteRegKey HKCU "${KEY}"
	DeleteRegValue HKCU "Software\Microsoft\Windows\CurrentVersion\Run" "${NAME}"
SectionEnd

; Off unless asked for, also when nothing is shown.
Section /o "un.Saved Macs and passwords"
	RMDir /r "$APPDATA\${NAME}"
SectionEnd
