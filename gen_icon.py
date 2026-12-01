#!/usr/bin/env python3
# 生成简单启动图标（纯色+白十字，Health Connect 风格）
from PIL import Image, ImageDraw
import os

out_hdpi = '/root/mhconnector/res/mipmap-hdpi'
os.makedirs(out_hdpi, exist_ok=True)

size = 72  # hdpi 图标尺寸
img = Image.new('RGBA', (size, size), (0, 0, 0, 0))
d = ImageDraw.Draw(img)

# 圆角矩形背景
def rounded_rect(draw, xy, radius, fill):
    draw.rounded_rectangle(xy, radius=radius, fill=fill)

rounded_rect(d, (4, 4, size-4, size-4), 14, (38, 166, 247, 255))
# 白色十字
cx, cy = size//2, size//2
w, h = 30, 10
d.rectangle((cx-w//2, cy-h//2, cx+w//2, cy+h//2), fill=(255,255,255,255))
d.rectangle((cx-h//2, cy-w//2, cx+h//2, cy+w//2), fill=(255,255,255,255))

img.save(os.path.join(out_hdpi, 'ic_launcher.png'))
print('icon written:', os.path.join(out_hdpi, 'ic_launcher.png'))