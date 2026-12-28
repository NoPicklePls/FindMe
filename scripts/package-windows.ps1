param(
    [string]$Version = '0.1.0',
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'
$oldPath = $env:Path
Push-Location (Split-Path $PSScriptRoot -Parent)
try {
    if (!$SkipBuild) {
        & .\mvnw.cmd verify
        if ($LASTEXITCODE) { throw 'Maven verification failed' }
    }
    $tools = Join-Path $PWD 'target\tools'
    New-Item -ItemType Directory -Force $tools | Out-Null
    $zip = Join-Path $tools 'wix.zip'
    if (!(Test-Path $zip)) {
        Invoke-WebRequest -UseBasicParsing 'https://api.nuget.org/v3-flatcontainer/wix/3.14.1/wix.3.14.1.nupkg' -OutFile "$zip.part"
        Move-Item "$zip.part" $zip
    }
    if ((Get-FileHash $zip).Hash -ne '15D50463C73DCE31FBEA5440AC33AF47E92D54D4188166D207E9E39577B8FE0F') {
        throw 'Unexpected WiX package hash'
    }
    Expand-Archive $zip "$tools\wix" -Force
    $env:Path = "$tools\wix\tools;$oldPath"
    # Only the shaded jar goes into the application. Never package user data.
    $stage = Join-Path $PWD ("target\windows-" + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory "$stage\input" -Force | Out-Null
    Copy-Item target\findme.jar "$stage\input"
    @('win-console=true','win-shortcut=false','win-menu=false') | Set-Content "$stage\cli.properties" -Encoding ascii
    $common = @('--name','FindMe','--app-version',$Version,'--vendor','FindMe')
    $shortcuts = @('--win-menu','--win-menu-group','FindMe','--win-shortcut')
    & jpackage --type exe @common @shortcuts --temp "$stage\build" --win-per-user-install --win-upgrade-uuid 'e4991c8c-076e-49b1-ad34-51e37cc97ac1' --dest $stage --input "$stage\input" --main-jar findme.jar --main-class org.findme.cli.FindMe --java-options '-Dfindme.installed=true' --java-options '--enable-native-access=ALL-UNNAMED' --add-launcher "FindMe-CLI=$stage\cli.properties"
    if ($LASTEXITCODE) { throw 'Installer failed' }
    New-Item -ItemType Directory -Force deliverables | Out-Null
    Copy-Item "$stage\FindMe-$Version.exe" deliverables -Force
    Write-Output "Installer: deliverables\FindMe-$Version.exe"
    Get-ChildItem "$stage\build" -Recurse -Filter FindMe.exe | Select-Object -ExpandProperty FullName
} finally {
    $env:Path = $oldPath
    Pop-Location
}
