; AirMirror PC unsigned per-user installer (NSIS 3.x).
; Build with:
;   makensis /DSTAGE_DIR=<directory> /DBRAND_DIR=<branding> /DOUTFILE=<setup.exe> /DVERSION=<version> scripts\AirMirror-PC-installer.nsi
;
; The installer is intentionally unsigned: the project has no Windows code-signing
; certificate yet. It installs the portable ZIP payload (including bundled JRE) under
; %LOCALAPPDATA%\Programs\AirMirror-PC and never requires administrator rights.
;
; T08592：安装器图标与欢迎/内页位图都取自 branding/（scripts\gen-branding.py 生成），
; 保证「安装包图标 + 品牌安装界面」和 App 图标同源，不额外维护一套素材。

Unicode true
SetCompressor /SOLID lzma
RequestExecutionLevel user
ManifestSupportedOS win10

!include "MUI2.nsh"
!include "FileFunc.nsh"

!ifndef STAGE_DIR
  !error "STAGE_DIR is required"
!endif
!ifndef OUTFILE
  !error "OUTFILE is required"
!endif
!ifndef BRAND_DIR
  !define BRAND_DIR "${__FILEDIR}..\branding"
!endif
!ifndef VERSION
  !define VERSION "0.0.0"
!endif

Name "AirMirror PC"
OutFile "${OUTFILE}"
InstallDir "$LOCALAPPDATA\Programs\AirMirror-PC"
InstallDirRegKey HKCU "Software\AirMirror\PC" "InstallDir"
BrandingText "AirMirror PC ${VERSION}（未签名）"
ShowInstDetails show
ShowUninstDetails show

; ── 品牌化安装界面（T08592）────────────────────────────────────────────
Icon "${BRAND_DIR}\logo.ico"
UninstallIcon "${BRAND_DIR}\logo.ico"
!define MUI_ICON "${BRAND_DIR}\logo.ico"
!define MUI_UNICON "${BRAND_DIR}\logo.ico"
!define MUI_HEADERIMAGE
!define MUI_HEADERIMAGE_BITMAP "${BRAND_DIR}\installer-header.bmp"
!define MUI_HEADERIMAGE_UNBITMAP "${BRAND_DIR}\installer-header.bmp"
!define MUI_WELCOMEFINISHPAGE_BITMAP "${BRAND_DIR}\installer-welcome.bmp"
!define MUI_UNWELCOMEFINISHPAGE_BITMAP "${BRAND_DIR}\installer-welcome.bmp"
!define MUI_BGCOLOR "0B1F3A"
!define MUI_TEXTCOLOR "FFFFFF"

!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "安装 AirMirror PC"
!define MUI_WELCOMEPAGE_TEXT "本向导会把 AirMirror PC 安装到当前用户目录，不需要管理员权限。$\r$\n$\r$\n安装包已自带精简 JRE，目标机器无需另装 Java；卸载时保留 %APPDATA%\AirMirror 里的设备配置。$\r$\n$\r$\n本安装包未做代码签名，SmartScreen 提示时请选择「更多信息 → 仍要运行」。"
!define MUI_FINISHPAGE_TITLE "AirMirror PC 已安装"
!define MUI_FINISHPAGE_TEXT "安装位置：$INSTDIR$\r$\n$\r$\n首次启动会进入四步向导（网络 → 防火墙 → 发现设备 → 投屏验证）。若手机与电脑不在同一网段，可在向导里改用手动 IP 或投屏码。"
!define MUI_FINISHPAGE_RUN "$INSTDIR\AirMirror-PC.bat"
!define MUI_FINISHPAGE_RUN_TEXT "启动 AirMirror PC"
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "SimpChinese"

Section "AirMirror PC（必需）" SecMain
  SetOutPath "$INSTDIR"
  SetOverwrite on
  File /r "${STAGE_DIR}\*.*"

  WriteUninstaller "$INSTDIR\Uninstall.exe"

  CreateDirectory "$SMPROGRAMS\AirMirror"
  CreateShortCut "$SMPROGRAMS\AirMirror\AirMirror PC.lnk" "$INSTDIR\AirMirror-PC.bat" "" "$INSTDIR\AirMirror.ico" 0
  CreateShortCut "$SMPROGRAMS\AirMirror\卸载 AirMirror.lnk" "$INSTDIR\Uninstall.exe" "" "$INSTDIR\AirMirror.ico" 0
  CreateShortCut "$DESKTOP\AirMirror PC.lnk" "$INSTDIR\AirMirror-PC.bat" "" "$INSTDIR\AirMirror.ico" 0

  WriteRegStr HKCU "Software\AirMirror\PC" "InstallDir" "$INSTDIR"
  WriteRegStr HKCU "Software\AirMirror\PC" "Version" "${VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC" "DisplayName" "AirMirror PC"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC" "Publisher" "wangnan05563"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC" "DisplayIcon" "$INSTDIR\AirMirror.ico"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC" "NoModify" 1
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC" "NoRepair" 1
SectionEnd

Section "Uninstall"
  Delete "$SMPROGRAMS\AirMirror\AirMirror PC.lnk"
  Delete "$SMPROGRAMS\AirMirror\卸载 AirMirror.lnk"
  Delete "$DESKTOP\AirMirror PC.lnk"
  RMDir "$SMPROGRAMS\AirMirror"

  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AirMirrorPC"
  DeleteRegKey HKCU "Software\AirMirror\PC"

  ; 保留 %APPDATA%\AirMirror 用户配置；需要彻底清理时由用户自行删除。
  RMDir /r "$INSTDIR"
SectionEnd
