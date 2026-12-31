import numpy as np, cv2, sys
def read_tiff(p):
    d = open(p, 'rb').read(); import struct
    n = struct.unpack_from('<H', d, 8)[0]; tags = {}
    for i in range(n):
        t, ty, c, v = struct.unpack_from('<HHII', d, 10 + i * 12); tags[t] = v if ty == 4 else v & 0xFFFF
    w, h = tags[256], tags[257]
    return np.frombuffer(d, '<u2', w * h * 3, 256).reshape(h, w, 3)
def psnr(a, b):
    m = 24; a = a[m:-m, m:-m].astype(np.float32); b = b[m:-m, m:-m].astype(np.float32)
    return 10 * np.log10(255 ** 2 / np.mean((a - b) ** 2))
out = (read_tiff(sys.argv[1]) / 257.0)[:, :, ::-1]
gt = cv2.imread('/tmp/uzt/gt.png'); H, W = out.shape[:2]
gts = cv2.resize(gt, (W, H), interpolation=cv2.INTER_AREA)
cv2.imwrite(sys.argv[1].replace('.tif', '.png'), np.clip(out, 0, 255).astype(np.uint8))
print("PSNR vs GT: %.2f dB" % psnr(out, gts), end='')
if len(sys.argv) > 2:
    lr = cv2.imread(sys.argv[2]); up = cv2.resize(lr, (W, H), interpolation=cv2.INTER_CUBIC)
    print("   | bicubic single frame: %.2f dB" % psnr(up, gts))
else: print()
