#Requires -Version 7.4
# Windows development fixture. No live display, camera, sound capture or network.
using namespace System.Drawing
using namespace System.Drawing.Drawing2D
param([string]$FFmpeg = 'ffmpeg')
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$build = [IO.Path]::GetFullPath("$PSScriptRoot/../build")
$frames = (New-Item -ItemType Directory -Path "$build/projector-fixture" -Force).FullName
$out = (New-Item -ItemType Directory -Path "$build/artifacts" -Force).FullName
$sample = (Resolve-Path "$PSScriptRoot/../apps/android-receiver/src/main/res/raw/calibration.mp4").Path
$clip = "$out/FlowLight-Check-720p30.mp4"
$navy = '071027'
$cyan = '50EDDA'
$paper = 'F5F8FF'
$muted = 'A9BEDF'

function Get-Ink([string]$Hex) { [ColorTranslator]::FromHtml('#' + $Hex) }

function Start-Pattern([int]$Width, [int]$Height, [string]$Background) {
    $script:bitmap = [Bitmap]::new($Width, $Height)
    $script:canvas = [Graphics]::FromImage($bitmap)
    $canvas.Clear((Get-Ink $Background))
    $canvas.TextRenderingHint = [Text.TextRenderingHint]::AntiAliasGridFit
}
function Save-Pattern([string]$File) {
    $bitmap.Save("$frames/$File.png", [Imaging.ImageFormat]::Png)
    $canvas.Dispose()
    $bitmap.Dispose()
}
function Write-LineText($Text, $X, $Y, $Size, $Ink = $paper, [switch]$Bold) {
    $style = if ($Bold) { [FontStyle]::Bold } else { [FontStyle]::Regular }
    $font = [Font]::new('Microsoft YaHei', $Size, $style, [GraphicsUnit]::Pixel)
    $brush = [SolidBrush]::new((Get-Ink $Ink))
    try {
        $canvas.DrawString([string]$Text, $font, $brush, [float]$X, [float]$Y)
    } finally { $font.Dispose(); $brush.Dispose() }
}
function Add-Bar($X, $Y, $Width, $Height, $Ink) {
    $brush = [SolidBrush]::new((Get-Ink $Ink))
    try { $canvas.FillRectangle($brush, [int]$X, [int]$Y, [int]$Width, [int]$Height) }
    finally { $brush.Dispose() }
}
function Add-Orbit($X, $Y, $Diameter, $Ink, $Weight = 2) {
    $pen = [Pen]::new((Get-Ink $Ink), $Weight)
    $canvas.SmoothingMode = [SmoothingMode]::AntiAlias
    try { $canvas.DrawEllipse($pen, [int]$X, [int]$Y, [int]$Diameter, [int]$Diameter) }
    finally { $pen.Dispose(); $canvas.SmoothingMode = [SmoothingMode]::None }
}

# A static page lasts exactly 180 source frames. All measurements refer to the 1280 x 720 asset.
function Start-Page([int]$Index, [string]$Title, [string]$Hint, [switch]$Light) {
    $fg, $bg, $sub, $accent, $rule = if ($Light) {
        $navy, $paper, '455875', '194BB9', 'CAD3E5'
    } else { $paper, $navy, $muted, $cyan, '2B4066' }
    Start-Pattern 1280 720 $bg
    Add-Bar 74 58 8 30 $accent
    Write-LineText '流光  FlowLight' 96 48 29 $fg -Bold
    Write-LineText '投影测试     /     1280 × 720     /     30 fps' 636 54 21 $sub
    Write-LineText ('{0:00} / 10' -f $Index) 1102 52 24 $accent -Bold
    Add-Bar 74 110 1132 2 $rule
    Write-LineText $Title 67 142 54 $fg -Bold
    Write-LineText $Hint 72 229 25 $sub
    for ($j = 0; $j -lt 10; $j++) {
        Add-Bar (74 + 114 * $j) 646 106 6 $(if ($j -eq $Index - 1) { $accent } else { $rule })
    }
}

Start-Page 1 '先看四角，再听提示音' '四个角标都应完整可见。圆环应当是正圆。'
foreach ($x in 20,1256) {
    foreach ($y in 20,696) {
        Add-Bar $x $(if ($y -eq 20) {20} else {664}) 4 36 $cyan
        Add-Bar $(if ($x -eq 20) {20} else {1224}) $y 36 4 $cyan
    }
}
Write-LineText '16∶9' 64 292 110 $paper -Bold
Write-LineText '每页 6 秒，共 60 秒' 74 466 29 $cyan
Write-LineText '白色方块亮起时应同时听到短音。' 74 522 24 $muted
Add-Orbit 778 264 320 '27456F'
Add-Orbit 808 294 260 '2D76FF' 6
Add-Orbit 838 324 200 $cyan 3
Save-Pattern '01'

Start-Page 2 '深色课件里的小字' '从大到小读一遍，记下能看清的最小一行。'
$y = 310
foreach ($size in 36,28,22,18,14) {
    Write-LineText "$size px" 76 $y 20 $cyan
    Write-LineText '投影画面清晰度   FlowLight   AaBb   0O   1Il   3.1415926' 225 ($y-4) $size
    $y += 64
}
Save-Pattern '02'

Start-Page 3 '浅色课件里的图表' '比较蓝色柱形和文字边缘，检查图表标注是否清晰。' -Light
Write-LineText '阅读时长   /   分钟' 76 307 24 '526383'
$values = 18,28,22,32,26,38,36
for ($i=0; $i -lt 7; $i++) {
    $x = 85 + $i*162
    $h = $values[$i]*5
    Add-Bar $x (561-$h) 104 $h $(if ($i -eq 5) {'038C89'} else {'235DE2'})
    Write-LineText $values[$i] ($x+32) (517-$h) 24 $navy -Bold
    Write-LineText ('周'+'一二三四五六日'[$i]) ($x+25) 575 20 '475A78'
}
Add-Bar 76 561 1128 2 '91A5C4'
Save-Pattern '03'

Start-Page 4 '细线与网格' '观察横线和竖线是否断裂。缩放和梯形校正也会影响细线。'
for ($i=0; $i -lt 3; $i++) {
    $w = 1 -shl $i
    $x = 76 + 388 * $i
    Write-LineText "$w px" $x 308 23 $cyan
    for ($j=0; $j -lt 21; $j++) {
        Add-Bar $x (370+$j*11) 155 $w $paper
        Add-Bar ($x+180+$j*8) 370 $w 224 $paper
    }
}
Save-Pattern '04'

Start-Page 5 '颜色与暗部层次' '上下两排色块应有清晰边界，留意暗部是否连成一片。'
$colors = 'F6FAFF','FFCA43','23DED4','44CE78','B18BFF','FF647A','3A77F8','173055'
$tones = '000000','0C0C0C','181818','303030','606060','909090','C0C0C0','FFFFFF'
for ($i=0; $i -lt 8; $i++) {
    $x = 76 + $i*141
    Add-Bar $x 321 141 112 $colors[$i]
    Add-Bar $x 448 141 112 $tones[$i]
    Write-LineText ([Convert]::ToInt32($tones[$i].Substring(0,2),16)) ($x+48) 576 20 $muted
}
Save-Pattern '05'

Start-Page 6 '滚动阅读' '跟随左边的行号，观察滚动时有没有跳行或停顿。'
Save-Pattern '06'
Start-Pattern 1128 720 $navy
$rows = '沿着晨光出发，河面还很安静。','远处的山峰慢慢浮出薄雾。','窄桥横跨河岸，桥下有一叶小舟。','太阳升高，水面泛起金色光点。','风从山口吹来，树梢轻轻摇动。','岸边的白鹭掠过水面。','小舟渐行渐远，河道转了一个弯。','午后，云影移过田野。','暮色将至，路灯次第亮起。','回望来路，月亮已经升起。'
for ($i=0; $i -lt $rows.Count; $i++) {
    Write-LineText ('{0:00}' -f ($i+1)) 0 (72*$i+12) 24 $cyan
    Write-LineText $rows[$i] 120 (72*$i+6) 30
    Add-Bar 0 (72*$i+65) 1128 1 '273659'
}
Save-Pattern 'scroll'

Start-Page 7 '匀速运动' '跟随青色滑块。每 2 秒往返一次，观察有无卡顿或拖影。'
for ($i = 0; $i -le 10; $i++) {
    Add-Bar (99+$i*108) 396 2 105 '3A5582'
    Write-LineText ('{0:00}' -f $i) (85+$i*108) 532 21 $muted
}
Add-Bar 76 444 1128 8 '304A71'
Save-Pattern '07'

Start-Page 8 '视频与静态文字' '左侧播放流光内置测试片。观察运动时右侧文字是否变糊。'
Write-LineText 'FlowLight' 726 352 46 $cyan -Bold
Write-LineText '画面中的小字应保持清晰。' 730 439 25
Write-LineText 'ABCDEFGHIJKLMNOPQRSTUVWXYZ' 730 506 19 $muted
Write-LineText '0123456789   1.2   3.4   5.6' 730 548 19 $muted
Save-Pattern '08'

foreach ($index in 9,10) {
    if ($index -eq 9) {
        Start-Page 9 '声音和画面同步吗？' '每 2 秒出现一次白色方块和短音。观察两者先后顺序。'
    } else {
        Start-Page 10 '再核对三次' '对照发送端与投影，记录声音偏早、同步、偏晚或无声。'
    }
    Add-Orbit 500 300 280 '254169' 3
    Add-Orbit 522 322 236 $cyan 3
    Write-LineText '画面' 268 403 40
    Write-LineText '声音' 916 403 40
    Save-Pattern ('{0:00}' -f $index)
}

# No audio outside the nine 100 ms windows. Derive each pulse from the source sample and frame indices.
$filters = @(
    '[0:v]fps=30,format=yuv420p[slides]',
    '[1:v]fps=30,crop=1128:288:0:min(432\,t*72),setpts=PTS+30/TB[text]',
    "[slides][text]overlay=x=76:y=316:enable='between(n,900,1079)'[read]",
    'color=c=0x50EDDA:s=48x86:r=30:d=60[block]',
    "[read][block]overlay=x='76+36*(30-abs(mod(n,60)-30))':y=406:enable='between(n,1080,1259)'[move]",
    '[2:v]fps=30,scale=544:306,setpts=PTS+42/TB[video]',
    "[move][video]overlay=x=76:y=304:enable='between(n,1260,1439)'[show]",
    "drawbox=x=886:y=372:w=104:h=104:c=white:t=fill:enable='lt(n,180)*between(mod(n,60),30,32)'",
    "drawbox=x=576:y=376:w=128:h=128:c=white:t=fill:enable='gte(n,1440)*between(mod(n,60),30,32)'"
)
$graph = ($filters[0..6] -join ';') + ';[show]' + ($filters[7..8] -join ',') + '[v]'
$sound = "aevalsrc='if((lt(n,288000)+gte(n,2304000))*between(mod(n,96000),48000,52799),0.14*sin(2*PI*880*n/48000)*min(1,min(mod(n,96000)-48000,52799-mod(n,96000))/240),0)':s=48000:d=60"
& $FFmpeg -hide_banner -loglevel error -y -stream_loop -1 -framerate 1/6 -start_number 1 -i "$frames/%02d.png" `
    -loop 1 -framerate 30 -i "$frames/scroll.png" -i $sample -f lavfi -i $sound `
    -filter_complex $graph -map '[v]' -map '3:a' -t 60 -c:v libx264 -preset veryfast -crf 15 -pix_fmt yuv420p `
    -profile:v baseline -level:v 3.1 -g 30 -bf 0 -threads 3 -c:a aac -b:a 128k -ac 2 -movflags +faststart $clip
if ($LASTEXITCODE -ne 0) { throw 'Projector fixture encoding failed' }
Get-Item -LiteralPath $clip | Select-Object Name,Length
