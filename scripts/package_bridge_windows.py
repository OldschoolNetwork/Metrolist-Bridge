"""Package the Windows x64 Compose distribution as a per-user NSIS installer."""

import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess

project = Path(__file__).resolve().parents[1]
base = project / "desktopApp/build"
folder = base / "compose/binaries/main/app/Metrolist"
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--out", type=Path, default=base / "installers")
args = parser.parse_args()
compiler = os.environ.get("MAKENSIS") or shutil.which("makensis.exe")
if not compiler:
    parser.error("Install NSIS and set MAKENSIS to the path of makensis.exe")
if not (folder / "Metrolist.exe").is_file() or not (folder / "runtime/bin/server/jvm.dll").is_file():
    parser.error("Run :desktopApp:createDistributable first")
properties = (project / "gradle.properties").read_text(encoding="utf-8")
version = re.search(r"(?m)^appVersion\s*=\s*([0-9.]+)\s*$", properties)[1]
shared = (project / "shared/build.gradle.kts").read_text(encoding="utf-8")
suffix = re.search(r'inputs.property\("appVersion", "\$appVersion(-bridge\.[0-9]+)"\)', shared)[1]
args.out.mkdir(exist_ok=True, parents=True)
out = args.out.resolve() / f"metrolist-installer-windows-x64-{version}{suffix}.exe"
ico = project / "desktopApp/src/desktopMain/resources/logo.ico"
allfiles = sorted(folder.rglob("*"))
if any(f.is_symlink() for f in allfiles):
    parser.error("Unexpected symlink in bundle")


def rel(f):
    return str(f.relative_to(folder)).replace("$", "$$")


reg = r'Software\Microsoft\Windows\CurrentVersion\Uninstall\MetrolistBridge'
script = rf"""
Unicode true
Name "Metrolist Bridge"
OutFile "{out}"
RequestExecutionLevel user
InstallDir "$LOCALAPPDATA\Programs\Metrolist Bridge"
SetCompressor /SOLID lzma
SetCompressorDictSize 32
!include "MUI2.nsh"
!define MUI_ABORTWARNING
!define MUI_ICON "{ico}"
!define MUI_FINISHPAGE_RUN "$INSTDIR\Metrolist.exe"
!define MUI_FINISHPAGE_RUN_NOTCHECKED
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"
!insertmacro MUI_LANGUAGE "Russian"
Section
 SetShellVarContext current
 SetOutPath "$INSTDIR"
 File /r "{folder}\*.*"
 WriteUninstaller "$INSTDIR\UninstallBridge.exe"
 CreateShortCut "$SMPROGRAMS\Metrolist Bridge.lnk" "$INSTDIR\Metrolist.exe"
 CreateShortCut "$DESKTOP\Metrolist Bridge.lnk" "$INSTDIR\Metrolist.exe"
 WriteRegStr HKCU "{reg}" "DisplayVersion" "{version}{suffix}"
 WriteRegStr HKCU "{reg}" "DisplayName" "Metrolist Bridge"
 WriteRegStr HKCU "{reg}" "DisplayIcon" "$INSTDIR\Metrolist.exe"
 WriteRegStr HKCU "{reg}" "UninstallString" '"$INSTDIR\UninstallBridge.exe"'
SectionEnd
Section "Uninstall"
 SetShellVarContext current
 Delete "$SMPROGRAMS\Metrolist Bridge.lnk"
 Delete "$DESKTOP\Metrolist Bridge.lnk"
 DeleteRegKey HKCU "{reg}"
"""
for f in allfiles:
    if f.is_file():
        script += f' Delete "$INSTDIR\\{rel(f)}"\n'
for f in sorted(allfiles, key=lambda f: len(f.parts), reverse=True):
    if f.is_dir():
        script += f' RMDir "$INSTDIR\\{rel(f)}"\n'
script += ' Delete "$INSTDIR\\UninstallBridge.exe"\n RMDir "$INSTDIR"\nSectionEnd\n'
path = base / 'Metrolist.nsi'
path.write_text(script, encoding='utf-8-sig')
subprocess.run([compiler, '/V2', path], check=True)
print(out, out.stat().st_size)
