<#
.SYNOPSIS
    Stages Qualcomm QAIRT / QNN SDK headers and Android arm64-v8a Hexagon HTP runtime libraries
    into TagVideoPlayer without committing proprietary Qualcomm binaries into Git.

.EXAMPLE
    .\npu-tools\setup_qnn_sdk.ps1 -SdkRoot "C:\Qualcomm\qairt\2.49.0" -HtpArch v75
    .\npu-tools\setup_qnn_sdk.ps1 -SdkRoot $env:QNN_SDK_ROOT -HtpArch all
#>
param(
    [Parameter(Mandatory = $false)]
    [string]$SdkRoot = $env:QNN_SDK_ROOT,

    [Parameter(Mandatory = $false)]
    [ValidateSet("v73", "v75", "v79", "v81", "all")]
    [string]$HtpArch = "v75"
)

$ErrorActionPreference = "Stop"

if ([string]::IsNullOrWhiteSpace($SdkRoot) -or -not (Test-Path (Join-Path $SdkRoot "include\QNN\QnnInterface.h"))) {
    Write-Error "Invalid QNN/QAIRT SDK root: '$SdkRoot'. Set -SdkRoot or `$env:QNN_SDK_ROOT to your extracted QAIRT SDK directory."
    exit 1
}

$RepoRoot = Resolve-Path (Join-Path $PSScriptRoot "..")
$IncDst = Join-Path $RepoRoot "feature\player\src\main\cpp\include\QNN"
$JniDst = Join-Path $RepoRoot "feature\player\src\main\jniLibs\arm64-v8a"
$AndroidLibSrc = Join-Path $SdkRoot "lib\aarch64-android"

New-Item -ItemType Directory -Force -Path $IncDst | Out-Null
New-Item -ItemType Directory -Force -Path $JniDst | Out-Null

Write-Host "[1/2] Copying QNN C headers -> $IncDst"
Copy-Item -Recurse -Force (Join-Path $SdkRoot "include\QNN\*") $IncDst

Write-Host "[2/2] Copying Android arm64-v8a QNN HTP runtime libraries -> $JniDst"
$BaseLibs = @("libQnnHtp.so", "libQnnSystem.so", "libQnnHtpPrepare.so")
foreach ($lib in $BaseLibs) {
    $src = Join-Path $AndroidLibSrc $lib
    if (Test-Path $src) {
        Copy-Item -Force $src $JniDst
        Write-Host "  + $lib"
    }
}

$ArchList = if ($HtpArch -eq "all") { @("v73", "v75", "v79", "v81") } else { @($HtpArch) }
foreach ($arch in $ArchList) {
    $verUpper = $arch.ToUpper() # e.g., V75
    $archLibs = @(
        "libQnnHtp${verUpper}.so",
        "libQnnHtp${verUpper}Stub.so",
        "libQnnHtp${verUpper}CalculatorStub.so"
    )
    foreach ($lib in $archLibs) {
        $src = Join-Path $AndroidLibSrc $lib
        if (Test-Path $src) {
            Copy-Item -Force $src $JniDst
            Write-Host "  + $lib"
        }
    }
    $skelSrc = Join-Path $SdkRoot "lib\hexagon-$arch\unsigned\libQnnHtp${verUpper}Skel.so"
    if (Test-Path $skelSrc) {
        Copy-Item -Force $skelSrc $JniDst
        Write-Host "  + libQnnHtp${verUpper}Skel.so (hexagon-$arch)"
    } else {
        Write-Warning "Skeleton library not found for hexagon-$arch at $skelSrc"
    }
}

Write-Host "`nDone! QNN SDK headers and runtime libs staged cleanly (git-ignored)."
Write-Host "Next step: run 'python npu-tools/build_npu_models.py --soc sm8650' (or sm8550/sm8750) to compile NPU models."
