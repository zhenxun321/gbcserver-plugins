#requires -Version 7.0
param(
    [string]$GradleVersion = '8.10.2',
    [string]$ToolchainRoot = (Join-Path $HOME '.gbc-toolchains'),
    [string[]]$Modules = @('fabric-1.20.1', 'fabric-1.21.1', 'forge-1.20.1', 'neoforge-1.21.1')
)

$ErrorActionPreference = 'Stop'
$modsRoot = $PSScriptRoot
$repoRoot = [IO.Path]::GetFullPath((Join-Path $modsRoot '..'))
$distDir = Join-Path $repoRoot 'target\dist'
New-Item -ItemType Directory -Path $distDir -Force | Out-Null

# 仅在命令行局部解析或自动拉取 Gradle，绝不修改任何用户/系统环境变量。
function Resolve-GradleExecutable {
    $existing = Get-Command gradle -ErrorAction SilentlyContinue
    if ($existing) {
        return $existing.Source
    }
    $gradleHome = Join-Path $ToolchainRoot "gradle-$GradleVersion"
    $gradleBat = Join-Path $gradleHome 'bin\gradle.bat'
    if (Test-Path -LiteralPath $gradleBat -PathType Leaf) {
        return $gradleBat
    }
    New-Item -ItemType Directory -Path $ToolchainRoot -Force | Out-Null
    $zipPath = Join-Path $ToolchainRoot "gradle-$GradleVersion-bin.zip"
    $downloadUrl = "https://services.gradle.org/distributions/gradle-$GradleVersion-bin.zip"
    Write-Host "未检测到全局 Gradle，正在局部拉取 Gradle $GradleVersion（不注册系统环境变量）..."
    Invoke-WebRequest -Uri $downloadUrl -OutFile $zipPath -UseBasicParsing
    Expand-Archive -LiteralPath $zipPath -DestinationPath $ToolchainRoot -Force
    Remove-Item -LiteralPath $zipPath -Force -ErrorAction SilentlyContinue
    if (-not (Test-Path -LiteralPath $gradleBat -PathType Leaf)) {
        throw "Gradle 解压失败，未找到：$gradleBat"
    }
    return $gradleBat
}

$gradleExe = Resolve-GradleExecutable
Write-Host "使用 Gradle: $gradleExe"

$moduleOutputs = @{
    'fabric-1.20.1'   = 'GBCServerPlugin-0.2.0-fabric-1.20.1.jar'
    'fabric-1.21.1'   = 'GBCServerPlugin-0.2.0-fabric-1.21.1.jar'
    'forge-1.20.1'    = 'GBCServerPlugin-0.2.0-forge-1.20.1.jar'
    'neoforge-1.21.1' = 'GBCServerPlugin-0.2.0-neoforge-1.21.1.jar'
}

foreach ($mod in $Modules) {
    if (-not $moduleOutputs.ContainsKey($mod)) {
        throw "未知的模组目标：$mod"
    }
    $modDir = Join-Path $modsRoot $mod
    $expectedJarName = $moduleOutputs[$mod]
    Write-Host "`n========== Building $mod =========="
    & $gradleExe -p $modDir --no-daemon build
    if ($LASTEXITCODE -ne 0) {
        throw "构建模组 $mod 失败（退出码 $LASTEXITCODE）"
    }
    $jarPath = Join-Path $modDir "build\libs\$expectedJarName"
    if (-not (Test-Path -LiteralPath $jarPath -PathType Leaf)) {
        throw "未找到预期构建产物：$jarPath"
    }
    Copy-Item -LiteralPath $jarPath -Destination (Join-Path $distDir $expectedJarName) -Force
    Write-Host "已输出：$distDir\$expectedJarName"
}

Write-Host "`n全部独立版模组发行版构建完成！"
