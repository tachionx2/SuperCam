import numpy as np, cv2, os, sys, shutil
rng = np.random.default_rng(1)
TR = []
def scene(W=2400, H=1800):
    img = np.full((H, W, 3), 128, np.uint8)
    # textured background
    n = rng.normal(0, 1, (H // 8, W // 8, 3)).astype(np.float32)
    n = cv2.resize(n, (W, H), interpolation=cv2.INTER_CUBIC); img = np.clip(128 + 40 * n, 0, 255).astype(np.uint8)
    for i in range(12):  # line gratings of increasing frequency
        per = 4 + i * 1.5; x0 = 100 + i * 180
        xs = np.arange(160); col = ((np.sin(2 * np.pi * xs / per) > 0) * 220 + 20).astype(np.uint8)
        img[100:500, x0:x0 + 160] = col[None, :, None]
        img[550:710, x0:x0 + 160] = col[:, None, None]
    for i, sz in enumerate([0.6, 0.8, 1.0, 1.3, 1.7, 2.2]):
        cv2.putText(img, "UltraZoom SR 0123456789 resolution", (80, 800 + i * 90 + int(sz * 20)), cv2.FONT_HERSHEY_SIMPLEX, sz, (255, 255, 255) if i % 2 else (10, 10, 10), max(1, int(sz * 2)), cv2.LINE_AA)
    c = (1800, 1400)
    for k in range(0, 360, 6): cv2.ellipse(img, c, (300, 300), 0, k, k + 3, (240, 60, 30), -1, cv2.LINE_AA)
    cv2.circle(img, (600, 1500), 120, (30, 200, 60), -1, cv2.LINE_AA); cv2.rectangle(img, (900, 1350), (1200, 1650), (40, 60, 230), -1)
    return img
def frames(hr, n, f=3, maxshift=6.0, rot=0.002, noise=2.0, warp=0.0):
    H, W = hr.shape[:2]; out = []
    for k in range(n):
        dx, dy = (0, 0) if k == 0 else rng.uniform(-maxshift, maxshift, 2) * f
        a = 0 if k == 0 else rng.uniform(-rot, rot)
        TR.append((dx / f, dy / f, a))
        M = cv2.getRotationMatrix2D((W / 2, H / 2), np.degrees(a), 1.0); M[0, 2] += dx; M[1, 2] += dy
        w = cv2.warpAffine(hr, M, (W, H), flags=cv2.INTER_CUBIC, borderMode=cv2.BORDER_REFLECT)
        if warp > 0 and k > 0:
            gx = cv2.resize(rng.normal(0, warp * f, (H // 96, W // 96)).astype(np.float32), (W, H), interpolation=cv2.INTER_CUBIC)
            gy = cv2.resize(rng.normal(0, warp * f, (H // 96, W // 96)).astype(np.float32), (W, H), interpolation=cv2.INTER_CUBIC)
            xx, yy = np.meshgrid(np.arange(W, dtype=np.float32), np.arange(H, dtype=np.float32))
            w = cv2.remap(w, xx + gx, yy + gy, cv2.INTER_CUBIC, borderMode=cv2.BORDER_REFLECT)
            w = cv2.GaussianBlur(w, (0, 0), rng.uniform(0.3, 2.5))
        w = cv2.GaussianBlur(w, (0, 0), 0.35 * f)  # lens + pixel aperture
        lr = cv2.resize(w, (W // f, H // f), interpolation=cv2.INTER_AREA).astype(np.float32)
        out.append(lr)
    return out
def write_yuv(d, fr, noise=2.0, mode="SR"):
    shutil.rmtree(d, ignore_errors=True); os.makedirs(d)
    h, w = fr[0].shape[:2]
    for k, lr in enumerate(fr):
        lr = np.clip(lr + rng.normal(0, noise, lr.shape), 0, 255).astype(np.uint8)
        yuv = cv2.cvtColor(lr, cv2.COLOR_BGR2YCrCb)
        y = yuv[:, :, 0]; v = cv2.resize(yuv[:, :, 1], (w // 2, h // 2), interpolation=cv2.INTER_AREA); u = cv2.resize(yuv[:, :, 2], (w // 2, h // 2), interpolation=cv2.INTER_AREA)
        open(f"{d}/f{k:05d}.raw", "wb").write(y.tobytes() + u.tobytes() + v.tobytes())
    open(f"{d}/meta.properties", "w").write(f"type=0\nw={w}\nh={h}\nn={len(fr)}\ncrop=0,0,{w},{h}\nmode={mode}\n")
def write_bayer(d, fr, noise=6.0):
    shutil.rmtree(d, ignore_errors=True); os.makedirs(d)
    h, w = fr[0].shape[:2]
    for k, lr in enumerate(fr):
        lin = (lr / 255.0) ** 2.2
        m = np.zeros((h, w), np.float32)
        m[0::2, 0::2] = lin[0::2, 0::2, 2] / 1.9; m[0::2, 1::2] = lin[0::2, 1::2, 1]; m[1::2, 0::2] = lin[1::2, 0::2, 1]; m[1::2, 1::2] = lin[1::2, 1::2, 0] / 1.5
        raw = m * (1023 - 64) + 64; raw = raw + rng.normal(0, 1, raw.shape) * np.sqrt(np.maximum(raw - 64, 0) * 0.5 + noise)
        open(f"{d}/f{k:05d}.raw", "wb").write(np.clip(raw, 0, 1023).astype('<u2').tobytes())
    open(f"{d}/meta.properties", "w").write(f"type=1\nw={w}\nh={h}\nn={len(fr)}\ncfa=0\nblack=64,64,64,64\nwhite=1023\nwb=1.9,1,1.5\ncrop=0,0,{w},{h}\n")
if __name__ == "__main__":
    hr = scene(); cv2.imwrite("/tmp/uzt/gt.png", hr)
    fr = frames(hr, 15); open('/tmp/uzt/truth.txt','w').write('\n'.join('%.3f %.3f %.5f'%t for t in TR)); write_yuv("/tmp/uzt/yuv", fr); write_bayer("/tmp/uzt/bayer", fr)
    fr = frames(hr, 40, maxshift=1.5, warp=0.8); write_yuv("/tmp/uzt/lucky", fr, mode="LUCKY")
