# -*- coding: utf-8 -*-
"""按 widget_weather.xml / widget_calendar.xml 的实际布局生成 360x480 预览图。"""
import os
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(ROOT, "src", "main", "res")
NODPI = os.path.join(RES, "drawable-nodpi")

def _find_font(name):
    """在 Windows / Linux 常见字体目录中查找字体文件。"""
    candidates = [
        os.path.join(os.environ.get("WINDIR", "C:\\Windows"), "Fonts", name),
        os.path.join("/c/Windows/Fonts", name),
        "/usr/share/fonts/truetype/" + name,
    ]
    for p in candidates:
        if os.path.exists(p):
            return p
    return name  # 交给 PIL 按字体名查找

FONT = _find_font("msyh.ttc")
FONT_BD = _find_font("msyhbd.ttc")
S = 2
W, H = 180 * S, 240 * S

def f(size, bold=False):
    return ImageFont.truetype(FONT_BD if bold else FONT, int(size * S))

WHITE = (255, 255, 255, 255)
SECOND = (235, 240, 246, 255)
DIM = (170, 180, 192, 255)
LINE = (255, 255, 255, 46)

# ---------------------------------------------------------------- 天气卡
img = Image.new("RGBA", (W, H), (0, 0, 0, 0))
d = ImageDraw.Draw(img)
d.rectangle((2 * S, 2 * S, W - 2 * S, H - 2 * S),
            fill=(22, 30, 36, 238), outline=(143, 202, 216, 220), width=S)

pad = 7 * S
y = pad
d.text((pad, y), "北京市 · 西城区", font=f(15), fill=SECOND)
dy = y + 22 * S
d.text((pad, dy), "更新于 10:30", font=f(12), fill=DIM)
day_font = f(24)
cx = W - pad - d.textlength("昼", font=day_font) / 2
d.text((cx, y + 18 * S), "昼", font=day_font, fill=SECOND, anchor="mm")
y = dy + 17 * S

d.line((pad, y, W - pad, y), fill=LINE, width=S)
y += 5 * S

icon = Image.open(os.path.join(NODPI, "wx_00.png")).convert("RGBA")
icon = icon.resize((46 * S, 46 * S), Image.LANCZOS)
temp_font = f(42, True)
deg_font = f(19)
gap = 8 * S
temp_w = d.textlength("-5", font=temp_font)
deg_w = d.textlength("°", font=deg_font)
group_w = 46 * S + gap + temp_w + 1 * S + deg_w
gx = int((W - group_w) / 2)
img.alpha_composite(icon, (gx, y + 1 * S))
tx = gx + 46 * S + gap
d.text((tx, y - 2 * S), "-5", font=temp_font, fill=WHITE)
d.text((tx + temp_w + 1 * S, y + 7 * S), "°", font=deg_font, fill=SECOND)
y += 46 * S + 2 * S

wx = "晴"
wx_font = f(19)
d.text(((W - d.textlength(wx, font=wx_font)) // 2, y), wx, font=wx_font, fill=WHITE)
y += 24 * S + 3 * S

d.line((pad, y, W - pad, y), fill=LINE, width=S)
y += 4 * S

# 详情：左列左对齐(标签在前)，右列右对齐贴边框(数值在前、标签在后)
left = ["湿度 73%", "体感 -8°", "降水 0.0", "云量 16%", "海压 1030", "地压 1023"]
right = ["4 风速", "东北 风向", "10 阵风", "334 短波", "205 直射", "129 散射"]
col_w = (W - 2 * pad - 2 * S) // 2
row_h = (H - pad - y) / 6.0
detail_font = f(16)
right_edge = W - pad
for i in range(6):
    cy = y + int(row_h * i) + int(row_h / 2) - int(16 * S * 0.62)
    d.text((pad, cy), left[i], font=detail_font, fill=SECOND)
    rw = d.textlength(right[i], font=detail_font)
    d.text((right_edge - rw, cy), right[i], font=detail_font, fill=SECOND)

out_w = os.path.join(NODPI, "preview_weather.png")
img.save(out_w)
print("wrote", out_w, img.size)

# ---------------------------------------------------------------- 日历卡
img2 = Image.new("RGBA", (W, H), (0, 0, 0, 0))
d2 = ImageDraw.Draw(img2)
d2.rectangle((2 * S, 2 * S, W - 2 * S, H - 2 * S),
             fill=(24, 26, 22, 238), outline=(201, 206, 134, 220), width=S)

pad2 = 10 * S
y2 = pad2
d2.text((pad2, y2), "2026年12月", font=f(16), fill=SECOND)
wk = "星期二"
d2.text((W - pad2 - d2.textlength(wk, font=f(16)), y2), wk, font=f(16), fill=SECOND)
y2 += 24 * S

d2.line((pad2, y2, W - pad2, y2), fill=LINE, width=S)
y2 += 3 * S

day = "8"
day_font2 = f(58, True)
d2.text(((W - d2.textlength(day, font=day_font2)) // 2, y2), day, font=day_font2, fill=WHITE)
y2 += 62 * S

for txt, sz, mt in [("十月三十", 20, 0), ("丙午年 马", 15, 2)]:
    y2 += mt * S
    fo = f(sz)
    d2.text(((W - d2.textlength(txt, font=fo)) // 2, y2), txt, font=fo,
            fill=WHITE if sz == 20 else SECOND)
    y2 += (sz + 6) * S

# 节日：12-8 无节气/节日，按渲染层逻辑隐藏，空间让给宜忌

# 宜/忌：整框贴卡片底部（与天气卡最后一行齐平），框内垂直居中；
# 整词排版各最多两行，放不下整项丢弃、不拆分、不加省略号
YI = "入宅 安床 开光 祭祀 出火 拆卸 动土 挂匾 入殓 破土 安葬 纳畜"
JI = "嫁娶 开市 作灶 置产 作梁 伐木"
yiji_px = 26
yiji_font = ImageFont.truetype(FONT, yiji_px)
label_font = ImageFont.truetype(FONT, yiji_px)
line_h = yiji_px + 4
label_w = 34
box_pad = 6
box_bottom = H - pad2 - 2 * S

def wrap(text, font, max_w):
    """与 WidgetRenderer.fitTwoLines 一致：整词装行，最多两行，超出整项丢弃。"""
    lines, cur = [], ""
    for tok in text.split(" "):
        if len(lines) >= 2:
            break
        trial = (cur + " " + tok) if cur else tok
        if d2.textlength(trial, font=font) <= max_w:
            cur = trial
            continue
        if cur:
            lines.append(cur)
            cur = ""
            if len(lines) >= 2:
                break
        if d2.textlength(tok, font=font) <= max_w:
            cur = tok
    if cur and len(lines) < 2:
        lines.append(cur)
    return lines

text_x = pad2 + box_pad + label_w
max_w = W - pad2 - box_pad - text_x - 2 * S
yi_lines = wrap(YI, yiji_font, max_w)
ji_lines = wrap(JI, yiji_font, max_w)
# 内容总高：宜行数 + 忌行数 + 行间距
content_h = (len(yi_lines) + len(ji_lines)) * line_h + 2
# 框高 = 内容 + 上下内边距；框贴底，向上撑
box_h = content_h + 2 * box_pad
box_top = box_bottom - box_h
box = Image.new("RGBA", (W, H), (0, 0, 0, 0))
bd = ImageDraw.Draw(box)
bd.rectangle((pad2, box_top, W - pad2, box_bottom), fill=(255, 255, 255, 26))
img2.alpha_composite(box)
d2 = ImageDraw.Draw(img2)
# 框内垂直居中：内容块在框内上下留白相等
yy = box_top + (box_h - content_h) // 2
for label, lines in (("宜", yi_lines), ("忌", ji_lines)):
    d2.text((pad2 + box_pad, yy), label, font=label_font, fill=(201, 206, 134, 255))
    for ln in lines:
        # 与布局 android:gravity="center_horizontal" 一致：每行文字在内容列内居中
        tw = d2.textlength(ln, font=yiji_font)
        d2.text((text_x + (max_w - tw) // 2, yy), ln, font=yiji_font, fill=SECOND)
        yy += line_h
    yy += 2

out_c = os.path.join(NODPI, "preview_calendar.png")
img2.save(out_c)
print("wrote", out_c, img2.size)

# 效果图：两张卡并排放在深色桌面背景上
effect = Image.new("RGB", (W * 2 + 60, H + 60), (18, 20, 22))
effect.paste(img.convert("RGB"), (20, 30), img)
effect.paste(img2.convert("RGB"), (W + 40, 30), img2)
out_e = os.path.join(os.path.dirname(os.path.abspath(__file__)), "build", "preview_effect.png")
effect.save(out_e)
print("wrote", out_e, effect.size)

# 同步到 docs/：README 引用的预览图，与 APK 内资源保持一致
docs = os.path.join(os.path.dirname(os.path.abspath(__file__)), "docs")
if os.path.isdir(docs):
    for src, name in ((img, "preview_weather.png"),
                      (img2, "preview_calendar.png"),
                      (effect, "preview_effect.png")):
        src.save(os.path.join(docs, name))
    print("synced docs/ previews")
