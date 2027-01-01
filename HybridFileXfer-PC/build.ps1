# Windows build. Run with PowerShell 7 and JDK 17+.
[CmdletBinding()]
param(
    [string] $Jdk = $env:JAVA_HOME,
    [switch] $Test,
    [switch] $Package
)
$ErrorActionPreference = 'Stop'
if (!$Jdk) { $Jdk = Split-Path (Split-Path (Get-Command javac -ErrorAction Stop).Source) }
$Jdk = (Resolve-Path -LiteralPath $Jdk).Path
function Invoke-JdkTool([string] $Name, [string[]] $ToolArgs) {
    & (Join-Path $Jdk "bin/$Name.exe") @ToolArgs
    if ($LASTEXITCODE -ne 0) { throw "$Name failed ($LASTEXITCODE)" }
}
function Get-MavenJar([string] $Artifact, [string] $Sha256) {
    $target = Join-Path 'build/deps' (Split-Path $Artifact -Leaf)
    if (!(Test-Path -LiteralPath $target)) {
        Invoke-WebRequest "https://repo.maven.apache.org/maven2/$Artifact" -OutFile $target -TimeoutSec 90
    }
    if ((Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash -ne $Sha256) {
        throw "Unexpected SHA-256 for $target"
    }
    return $target
}

function New-TestDirectoryLink([string] $Root) {
    # Windows commonly allows junctions without granting symlink privileges.
    $target = New-Item -ItemType Directory -Path "$Root/link-target"
    try { New-Item -ItemType Junction -Path "$Root/linked-root" -Target $target.FullName | Out-Null }
    catch { Write-Verbose "No junction support. The test will try a symbolic link." }
}

Push-Location $PSScriptRoot
try {
    New-Item -ItemType Directory -Force 'build/deps' | Out-Null
    $annotations = Get-MavenJar 'org/jetbrains/annotations/24.0.1/annotations-24.0.1.jar' '61666DBCE7E42E6C85B43C04FCFB8293A21DCB55B3C80E869270CE42C01A6B35'
    $laf = Get-MavenJar 'com/formdev/flatlaf/3.7.2/flatlaf-3.7.2.jar' '917AFF3963C88D797D0FD9B9CCBD70F7681C101DF9D11C59E2BC7A3A6C0FABF4'
    # Isolate each compilation so removed classes cannot leak into subsequent builds.
    $work = 'build/run-' + [guid]::NewGuid().ToString('N').Substring(0,8)
    $classes = "$work/classes"
    $inputDir = "$work/input"
    New-Item -ItemType Directory -Force $classes,$inputDir | Out-Null
    $sources = (Get-ChildItem -LiteralPath 'src','../shared/src' -Recurse -Filter '*.java').FullName
    $flags = @('-J-Duser.language=en','-J-Dfile.encoding=UTF-8','--release','8','-encoding','UTF-8','-proc:none')
    Invoke-JdkTool javac ($flags + @('-cp',"$annotations;$laf",'-d',$classes) + $sources)
    Copy-Item 'src/*.properties' -Destination $classes
    Copy-Item 'src/messages_en.properties' -Destination "$classes/messages.properties"
    Copy-Item $laf -Destination "$inputDir/flatlaf.jar"
    if ($Package) {
        # The Windows x64 package needs only its own native helper. The original
        # Maven download stays untouched, including the checksum above.
        $packagedLaf = [IO.Compression.ZipFile]::Open(
            (Resolve-Path "$inputDir/flatlaf.jar").Path, [IO.Compression.ZipArchiveMode]::Update)
        try {
            $nativeDir = 'com/formdev/flatlaf/natives/'
            $win64 = $nativeDir + 'flatlaf-windows-x86_64.dll'
            if (!$packagedLaf.GetEntry($win64)) { throw "Missing $win64" }
            foreach ($entry in @($packagedLaf.Entries)) {
                if ($entry.Name -and $entry.FullName.StartsWith($nativeDir) -and $entry.FullName -ne $win64) {
                    $entry.Delete()
                }
            }
        } finally { $packagedLaf.Dispose() }
    }
    $manifest = (Get-Content 'src/META-INF/MANIFEST.MF' -Raw).TrimEnd() + [Environment]::NewLine + "Class-Path: flatlaf.jar" + [Environment]::NewLine
    Set-Content -LiteralPath "$work/manifest.mf" -Value $manifest -Encoding ascii
    Invoke-JdkTool jar @('cfm',"$inputDir/HybridFileXfer.jar","$work/manifest.mf",'-C',$classes,'.')
    foreach ($bin in 'adb.exe','AdbWinApi.dll','AdbWinUsbApi.dll') {
        Copy-Item -LiteralPath $bin -Destination $inputDir
    }
    Copy-Item -LiteralPath '../LICENSE.txt' -Destination $inputDir
    Write-Output "JAR directory: $PSScriptRoot/$inputDir"

    if ($Test) {
        $tests = "$work/tests"
        New-Item -ItemType Directory -Force $tests | Out-Null
        $testSources = (Get-ChildItem 'test' -Recurse -Filter '*.java').FullName
        $cp = "$inputDir/HybridFileXfer.jar;$inputDir/flatlaf.jar"
        Invoke-JdkTool javac ($flags + @('-cp',$cp,'-d',$tests) + $testSources)
        New-TestDirectoryLink $work
        Invoke-JdkTool java @('-Dfile.encoding=UTF-8','-Djava.awt.headless=true','-ea','-cp',"$tests;$cp",'top.weixiansen574.hybridfilexfer.gui.DesktopTest',"$work")
        Invoke-JdkTool java @('-Dfile.encoding=UTF-8','-Duser.language=en','-jar',"$inputDir/HybridFileXfer.jar",'--version')
    }

    if ($Package) {
        $name = 'HybridFileXfer'
        $output = "$work/windows"
        $image = "$output/$name"
        New-Item -ItemType Directory -Force $image | Out-Null
        Copy-Item -LiteralPath $inputDir -Destination "$image/app" -Recurse
        Invoke-JdkTool jlink @('-J-Duser.language=en','--strip-debug','--no-header-files','--no-man-pages',
            '--compress=2','--add-modules','java.desktop,java.logging,jdk.unsupported,jdk.localedata,jdk.charsets,jdk.crypto.ec',
            '--output',"$image/runtime")
        $compiler = Join-Path $env:SystemRoot 'Microsoft.NET/Framework64/v4.0.30319/csc.exe'
        # Derive Explorer's version fields from the same label as the packaged JAR.
        $versions = @(Get-ChildItem 'src/messages_*.properties' | ForEach-Object {
            $label = @(Get-Content -LiteralPath $_.FullName | Where-Object { $_ -match '^version=' })
            if ($label.Count -ne 1) { throw "Missing or duplicate version in $($_.Name)" }
            $label[0]
        } | Sort-Object -Unique)
        if ($versions.Count -ne 1 -or $versions[0] -cnotmatch '^version=HybridFileXfer GUI v((\d+\.\d+\.\d+)-gui\.(\d+))$') {
            throw 'Inconsistent or invalid GUI version'
        }
        $productVersion = $Matches[1]
        $fileVersion = $Matches[2] + '.' + $Matches[3]
        @(
            'using System.Reflection;'
            ('[assembly: AssemblyVersion("{0}")]' -f $fileVersion)
            ('[assembly: AssemblyFileVersion("{0}")]' -f $fileVersion)
            ('[assembly: AssemblyInformationalVersion("{0}")]' -f $productVersion)
        ) | Set-Content -LiteralPath "$work/LauncherVersion.cs" -Encoding ascii
        $versionSource = (Resolve-Path -LiteralPath "$work/LauncherVersion.cs").Path
        & $compiler /nologo /target:winexe /platform:x64 /codepage:65001 /optimize+ /win32icon:desktop.ico "/out:$image/HybridFileXfer.exe" /reference:System.Windows.Forms.dll WindowsLauncher.cs $versionSource
        if ($LASTEXITCODE -ne 0) { throw 'Launcher compilation failed' }
        $info = (Get-Item -LiteralPath "$image/HybridFileXfer.exe").VersionInfo
        if ($info.FileVersion -ne $fileVersion -or $info.ProductVersion -ne $productVersion) {
            throw 'Launcher version does not match the JAR'
        }
        Copy-Item -LiteralPath '使用说明.txt' -Destination $image
        if (Test-Path -LiteralPath "$Jdk/NOTICE") { Copy-Item -LiteralPath "$Jdk/NOTICE" -Destination "$image/runtime" }
        Write-Output "Windows folder: $PSScriptRoot/$image"
        if ($Test) {
            $check = Start-Process -FilePath "$image/HybridFileXfer.exe" -ArgumentList '--check' -WindowStyle Hidden -PassThru -Wait -RedirectStandardOutput "$work/check.log" -RedirectStandardError "$work/check.err"
            Get-Content -LiteralPath "$work/check.log","$work/check.err"
            if ($check.ExitCode -ne 0) { throw "Windows launcher check failed ($($check.ExitCode))" }
            # Run the same suite against the actual distribution, including its trimmed runtime.
            $packagedCp = "$tests;$image/app/HybridFileXfer.jar;$image/app/flatlaf.jar"
            $checkDir = "$work/packaged-check"
            New-Item -ItemType Directory -Force $checkDir | Out-Null
            New-TestDirectoryLink $checkDir
            & "$image/runtime/bin/java.exe" '-Dfile.encoding=UTF-8' '-Djava.awt.headless=true' '-ea' '-cp' $packagedCp 'top.weixiansen574.hybridfilexfer.gui.DesktopTest' $checkDir
            if ($LASTEXITCODE -ne 0) { throw 'Packaged runtime validation failed' }
            & "$image/runtime/bin/java.exe" '-Dfile.encoding=UTF-8' '-ea' '-cp' $packagedCp 'top.weixiansen574.hybridfilexfer.gui.WindowTest' "$work/gui-test"
            if ($LASTEXITCODE -ne 0) { throw 'Hidden window validation failed' }
        }
    }
} finally {
    Pop-Location
}
