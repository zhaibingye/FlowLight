# Build a small, silent, original 8 s AVC calibration sequence. Requires FFmpeg with libx264 and drawtext.
param(
    [string]$FFmpeg = 'ffmpeg',
    [string]$Font = "$env:WINDIR\Fonts\msyh.ttc"
)
$ErrorActionPreference = 'Stop'
$target = Join-Path $PSScriptRoot '../apps/android-receiver/src/main/res/raw'
New-Item -ItemType Directory -Force $target | Out-Null
$face = (Resolve-Path -LiteralPath $Font).Path.Replace('\','/').Replace(':','\:')
$filters = @(
    'color=c=0x050D24:s=1280x720:r=30:d=8',
    'drawgrid=w=80:h=80:t=1:c=0x243353@0.45',
    'drawbox=x=74:y=83:w=8:h=51:color=0x20E0F8:t=fill',
    "drawtext=fontfile='$face':text='流光  FlowLight':fontsize=36:x=104:y=80:fontcolor=white",
    "drawtext=fontfile='$face':text='AVC    /    1280 × 720    /    30 FPS':fontsize=22:x=w-tw-76:y=96:fontcolor=0xAABADA",
    "drawtext=fontfile='$face':text='画面清晰度测试':fontsize=68:x=76:y=192:fontcolor=white:enable='lt(t,2)'",
    "drawtext=fontfile='$face':text='运动流畅度测试':fontsize=68:x=76:y=192:fontcolor=white:enable='gte(t,2)'",
    "drawtext=fontfile='$face':text='细线与小字  ·  ABCDEFG  0123456789':fontsize=20:x=80:y=316:fontcolor=0xCBD9FB",
    'drawbox=x=80:y=393:w=1120:h=1:color=white:t=fill',
    'drawbox=x=80:y=407:w=1120:h=2:color=white:t=fill',
    'drawbox=x=80:y=422:w=1120:h=4:color=white:t=fill',
    'drawbox=x=80:y=495:w=1120:h=13:color=0x354978:t=fill',
    "drawtext=fontfile='$face':text='●':fontsize=62:x='80+530*(1-cos(max(0,t-2)*PI))':y=452:fontcolor=0x24F4FF"
)
$colors = 'F3F6FF','FFE158','29DCEB','38CC86','A864FF','FF566E','395BFF','161C36'
for ($i = 0; $i -lt $colors.Count; $i++) {
    $filters += "drawbox=x=$(80+$i*140):y=594:w=140:h=50:color=0x$($colors[$i]):t=fill"
}
& $FFmpeg -hide_banner -loglevel error -y -f lavfi -i ($filters -join ',') -an -frames:v 240 -pix_fmt yuv420p -c:v libx264 -threads 1 -crf 17 -profile:v baseline -level:v 3.1 -g 30 -bf 0 -movflags +faststart "$target/calibration.mp4"
if ($LASTEXITCODE -ne 0) { throw "FFmpeg failed ($LASTEXITCODE)" }
Get-Item -LiteralPath "$target/calibration.mp4" | Select-Object Name,Length
