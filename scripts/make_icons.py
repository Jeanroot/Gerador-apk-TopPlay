import base64, os, shutil
from PIL import Image, ImageOps

with open('app/logo_source.b64', 'r', encoding='utf-8') as f:
    raw = base64.b64decode(f.read().strip())

with open('/tmp/logo_in', 'wb') as f:
    f.write(raw)

img = Image.open('/tmp/logo_in').convert('RGBA')
resample = getattr(Image, 'Resampling', Image).LANCZOS

shutil.rmtree('app/src/main/res/mipmap-anydpi-v26', ignore_errors=True)

sizes = {
    'mipmap-mdpi': 48,
    'mipmap-hdpi': 72,
    'mipmap-xhdpi': 96,
    'mipmap-xxhdpi': 144,
    'mipmap-xxxhdpi': 192,
}

for folder, sz in sizes.items():
    d = os.path.join('app/src/main/res', folder)
    os.makedirs(d, exist_ok=True)
    canvas = Image.new('RGBA', (sz, sz), (0, 0, 0, 0))
    fit = ImageOps.contain(img, (sz, sz), resample)
    canvas.paste(fit, ((sz - fit.width) // 2, (sz - fit.height) // 2), fit)
    canvas.save(os.path.join(d, 'ic_launcher.png'), 'PNG')
    canvas.save(os.path.join(d, 'ic_launcher_round.png'), 'PNG')

bd = 'app/src/main/res/drawable-xhdpi'
os.makedirs(bd, exist_ok=True)
banner = Image.new('RGBA', (320, 180), (11, 16, 32, 255))
bfit = ImageOps.contain(img, (260, 140), resample)
banner.paste(bfit, ((320 - bfit.width) // 2, (180 - bfit.height) // 2), bfit)
banner.convert('RGB').save(os.path.join(bd, 'tv_banner.png'), 'PNG')
print('Icones e banner TV gerados com sucesso!')